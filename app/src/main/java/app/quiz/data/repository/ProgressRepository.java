package app.quiz.data.repository;

import androidx.room3.RoomDatabase;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import app.quiz.data.AppDatabase;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.dao.QuizSessionDao;
import app.quiz.data.entity.ProgressEntity;
import app.quiz.data.entity.QuizSessionEntity;
import app.quiz.data.entity.QuizSessionResultEntity;
import app.quiz.data.util.ProgressJson;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 进度 Repository：用户进度、单题完成标记与答题会话读写（每次判答仅 O(1) 单行更新）。 */
public final class ProgressRepository {
    private static final String PROGRESS_USER_ID = "current_user";

    private final ProgressDao progressDao;
    private final QuestionProgressDao questionProgressDao;
    private final QuizSessionDao quizSessionDao;
    private final QuestionDao questionDao;
    private final BankDao bankDao;
    private final Gson gson;
    private final RoomDatabase database;

    public ProgressRepository(ProgressDao progressDao, QuestionProgressDao questionProgressDao,
            QuizSessionDao quizSessionDao, QuestionDao questionDao, BankDao bankDao,
            Gson gson, RoomDatabase database) {
        this.progressDao = progressDao;
        this.questionProgressDao = questionProgressDao;
        this.quizSessionDao = quizSessionDao;
        this.questionDao = questionDao;
        this.bankDao = bankDao;
        this.gson = gson;
        this.database = database;
    }

    public String getActiveBankId() {
        ProgressEntity p = progressDao.getById(PROGRESS_USER_ID);
        return p != null && p.activeBankId != null ? p.activeBankId : "";
    }

    public void setActiveBankId(String bankId) {
        // active_bank_id 有外键约束，空串归一为 null 表示未选择题库。
        final String safe = bankId == null || bankId.isEmpty() ? null : bankId;
        AppDatabase.runInTransaction(database, () -> {
            ProgressEntity p = progressDao.getById(PROGRESS_USER_ID);
            if (p == null) {
                p = new ProgressEntity(PROGRESS_USER_ID, safe);
            } else {
                p.activeBankId = safe;
            }
            progressDao.upsert(p);
        });
    }

    /** 清空题库学习进度：单题统计、会话与题库计数缓存一并重置。 */
    public void clearProgressByBank(String bankId) {
        AppDatabase.runInTransaction(database, () -> {
            questionProgressDao.deleteByBankId(bankId);
            quizSessionDao.deleteResultsByBankId(bankId);
            quizSessionDao.deleteSessionsByBankId(bankId);
            bankDao.setProgressCounts(bankId, 0, 0, 0, 0);
        });
    }

    /** 按 question_progress 实际行重算题库计数缓存（恢复或批量写入后调用）。 */
    public void refreshBankProgressCounts(String bankId) {
        AppDatabase.runInTransaction(database, () -> {
            QuestionProgressDao.BankProgressCounts counts =
                    questionProgressDao.getCountsForBank(bankId);
            if (counts == null) {
                bankDao.setProgressCounts(bankId, 0, 0, 0, 0);
            } else {
                bankDao.setProgressCounts(bankId, counts.doneCount, counts.wrongCount,
                        counts.sequentialDone, counts.weightedDone);
            }
        });
    }

    /** 顺序练习已作答的题目 ID，用于判断章节是否答完。 */
    public Set<String> getSequentialDoneIds(String bankId) {
        List<String> ids = questionProgressDao.getSequentialDoneIds(bankId);
        return ids == null ? new HashSet<>() : new HashSet<>(ids);
    }

    /** 错题本中的题目 ID（in_wrong_book = 1）。 */
    public List<String> getWrongQuestionIds(String bankId) {
        List<String> ids = questionProgressDao.getWrongQuestionIds(bankId);
        return ids == null ? new ArrayList<>() : ids;
    }

    // ===== 答题会话持久化（位置恢复） =====

    /** 会话范围键：整库为 ""，章节为 "c:" + 章节（空串章节即 "c:"）；章节进入主键，各自位置互不覆盖。 */
    public static String chapterKey(String chapter) {
        return chapter == null ? "" : "c:" + chapter;
    }

    /** 读取可恢复会话；chapterFilter：null=整库，空串=默认章节，其他=指定章节。 */
    public QuizSession loadSession(String bankId, String quizMode, String chapterFilter) {
        final String key = chapterKey(chapterFilter);
        QuizSessionEntity session = quizSessionDao.get(bankId, quizMode, key);
        if (session == null) {
            return null;
        }

        // 过滤已删除的题目 ID，并将当前待答下标重映射到过滤后的序列位置。
        Set<String> existingIds = new HashSet<>(questionDao.getIdsByBankId(bankId));
        List<String> ids = new ArrayList<>();
        JsonArray array = ProgressJson.parseArray(session.idsJson);
        int rawIndex = 0;
        int mappedIndex = session.currentIndex < 0 ? session.currentIndex : 0;
        for (com.google.gson.JsonElement e : array) {
            if (e == null || e.isJsonNull()) {
                rawIndex++;
                continue;
            }
            String id = e.getAsString();
            boolean exists = existingIds.contains(id);
            if (session.currentIndex >= 0 && rawIndex < session.currentIndex && exists) {
                mappedIndex++;
            }
            if (exists) {
                ids.add(id);
            }
            rawIndex++;
        }
        Set<String> validIds = new HashSet<>(ids);
        Map<String, Boolean> results = new LinkedHashMap<>();
        List<QuizSessionResultEntity> rows = quizSessionDao.getResults(bankId, quizMode, key);
        if (rows != null) {
            for (QuizSessionResultEntity row : rows) {
                if (row.questionId != null && validIds.contains(row.questionId)) {
                    results.put(row.questionId, row.ok);
                }
            }
        }

        QuizSession loaded = new QuizSession(ids, mappedIndex, results);
        return loaded.resumable() ? loaded : null;
    }

    /** 开新会话并写入题目序列与初始位置（序列只写一次，后续判答只更新位置与结果）；chapter 含义同上。 */
    public void startSession(String bankId, String quizMode, String chapter, List<String> ids) {
        startSession(bankId, quizMode, chapter, ids, 0);
    }

    /** 开新会话并指定起始位置；startIndex 为 0 基下标，越界归零。 */
    public void startSession(String bankId, String quizMode, String chapter, List<String> ids,
            int startIndex) {
        final List<String> safeIds = ids == null ? new ArrayList<>() : ids;
        final String key = chapterKey(chapter);
        final int index = startIndex < 0 || startIndex >= safeIds.size() ? 0 : startIndex;
        AppDatabase.runInTransaction(database, () -> {
            quizSessionDao.deleteResults(bankId, quizMode, key);
            QuizSessionEntity entity = new QuizSessionEntity();
            entity.bankId = bankId;
            entity.mode = quizMode;
            entity.chapterKey = key;
            entity.currentIndex = index;
            entity.idsJson = gson.toJson(safeIds);
            quizSessionDao.upsert(entity);
        });
    }

    /** 记录单题作答结果并推进位置（O(1) 写入）；chapter 含义同上。 */
    public void recordSessionAnswer(String bankId, String quizMode, String chapter,
            String questionId, boolean correct, int nextIndex) {
        final String key = chapterKey(chapter);
        AppDatabase.runInTransaction(database, () -> {
            QuizSessionEntity session = quizSessionDao.get(bankId, quizMode, key);
            if (session == null) {
                return;
            }
            QuizSessionResultEntity result = new QuizSessionResultEntity();
            result.bankId = bankId;
            result.mode = quizMode;
            result.chapterKey = key;
            result.questionId = questionId;
            result.ok = correct;
            quizSessionDao.upsertResult(result);
            quizSessionDao.updateIndex(bankId, quizMode, key, nextIndex);
        });
    }

    /** 清除对应章节范围的会话。 */
    public void clearSession(String bankId, String quizMode, String chapter) {
        final String key = chapterKey(chapter);
        AppDatabase.runInTransaction(database, () -> {
            quizSessionDao.deleteResults(bankId, quizMode, key);
            quizSessionDao.deleteSession(bankId, quizMode, key);
        });
    }

    /** 可恢复的答题会话。 */
    public static final class QuizSession {
        public final List<String> ids;
        public final int index;
        public final Map<String, Boolean> results;

        QuizSession(List<String> ids, int index, Map<String, Boolean> results) {
            this.ids = ids;
            this.index = index;
            this.results = results;
        }

        boolean resumable() {
            return ids != null && !ids.isEmpty() && index >= 0 && index < ids.size();
        }
    }
}
