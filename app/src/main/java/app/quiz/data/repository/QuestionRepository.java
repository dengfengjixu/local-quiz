package app.quiz.data.repository;

import android.util.Log;

import androidx.room3.RoomDatabase;
import androidx.room3.RoomRawQuery;

import app.quiz.data.AppDatabase;

import kotlin.Unit;


import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.util.PinyinSearchIndex;
import app.quiz.data.util.SearchSynonyms;
import app.quiz.data.util.SearchTokenizer;
import app.quiz.data.util.ZipQuestionPackage;

/**
 * 题目 Repository：题目导入/查询/搜索。
 */
public final class QuestionRepository {

    private static final String TAG = "QuestionRepository";

    /** 关键词命中低于该数量时追加拼音通道（纯字母查询才生效）。 */
    private static final int PINYIN_TRIGGER = 5;

    /** 题目固定 ID 前缀：12 位英文数字，允许输入 6~12 位片段检索。 */
    private static final java.util.regex.Pattern ID_PREFIX_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9]{6,12}");

    private final QuestionDao questionDao;
    private final BankDao bankDao;
    private final JsonImporter jsonImporter;
    private final RoomDatabase database;
    private final SemanticEmbeddingRepository embeddingRepository;

    public QuestionRepository(QuestionDao questionDao, BankDao bankDao,
            JsonImporter jsonImporter, RoomDatabase database,
            SemanticEmbeddingRepository embeddingRepository) {
        this.questionDao = questionDao;
        this.bankDao = bankDao;
        this.jsonImporter = jsonImporter;
        this.database = database;
        this.embeddingRepository = embeddingRepository;
    }

    public int importQuestions(String bankId, String jsonStr) throws IOException {
        return importQuestions(bankId, jsonStr, null);
    }

    /** 导入题目到指定题库（覆盖式），可选同时导入 zip 内的题干图片。 */
    public int importQuestions(String bankId, String jsonStr, ZipQuestionPackage imagePackage)
            throws IOException {
        BankEntity bank = bankDao.getById(bankId);
        if (bank == null)
            throw new IllegalArgumentException("题库不存在，请先创建题库");

        final int[] countHolder = new int[1];
        final JsonImporter.ImportResult[] importHolder = new JsonImporter.ImportResult[1];
        final long now = System.currentTimeMillis();
        try {
            AppDatabase.runInTransaction(database, () -> {
                try {
                    importHolder[0] = jsonImporter.importQuestions(bankId, jsonStr, imagePackage);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                countHolder[0] = importHolder[0].imported;
                bankDao.updateQuestionCount(bankId, countHolder[0], now);
                // 覆盖式导入会删旧题并级联清理进度，题库级计数缓存同步归零。
                bankDao.setProgressCounts(bankId, 0, 0, 0, 0);
            });
        } catch (RuntimeException e) {
            // 事务回滚：丢弃暂存图片，保留原有图片与题目
            if (importHolder[0] != null)
                importHolder[0].discardImages();
            Throwable cause = e.getCause();
            if (cause instanceof IOException)
                throw (IOException) cause;
            if (cause != null)
                throw new IOException(cause);
            throw e;
        }
        // 事务已提交，此时才切换图片目录，避免回滚后新旧图片都不完整
        if (importHolder[0] != null)
            importHolder[0].commitImages();
        if (countHolder[0] > 0) {
            // 导入提交后仅排队生成向量，不执行聚类，不阻塞导入返回。
            embeddingRepository.refreshAfterImport(bankId);
        }
        return countHolder[0];
    }

    /**
     * 合并导入题目到指定题库（非破坏性）：保留原有题目，内容哈希相同的题目自动跳过。
     */
    public MergeResult mergeQuestions(String bankId, String jsonStr) throws IOException {
        return mergeQuestions(bankId, jsonStr, null);
    }

    public MergeResult mergeQuestions(String bankId, String jsonStr, ZipQuestionPackage imagePackage)
            throws IOException {
        BankEntity bank = bankDao.getById(bankId);
        if (bank == null)
            throw new IllegalArgumentException("题库不存在");

        final JsonImporter.ImportResult[] holder = new JsonImporter.ImportResult[1];
        final long now = System.currentTimeMillis();
        try {
            AppDatabase.runInTransaction(database, () -> {
                try {
                    holder[0] = jsonImporter.mergeQuestions(bankId, jsonStr, imagePackage);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                bankDao.updateQuestionCount(bankId, questionDao.countByBankId(bankId), now);
            });
        } catch (RuntimeException e) {
            if (holder[0] != null)
                holder[0].discardImages();
            Throwable cause = e.getCause();
            if (cause instanceof IOException)
                throw (IOException) cause;
            if (cause != null)
                throw new IOException(cause);
            throw e;
        }
        if (holder[0] != null)
            holder[0].commitImages();
        if (holder[0].imported > 0) {
            // 合并导入后同样仅排队补生成向量，聚类延后到权重优先前兜底或启动补算。
            embeddingRepository.refreshAfterImport(bankId);
        }
        return new MergeResult(holder[0].imported, holder[0].duplicated);
    }

    /** 合并导入结果：imported=实际新增；duplicated=重复跳过 */
    public static final class MergeResult {
        public final int imported;
        public final int duplicated;

        MergeResult(int imported, int duplicated) {
            this.imported = imported;
            this.duplicated = duplicated;
        }
    }

    public List<QuestionEntity> loadQuestionsByBank(String bankId) {
        return questionDao.getByBankId(bankId);
    }

    /**
     * 首页章节分组：按 chapter 归组，空章节归入默认章节（chapter 为空串）。
     * 只有该章节的全部题目都已在顺序练习中作答过，才标记为已完成；
     * 未完成时首页仍进入顺序练习，完成后才切换权重优先。
     */
    public List<app.quiz.model.ChapterUi> loadChapters(String bankId,
            Set<String> sequentialDoneIds, Set<String> wrongIds) {
        List<app.quiz.data.dao.QuestionDao.ChapterCountRow> rows =
                questionDao.getChapterCounts(bankId);
        List<app.quiz.model.ChapterUi> out = new ArrayList<>();
        if (rows == null)
            return out;

        // 一次取出题目 ID 与章节，避免按章节逐个统计顺序练习完成数与错题数。
        Map<String, Integer> sequentialDoneByChapter = new HashMap<>();
        Map<String, Integer> wrongByChapter = new HashMap<>();
        List<app.quiz.data.dao.QuestionDao.QuestionChapterRow> chapterRows =
                questionDao.getQuestionChapters(bankId);
        if (chapterRows != null) {
            for (app.quiz.data.dao.QuestionDao.QuestionChapterRow row : chapterRows) {
                if (row == null)
                    continue;
                String chapter = app.quiz.data.util.ChapterName.normalize(row.chapter);
                if (sequentialDoneIds != null && sequentialDoneIds.contains(row.id))
                    sequentialDoneByChapter.merge(chapter, 1, Integer::sum);
                if (wrongIds != null && wrongIds.contains(row.id))
                    wrongByChapter.merge(chapter, 1, Integer::sum);
            }
        }

        for (app.quiz.data.dao.QuestionDao.ChapterCountRow row : rows) {
            app.quiz.model.ChapterUi chapter = new app.quiz.model.ChapterUi();
            chapter.chapter = app.quiz.data.util.ChapterName.normalize(row.chapter);
            chapter.questionCount = row.questionCount;
            int sequentialDone = sequentialDoneByChapter.getOrDefault(chapter.chapter, 0);
            chapter.sequentialDoneCount = Math.min(sequentialDone, chapter.questionCount);
            chapter.sequentialCompleted = chapter.questionCount > 0
                    && sequentialDone >= chapter.questionCount;
            chapter.wrongCount = Math.min(wrongByChapter.getOrDefault(chapter.chapter, 0),
                    chapter.questionCount);
            out.add(chapter);
        }
        return out;
    }

    public List<QuestionEntity> loadAllQuestions() {
        return questionDao.getAll();
    }

    public List<QuestionEntity> loadQuestionsByIds(String bankId, List<String> ids) {
        if (ids == null || ids.isEmpty())
            return Collections.emptyList();
        List<QuestionEntity> out = new ArrayList<>(ids.size());
        int batch = 500;
        for (int i = 0; i < ids.size(); i += batch) {
            int end = Math.min(i + batch, ids.size());
            List<QuestionEntity> chunk = questionDao.getByIdsInBank(bankId, ids.subList(i, end));
            if (chunk != null)
                out.addAll(chunk);
        }
        return out;
    }

    /** 仅供全库搜索回填结果；调用方必须按题目固定 ID 去重。 */
    public List<QuestionEntity> loadQuestionsByIdsAcrossBanks(List<String> ids) {
        if (ids == null || ids.isEmpty())
            return Collections.emptyList();
        List<QuestionEntity> out = new ArrayList<>(ids.size());
        int batch = 500;
        for (int i = 0; i < ids.size(); i += batch) {
            int end = Math.min(i + batch, ids.size());
            List<QuestionEntity> chunk = questionDao.getByIdsAcrossBanks(ids.subList(i, end));
            if (chunk != null)
                out.addAll(chunk);
        }
        return out;
    }

    /**
     * 全文检索（带题库过滤），所有词元按 AND 组合。
     *
     * 召回策略（零依赖、与具体题库学科无关）：
     * 1. 同义词改写：如「下列」同时召回「以下 / 下述」，原查询结果始终排在前；
     * 2. CJK 自定义切分：索引与查询统一按码点拆词，支持单字、短词和词中检索；
     * 3. 拼音通道：纯字母查询（如 shuxue / sx）命中题干、选项、分类的拼音与首字母；
     * 4. 题目 ID 前缀检索：查询形如题目固定 ID 前缀（6~12 位英文字母或数字）时按 id 前缀精确召回。
     */
    public List<QuestionEntity> searchQuestions(String bankId, String query) {
        if (query == null)
            return Collections.emptyList();
        String trimmed = query.trim();
        if (trimmed.isEmpty())
            return Collections.emptyList();

        List<QuestionEntity> idHits = searchByIdPrefix(bankId, trimmed);

        // 原查询优先，同义词改写的候选查询依次追加补充
        List<QuestionEntity> keywordHits = new ArrayList<>();
        for (String variant : SearchSynonyms.rewriteQueries(trimmed)) {
            keywordHits = mergeByIdFirst(keywordHits, searchByKeywords(bankId, variant));
        }

        List<QuestionEntity> merged = mergeByIdFirst(idHits, keywordHits);
        // 拼音通道：纯字母查询补充拼音 / 首字母召回；已命中题目 ID 前缀时不做拼音扩展
        if (merged.size() < PINYIN_TRIGGER && idHits.isEmpty())
            merged = mergeByIdFirst(merged, searchByPinyin(bankId, trimmed));
        return merged;
    }

    /** 拼音 / 首字母通道：按题库拼音索引召回，并按匹配层级顺序回填实体。 */
    private List<QuestionEntity> searchByPinyin(String bankId, String query) {
        if (!SearchTokenizer.isPinyinCandidate(query))
            return Collections.emptyList();
        final boolean allBanks = bankId == null || bankId.isEmpty();
        List<String> ids = PinyinSearchIndex.search(bankId, query,
                () -> allBanks ? questionDao.getAll() : questionDao.getByBankId(bankId));
        if (ids.isEmpty())
            return Collections.emptyList();

        List<QuestionEntity> loaded = allBanks
                ? loadQuestionsByIdsAcrossBanks(ids)
                : loadQuestionsByIds(bankId, ids);
        if (loaded.isEmpty())
            return Collections.emptyList();

        // 批量 IN 查询不保证顺序，按拼音匹配层级顺序重排
        Map<String, QuestionEntity> byId = new HashMap<>(loaded.size() * 2);
        for (QuestionEntity q : loaded)
            byId.put(q.id, q);
        List<QuestionEntity> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            QuestionEntity q = byId.get(id);
            if (q != null)
                out.add(q);
        }
        return out;
    }

    /** 题目 ID 前缀检索：按题目固定 ID 匹配，支持大写输入回退小写再查一次。 */
    private List<QuestionEntity> searchByIdPrefix(String bankId, String query) {
        if (!looksLikeQuestionId(query))
            return Collections.emptyList();
        List<QuestionEntity> hits = queryByIdPrefix(bankId, query);
        String lower = query.toLowerCase(java.util.Locale.ROOT);
        if (hits.isEmpty() && !lower.equals(query)) {
            hits = queryByIdPrefix(bankId, lower);
        }
        return hits;
    }

    private List<QuestionEntity> queryByIdPrefix(String bankId, String prefix) {
        // 仅在严格校验通过后拼接 GLOB 通配符，杜绝用户输入注入通配符或 SQL 片段。
        if (!looksLikeQuestionId(prefix))
            return Collections.emptyList();
        String pattern = prefix + "*";
        return bankId == null || bankId.isEmpty()
                ? questionDao.searchByIdPrefix(pattern)
                : questionDao.searchByIdPrefixInBank(bankId, pattern);
    }

    /**
     * 题目固定 ID 前缀判定：固定 ID 为 12 位英文字母或数字，
     * 允许输入 6~12 位前缀按 ID 召回；无 ID 命中时仍会走关键词 / 拼音通道。
     */
    private static boolean looksLikeQuestionId(String s) {
        return s != null && ID_PREFIX_PATTERN.matcher(s).matches();
    }

    /** ID 命中优先，其余关键词命中按原顺序追加并去重（不截断，保证可检索到题库全部命中题）。 */
    private static List<QuestionEntity> mergeByIdFirst(List<QuestionEntity> idHits,
            List<QuestionEntity> normal) {
        if (idHits.isEmpty())
            return normal;
        Set<String> seen = new HashSet<>(idHits.size() * 2 + normal.size() * 2);
        List<QuestionEntity> out = new ArrayList<>(idHits.size() + normal.size());
        for (QuestionEntity q : idHits) {
            if (seen.add(q.id))
                out.add(q);
        }
        for (QuestionEntity q : normal) {
            if (seen.add(q.id))
                out.add(q);
        }
        return out;
    }

    /** 关键词检索主体：统一使用 FTS5，不包含独立的 ID 通道。 */
    private List<QuestionEntity> searchByKeywords(String bankId, String query) {
        String ftsQuery = SearchTokenizer.toFtsQuery(query);
        if (ftsQuery.isEmpty())
            return Collections.emptyList();

        StringBuilder sql = new StringBuilder(
                "SELECT q.* FROM questions q " +
                        "JOIN questions_fts ON q.rowid = questions_fts.rowid " +
                        "WHERE questions_fts MATCH ? ");
        List<String> args = new ArrayList<>(2);
        args.add(ftsQuery);
        if (bankId != null && !bankId.isEmpty()) {
            sql.append("AND q.bank_id = ? ");
            args.add(bankId);
        }
        sql.append("ORDER BY bm25(questions_fts), q.rowid");
        try {
            // SQL 文本为固定模板，用户输入（FTS 表达式与 bankId）全部通过 bindText 参数绑定。
            return questionDao.searchByFts(new RoomRawQuery(sql.toString(), statement -> {
                for (int i = 0; i < args.size(); i++) {
                    statement.bindText(i + 1, args.get(i));
                }
                return Unit.INSTANCE;
            }));
        } catch (RuntimeException e) {
            // 极端异常输入导致 FTS5 解析失败时降级为空结果，避免搜索链路崩溃。
            Log.w(TAG, "FTS 查询执行失败，已忽略本次查询", e);
            return Collections.emptyList();
        }
    }

    public void clearAllQuestions() {
        final long now = System.currentTimeMillis();
        final List<BankEntity> banks = bankDao.getAll();
        AppDatabase.runInTransaction(database, () -> {
            questionDao.deleteAll();
            for (BankEntity b : banks) {
                b.questionCount = 0;
                b.doneCount = 0;
                b.wrongCount = 0;
                b.sequentialDone = 0;
                b.weightedDone = 0;
                b.updatedAt = now;
                bankDao.upsert(b);
            }
        });
        PinyinSearchIndex.invalidateAll();
    }
}
