package app.quiz.data.repository;

import androidx.room3.RoomDatabase;

import com.google.gson.JsonObject;
import app.quiz.data.AppDatabase;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionEmbeddingDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.ai.AiWeightEngine;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.ProgressEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.entity.QuestionProgressEntity;
import app.quiz.data.profile.QuestionGrouping;
import app.quiz.data.profile.UserProfile;
import app.quiz.data.profile.WeightedPriorityScorer;
import app.quiz.data.util.AnswerJudge;
import app.quiz.data.util.ChapterName;
import app.quiz.data.util.ProgressJson;
import app.quiz.data.util.QuestionSelector;
import app.quiz.data.util.WeightCalculator;
import app.quiz.model.BankUi;
import app.quiz.model.ModeProgress;
import app.quiz.model.QuestionSequence;
import app.quiz.model.QuizMode;
import app.quiz.model.SubmitResult;
import app.quiz.model.UiState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 答题核心 Repository：判答提交、生成练习序列、UI 快照。
 * 层间接口均为类型化 DTO，JSON 仅在 ZIP / 备份文件边界解析；每次提交仅 O(1) 单行更新。
 */
public final class QuizRepository {
    private static final String PROGRESS_USER_ID = "current_user";
    /** IN 查询分批大小，避开旧版 SQLite 单语句绑定变量上限（约 999）。 */
    private static final int QUERY_BATCH = 500;

    private final BankDao bankDao;
    private final QuestionDao questionDao;
    private final ProgressDao progressDao;
    private final QuestionProgressDao questionProgressDao;
    private final QuestionEmbeddingDao embeddingDao;
    private final SemanticEmbeddingRepository embeddingRepository;
    private final RoomDatabase database;
    private final AiWeightEngine aiWeightEngine;

    public QuizRepository(BankDao bankDao, QuestionDao questionDao, ProgressDao progressDao,
            QuestionProgressDao questionProgressDao, QuestionEmbeddingDao embeddingDao,
            SemanticEmbeddingRepository embeddingRepository, RoomDatabase database,
            AiWeightEngine aiWeightEngine) {
        this.bankDao = bankDao;
        this.questionDao = questionDao;
        this.progressDao = progressDao;
        this.questionProgressDao = questionProgressDao;
        this.embeddingDao = embeddingDao;
        this.embeddingRepository = embeddingRepository;
        this.database = database;
        this.aiWeightEngine = aiWeightEngine;
    }

    /** 构建首页 UI 快照，进度统计直接读题库计数缓存。 */
    public UiState getUiStateSnapshot() {
        ProgressEntity prog = progressDao.getById(PROGRESS_USER_ID);
        String userId = (prog != null && prog.userId != null) ? prog.userId : PROGRESS_USER_ID;
        String activeBankId = (prog != null && prog.activeBankId != null) ? prog.activeBankId : "";

        List<BankEntity> allBanks = bankDao.getAll();

        UiState state = new UiState();
        state.userId = userId;
        state.activeBankId = activeBankId;
        for (BankEntity b : allBanks) {
            BankUi ui = new BankUi();
            ui.bankId = b.bankId == null ? "" : b.bankId;
            ui.name = b.name == null ? "" : b.name;
            ui.category = b.category == null ? "" : b.category;
            int total = Math.max(0, b.questionCount);
            ui.questionCount = total;

            // 计数缓存在事务内维护，首页直接读题库行，避免全表聚合。
            ui.doneCount = Math.max(0, b.doneCount);
            ui.wrongCount = Math.max(0, b.wrongCount);
            ui.sequential = progress(clamp(b.sequentialDone, total), total);
            ui.weighted = progress(clamp(b.weightedDone, total), total);
            state.banks.add(ui);
        }
        return state;
    }

    /** 答题提交（幂等）：判答 → 更新单题进度 / 题库计数缓存，同一事务持久化。 */
    public SubmitResult submitAnswer(String bankId, String questionId, Object submittedAnswer,
            String mode, int timeSpentSec) throws Exception {
        final SubmitResult[] resultHolder = new SubmitResult[1];
        final boolean[] correctHolder = new boolean[1];
        final JsonObject[] preAnswerStatsHolder = new JsonObject[1];
        final long[] answerNowHolder = new long[1];
        final String[] groupKeyHolder = new String[1];

        try {
            AppDatabase.runInTransaction(database, () -> {
                List<QuestionEntity> qs = questionDao.getByIdsInBank(
                        bankId, Collections.singletonList(questionId));
                QuestionEntity q = (qs == null || qs.isEmpty()) ? null : qs.get(0);
                if (q == null) {
                    throw new IllegalArgumentException("question not found: " + questionId);
                }

                boolean correct = AnswerJudge.judge(q, submittedAnswer);
                long now = System.currentTimeMillis();

                QuestionProgressEntity qp = questionProgressDao.getById(bankId, questionId);
                JsonObject stats;
                if (qp != null && qp.statsJson != null && !qp.statsJson.isEmpty()) {
                    stats = WeightCalculator.ensureFields(ProgressJson.parseObject(qp.statsJson), now);
                } else {
                    stats = WeightCalculator.createInitialStats(now);
                }
                if (qp == null) {
                    qp = new QuestionProgressEntity();
                    qp.bankId = bankId;
                    qp.questionId = questionId;
                }
                // 记录判答前状态，用于计算题库计数缓存增量。
                boolean wasDone = qp.doneOnce;
                boolean wasSequential = qp.sequentialDone;
                boolean wasWeighted = qp.weightedDone;
                boolean wasInWrongBook = qp.inWrongBook;

                // 判答前快照供 AI 在线学习，避免学习到更新后状态。
                preAnswerStatsHolder[0] = stats.deepCopy();
                answerNowHolder[0] = now;

                // 每次判答记录访问与耗时；权重 = FSRS 遗忘紧迫度与端侧 AI 预测的加权融合。
                WeightCalculator.updateQuestionStats(stats, Math.max(0, timeSpentSec), now);
                WeightCalculator.applyCorrectness(stats, correct, now);
                double fsrsWeight = stats.has("weight") && !stats.get("weight").isJsonNull()
                        ? stats.get("weight").getAsDouble()
                        : WeightCalculator.calculateWeightFromJson(stats.toString(), now);
                // 分组偏置用稳定的分类 / 章节作组键；clusterId 每轮刷新会变，不可持久化。
                String calibrationGroup = calibrationGroupKey(q.category, q.chapter);
                groupKeyHolder[0] = calibrationGroup;
                stats.addProperty("weight", aiWeightEngine.blendWeight(
                        stats, now, fsrsWeight, calibrationGroup, bankId));
                qp.statsJson = stats.toString();

                boolean newDone = !qp.doneOnce;
                qp.doneOnce = true;
                if (QuizMode.SEQUENTIAL.equals(mode)) {
                    qp.sequentialDone = true;
                } else if (QuizMode.WEIGHTED.equals(mode)) {
                    qp.weightedDone = true;
                }
                if (correct) {
                    qp.wrongStreak = 0;
                    // 仅错题重练模式答对才移出错题本；其他模式答对只清连错。
                    if (QuizMode.WRONG.equals(mode)) {
                        qp.inWrongBook = false;
                    }
                } else {
                    qp.wrongStreak = Math.max(0, qp.wrongStreak) + 1;
                    qp.inWrongBook = true;
                }
                questionProgressDao.upsert(qp);
                int doneDelta = !wasDone && qp.doneOnce ? 1 : 0;
                int sequentialDelta = !wasSequential && qp.sequentialDone ? 1 : 0;
                int weightedDelta = !wasWeighted && qp.weightedDone ? 1 : 0;
                int wrongDelta = (qp.inWrongBook ? 1 : 0) - (wasInWrongBook ? 1 : 0);
                if (doneDelta != 0 || wrongDelta != 0 || sequentialDelta != 0
                        || weightedDelta != 0) {
                    bankDao.applyProgressDelta(bankId, doneDelta, wrongDelta,
                            sequentialDelta, weightedDelta);
                }

                correctHolder[0] = correct;
                resultHolder[0] = new SubmitResult(correct,
                        q.answer == null ? "" : q.answer,
                        q.type == null ? "single" : q.type,
                        newDone);
            });
        } catch (RuntimeException e) {
            if (e.getCause() instanceof Exception) {
                throw (Exception) e.getCause();
            }
            throw e;
        }

        // 事务提交后再更新在线校准参数，避免回滚后模型参数不一致。
        if (preAnswerStatsHolder[0] != null) {
            aiWeightEngine.learn(preAnswerStatsHolder[0], answerNowHolder[0],
                    correctHolder[0], groupKeyHolder[0], bankId);
        }
        return resultHolder[0];
    }

    /** 顺序练习序列：按导入原始顺序，不打乱。 */
    public QuestionSequence startSequentialQuiz(String bankId) {
        return startSequentialQuiz(bankId, null);
    }

    /**
     * 章节顺序练习（chapter：null=不限，空串=默认章节）。
     * 序列保持完整，起始位置为第一道未顺序作答的题目，以续接中断进度；
     * 全部已答完时返回 sequentialDone，由调用方转权重优先。
     */
    public QuestionSequence startSequentialQuiz(String bankId, String chapter) {
        List<String> ids = sequentialQuestionIds(bankId, chapter);
        if (ids.isEmpty()) {
            return QuestionSequence.empty("");
        }
        int pendingIndex = firstSequentialPendingIndex(bankId, ids);
        return pendingIndex < 0
                ? QuestionSequence.sequentialDone(ids)
                : QuestionSequence.of(ids, pendingIndex);
    }

    /** 顺序练习完整题目序列（按导入原始顺序）；chapter 为 null 表示整库。 */
    public List<String> sequentialQuestionIds(String bankId, String chapter) {
        List<String> ids = chapterIds(bankId, chapter);
        return ids == null ? new ArrayList<>() : ids;
    }

    /** 第一道未顺序作答的下标；全部已答返回 -1，无记录返回 0。 */
    private int firstSequentialPendingIndex(String bankId, List<String> ids) {
        List<String> doneIds = questionProgressDao.getSequentialDoneIds(bankId);
        if (doneIds == null || doneIds.isEmpty()) {
            return 0;
        }
        Set<String> done = new HashSet<>(doneIds);
        for (int i = 0; i < ids.size(); i++) {
            if (!done.contains(ids.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /** 权重优先序列：Fenwick Tree 加权抽样。 */
    public QuestionSequence startWeightedQuiz(String bankId) {
        return startWeightedQuiz(bankId, null);
    }

    /** 章节权重优先；chapter：null=不限，空串=默认章节。 */
    public QuestionSequence startWeightedQuiz(String bankId, String chapter) {
        // 仅取 id 参与抽样，避免载入整库题干 / 选项 JSON
        List<String> ids = chapterIds(bankId, chapter);
        if (ids == null || ids.isEmpty()) {
            return QuestionSequence.empty("");
        }

        HashMap<String, String> statsMap = new HashMap<>();
        List<QuestionProgressEntity> qps = questionProgressDao.getByBankId(bankId);
        if (qps != null) {
            for (QuestionProgressEntity qp : qps) {
                if (qp.questionId != null && qp.statsJson != null) {
                    statsMap.put(qp.questionId, qp.statsJson);
                }
            }
        }
        // 兜底：存在未聚类且向量齐全的题目时先同步补聚类再建画像
        embeddingRepository.ensureClusteredSync(bankId);

        // 无练习记录时权重均等，退化为按导入顺序返回。
        if (statsMap.isEmpty()) {
            return QuestionSequence.of(ids);
        }

        long now = System.currentTimeMillis();
        UserProfile profile = buildProfile(bankId, ids, statsMap, now);
        List<Double> weights = profile.weightsFor(ids);

        List<String> selected = QuestionSelector.selectByWeights(ids, weights, ids.size());
        return QuestionSequence.of(selected);
    }

    /** 构建用户画像并换算单题权重；组键：语义簇 > 分类 > 章节（章节过滤已体现在 ids 中）。 */
    private UserProfile buildProfile(String bankId, List<String> ids,
            Map<String, String> statsMap, long now) {
        Set<String> scope = new HashSet<>(ids);
        Map<String, Integer> clusters = new HashMap<>();
        List<QuestionEmbeddingDao.ClusterRow> clusterRows = embeddingDao.getClusterRows(bankId);
        if (clusterRows != null) {
            for (QuestionEmbeddingDao.ClusterRow row : clusterRows) {
                if (row != null && row.questionId != null) {
                    clusters.put(row.questionId, row.clusterId);
                }
            }
        }

        List<UserProfile.Entry> entries = new ArrayList<>(ids.size());
        Map<String, String> calibrationGroups = new HashMap<>();
        List<QuestionDao.QuestionGroupRow> rows = questionDao.getQuestionGroupRows(bankId);
        if (rows != null) {
            for (QuestionDao.QuestionGroupRow row : rows) {
                if (row == null || row.id == null || !scope.contains(row.id)) {
                    continue;
                }
                Integer clusterId = clusters.get(row.id);
                String groupKey = QuestionGrouping.keyOf(
                        clusterId == null ? -1 : clusterId, row.category, row.chapter);
                String statsJson = statsMap.get(row.id);
                // 提前解析一次，供综合评分与组画像复用。
                entries.add(new UserProfile.Entry(row.id, groupKey, statsJson,
                        ProgressJson.parseObject(statsJson)));
                calibrationGroups.put(row.id, calibrationGroupKey(row.category, row.chapter));
            }
        }

        // 综合评分：遗忘紧迫度与 AI 融合后做稳健相对排名，再叠加掌握度。
        Map<String, Double> compositeUrgency = WeightedPriorityScorer.score(entries,
                (questionId, stats) -> {
                    double forget = WeightCalculator.forgettingUrgency(stats, now);
                    // 未作答题目无可用特征，直接取满权重，避免无意义模型推理。
                    return stats.size() == 0 ? forget
                            : aiWeightEngine.blendWeight(stats, now, forget,
                                    calibrationGroups.get(questionId), bankId);
                });

        return UserProfile.build(entries,
                // 组级 f1 仅用纯遗忘压力，正确率由 f3 承载，避免重复计权。
                (questionId, stats) -> WeightCalculator.forgettingUrgency(stats, now),
                (questionId, stats) -> {
                    Double composite = compositeUrgency.get(questionId);
                    return composite != null
                            ? composite
                            : WeightCalculator.calculateWeight(stats, now);
                });
    }

    /** 个性化分组的稳定组键：分类优先，其次章节，否则 null（语义簇编号每轮会变，不可持久化）。 */
    private static String calibrationGroupKey(String category, String chapter) {
        if (category != null && !category.trim().isEmpty()) {
            return "k:" + category.trim();
        }
        if (chapter != null && !chapter.trim().isEmpty()) {
            return "h:" + chapter.trim();
        }
        return null;
    }

    /** 错题练习序列。 */
    public QuestionSequence startWrongQuiz(String bankId) {
        return startWrongQuiz(bankId, null);
    }

    /** 章节错题练习；chapter：null=不限，空串=默认章节。 */
    public QuestionSequence startWrongQuiz(String bankId, String chapter) {
        WrongSet wrong = loadWrongSet(bankId, chapter);
        return wrong.ids.isEmpty()
                ? QuestionSequence.empty(wrong.emptyReason)
                : QuestionSequence.of(QuestionSelector.shuffle(wrong.ids));
    }

    /**
     * 当前错题本中可练习的题目 ID（chapter：null=整库，空串=默认章节），保持查询顺序不洗牌。
     * 供答题页恢复旧会话前与最新错题集合对账，避免旧快照漏掉新增错题。
     */
    public List<String> currentWrongQuestionIds(String bankId, String chapter) {
        return new ArrayList<>(loadWrongSet(bankId, chapter).ids);
    }

    /** 装载错题集合：ids 为章节过滤后的可练题目，emptyReason 标注空集合原因码。 */
    private WrongSet loadWrongSet(String bankId, String chapter) {
        List<String> wrongIds = questionProgressDao.getWrongQuestionIds(bankId);
        if (wrongIds == null || wrongIds.isEmpty()) {
            return new WrongSet(new ArrayList<>(), QuestionSequence.REASON_WRONG_NONE);
        }

        List<QuestionEntity> wrongQuestions = loadQuestionsByIdsChunked(bankId, wrongIds);
        if (wrongQuestions.isEmpty()) {
            return new WrongSet(new ArrayList<>(), QuestionSequence.REASON_WRONG_DATA_ERROR);
        }

        List<String> validIds = new ArrayList<>(wrongQuestions.size());
        if (chapter == null) {
            for (QuestionEntity q : wrongQuestions) {
                validIds.add(q.id);
            }
        } else {
            String want = ChapterName.normalize(chapter);
            for (QuestionEntity q : wrongQuestions) {
                if (want.equals(ChapterName.normalize(q.chapter))) {
                    validIds.add(q.id);
                }
            }
        }
        if (validIds.isEmpty()) {
            return new WrongSet(validIds, QuestionSequence.REASON_WRONG_CHAPTER_NONE);
        }
        return new WrongSet(validIds, "");
    }

    /** 分批按 ID 取题并合并结果，避免大错题集合触发 IN 绑定变量上限。 */
    private List<QuestionEntity> loadQuestionsByIdsChunked(String bankId, List<String> ids) {
        List<QuestionEntity> out = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i += QUERY_BATCH) {
            List<String> chunk = ids.subList(i, Math.min(i + QUERY_BATCH, ids.size()));
            List<QuestionEntity> part = questionDao.getByIdsInBank(bankId, chunk);
            if (part != null) {
                out.addAll(part);
            }
        }
        return out;
    }

    /** 错题集合装载结果。 */
    private static final class WrongSet {
        final List<String> ids;
        final String emptyReason;

        WrongSet(List<String> ids, String emptyReason) {
            this.ids = ids;
            this.emptyReason = emptyReason;
        }
    }

    /** 章节题目 ID 序列；chapter：null=不限，空串=默认章节。 */
    private List<String> chapterIds(String bankId, String chapter) {
        if (chapter == null) {
            return questionDao.getIdsByBankId(bankId);
        }
        String normalized = ChapterName.normalize(chapter);
        return normalized.isEmpty()
                ? questionDao.getIdsByBankIdInDefaultChapter(bankId)
                : questionDao.getIdsByBankIdInChapter(bankId, normalized);
    }

    private static int clamp(int value, int total) {
        if (value < 0) {
            return 0;
        }
        return Math.min(value, total);
    }

    private static ModeProgress progress(int doneCount, int total) {
        ModeProgress progress = new ModeProgress();
        progress.done = doneCount;
        progress.total = total;
        progress.percent = total <= 0 ? 0.0 : Math.round(doneCount * 1000.0 / total) / 10.0;
        return progress;
    }
}
