package app.quiz.data;

import android.util.Log;

import androidx.room3.RoomDatabase;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import app.quiz.BuildConfig;
import app.quiz.data.ai.AiWeightEngine;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.dao.QuizSessionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.ProgressEntity;
import app.quiz.data.entity.QuestionProgressEntity;
import app.quiz.data.repository.SemanticEmbeddingRepository;
import app.quiz.data.util.BankUuids;
import app.quiz.data.util.ProgressBackup;
import app.quiz.data.util.ProgressJson;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 单题库进度备份管理器：单个 UTF-8 明文 JSON 文件（见 {@link ProgressBackup}）。
 *
 * 备份只包含「已作答题目」的进度，不包含答题会话（会话含未作答的整轮题目序列）。
 * 题库标识、导出信息、AI 校准参数与逐题进度同处一个 JSON 对象（version=1，全小写下划线字段）。
 *
 * 恢复只接受当前版本备份；题库优先按 uuid 匹配，未命中再回退 bankId。
 * AI 校准参数仅在备份样本数多于本地时回写，避免样本较少的备份覆盖本地学习结果。
 */
public final class BackupManager {

    private static final String TAG = "BackupManager";

    /** 每行 7 列，100 行=700 参数，规避 SQLite 999 限制 */
    private static final int QUESTION_BATCH = 100;

    private static final String PROGRESS_USER_ID = "current_user";

    private final Gson gson;
    private final BankDao bankDao;
    private final ProgressDao progressDao;
    private final QuestionDao questionDao;
    private final QuestionProgressDao questionProgressDao;
    private final QuizSessionDao quizSessionDao;
    private final RoomDatabase database;
    private final AiWeightEngine aiWeightEngine;
    private final SemanticEmbeddingRepository embeddingRepository;

    public BackupManager(Gson gson, BankDao bankDao, ProgressDao progressDao,
            QuestionDao questionDao, QuestionProgressDao questionProgressDao,
            QuizSessionDao quizSessionDao, RoomDatabase database, AiWeightEngine aiWeightEngine,
            SemanticEmbeddingRepository embeddingRepository) {
        this.gson = gson;
        this.bankDao = bankDao;
        this.progressDao = progressDao;
        this.questionDao = questionDao;
        this.questionProgressDao = questionProgressDao;
        this.quizSessionDao = quizSessionDao;
        this.database = database;
        this.aiWeightEngine = aiWeightEngine;
        this.embeddingRepository = embeddingRepository;
    }

    /** 仅导出当前激活题库中已作答题目的进度。 */
    public byte[] exportBackup() throws Exception {
        ProgressEntity progress = progressDao.getById(PROGRESS_USER_ID);
        String activeBankId = progress != null ? progress.activeBankId : null;
        BankEntity bank = activeBankId == null ? null : bankDao.getById(activeBankId);
        if (bank == null) {
            throw new IllegalArgumentException("请先选择题库再备份");
        }

        List<ProgressBackup.Question> answered = collectAnswered(bank.bankId);
        if (answered.isEmpty()) {
            throw new IllegalArgumentException("当前题库还没有可备份的练习进度");
        }

        String json = ProgressBackup.build(ensureUuid(bank), bank.bankId, displayName(bank),
                System.currentTimeMillis(), BuildConfig.VERSION_NAME,
                aiWeightEngine.calibrationA(bank.bankId),
                aiWeightEngine.calibrationB(bank.bankId),
                aiWeightEngine.sampleCount(bank.bankId),
                aiWeightEngine.featureWeights(bank.bankId),
                aiWeightEngine.groupBiases(bank.bankId), answered);
        return json.getBytes(StandardCharsets.UTF_8);
    }

    /** 仅解析进度备份 JSON，不写入 DB，供恢复前确认。 */
    public DecodedBackup decodeBackupOnly(byte[] data) throws Exception {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("备份文件为空");
        }
        ProgressBackup.Backup backup =
                ProgressBackup.parse(new String(data, StandardCharsets.UTF_8));
        if (backup.questions.isEmpty()) {
            throw new IllegalArgumentException("备份中没有已做题数据");
        }
        BankEntity target = resolveTargetBank(backup.uuid, backup.bankId);
        return new DecodedBackup(backup, target);
    }

    /** 从进度备份 JSON 合并恢复进度。 */
    public RestoreResult importBackup(byte[] data) throws Exception {
        return restorePayload(decodeBackupOnly(data));
    }

    /** 仅覆盖备份题库的旧进度；本地找不到对应题库时跳过，其它题库保持不变。 */
    private RestoreResult restorePayload(DecodedBackup decoded) {
        BankEntity target = decoded.targetBank;
        if (target == null) {
            return new RestoreResult(0, 1);
        }
        String bankId = target.bankId;
        Set<String> existingIds = new HashSet<>(questionDao.getIdsByBankId(bankId));
        List<QuestionProgressEntity> questionProgress =
                buildAnsweredRows(bankId, decoded.backup.questions, existingIds);

        AppDatabase.runInTransaction(database, () -> {
            questionProgressDao.deleteByBankId(bankId);
            quizSessionDao.deleteResultsByBankId(bankId);
            quizSessionDao.deleteSessionsByBankId(bankId);

            for (int i = 0; i < questionProgress.size(); i += QUESTION_BATCH) {
                int end = Math.min(i + QUESTION_BATCH, questionProgress.size());
                questionProgressDao.upsertAll(questionProgress.subList(i, end));
            }

            // 按恢复后的实际进度重算题库级计数缓存。
            QuestionProgressDao.BankProgressCounts counts =
                    questionProgressDao.getCountsForBank(bankId);
            if (counts != null) {
                bankDao.setProgressCounts(bankId, counts.doneCount, counts.wrongCount,
                        counts.sequentialDone, counts.weightedDone);
            }

            ProgressEntity progress = progressDao.getById(PROGRESS_USER_ID);
            if (progress == null) {
                progress = new ProgressEntity();
                progress.userId = PROGRESS_USER_ID;
            }
            progress.activeBankId = bankId;
            progressDao.upsert(progress);
        });

        applyCalibration(decoded.backup.ai, bankId);
        // 恢复进度后排队补生成该题库缺失的语义向量，不阻塞恢复返回。
        embeddingRepository.refreshAfterImport(bankId);
        return new RestoreResult(1, 0);
    }

    /** 备份样本数多于本地该题库样本数时才覆盖校准参数；返回是否写入。 */
    private boolean applyCalibration(ProgressBackup.Ai calibration, String bankId) {
        if (calibration == null || aiWeightEngine == null) {
            return false;
        }
        return aiWeightEngine.restoreCalibration(
                bankId, calibration.a, calibration.b, calibration.weights, calibration.groups,
                calibration.samples);
    }

    /** 仅导出已作答题目；题目按 id 排序，保证同一进度多次导出结果稳定。 */
    private List<ProgressBackup.Question> collectAnswered(String bankId) {
        List<QuestionProgressEntity> rows = questionProgressDao.getByBankId(bankId);
        List<ProgressBackup.Question> answered = new ArrayList<>();
        if (rows == null) {
            return answered;
        }
        for (QuestionProgressEntity row : rows) {
            if (row.questionId == null || !isAnswered(row)) {
                continue;
            }
            ProgressBackup.Question question = new ProgressBackup.Question();
            question.questionId = row.questionId;
            question.sequentialDone = row.sequentialDone;
            question.weightedDone = row.weightedDone;
            question.wrongStreak = Math.max(0, row.wrongStreak);
            question.inWrongBook = row.inWrongBook;
            if (row.statsJson != null && !row.statsJson.isEmpty()) {
                try {
                    question.statsJson = JsonParser.parseString(row.statsJson).getAsJsonObject();
                } catch (RuntimeException e) {
                    Log.w(TAG, "跳过无法解析的单题 stats: " + row.questionId, e);
                }
            }
            answered.add(question);
        }
        answered.sort(Comparator.comparing(a -> a.questionId));
        return answered;
    }

    /** 任一进度信号都视为已作答，避免stats 已写入但标记未落盘时漏导出。 */
    private static boolean isAnswered(QuestionProgressEntity row) {
        return row.doneOnce || row.sequentialDone || row.weightedDone
                || row.inWrongBook || row.wrongStreak > 0
                || (row.statsJson != null && !row.statsJson.isEmpty());
    }

    /** 仅恢复本地实际存在的题目，避免外键约束失败或写入孤儿进度。 */
    private List<QuestionProgressEntity> buildAnsweredRows(String bankId,
            List<ProgressBackup.Question> questions, Set<String> existingIds) {
        List<QuestionProgressEntity> rows = new ArrayList<>(questions.size());
        for (ProgressBackup.Question question : questions) {
            if (question.questionId == null || !existingIds.contains(question.questionId)) {
                continue;
            }
            QuestionProgressEntity entity = new QuestionProgressEntity();
            entity.bankId = bankId;
            entity.questionId = question.questionId;
            // 备份只包含已做题，doneOnce 恒为 true
            entity.doneOnce = true;
            entity.sequentialDone = question.sequentialDone;
            entity.weightedDone = question.weightedDone;
            entity.wrongStreak = Math.max(0, question.wrongStreak);
            entity.inWrongBook = question.inWrongBook || entity.wrongStreak > 0;
            entity.statsJson = question.statsJson == null ? null
                    : gson.toJson(ProgressJson.ensureStatsVersion(question.statsJson.deepCopy()));
            rows.add(entity);
        }
        return rows;
    }

    /** 备份清单使用题库自身的非空 uuid。 */
    private String ensureUuid(BankEntity bank) {
        String existing = BankUuids.normalize(bank.uuid);
        if (existing == null) {
            throw new IllegalStateException("题库缺少 uuid: " + bank.bankId);
        }
        return existing;
    }

    private static String displayName(BankEntity bank) {
        return bank.name == null || bank.name.trim().isEmpty() ? "未命名题库" : bank.name.trim();
    }

    /** 优先按 uuid 匹配本地题库，未命中再退回 bankId。 */
    private BankEntity resolveTargetBank(String uuid, String bankId) {
        if (uuid != null) {
            BankEntity byUuid = bankDao.getByUuid(uuid);
            if (byUuid != null) {
                return byUuid;
            }
        }
        return bankId == null ? null : bankDao.getById(bankId);
    }

    /** 解析后的备份：题库标识 + 本地目标题库 + 逐题进度。 */
    public static final class DecodedBackup {
        public final ProgressBackup.Backup backup;
        /** 本地匹配到的题库；null 表示本地缺少该题库，恢复时跳过。 */
        public final BankEntity targetBank;

        private DecodedBackup(ProgressBackup.Backup backup, BankEntity targetBank) {
            this.backup = backup;
            this.targetBank = targetBank;
        }
    }

    public static final class RestoreResult {
        /** 成功合并回本地题库的数量 */
        public final int restoredBankCount;
        /** 备份中存在但本地无对应题库、被跳过的数量 */
        public final int skippedBankCount;

        public RestoreResult(int restoredBankCount, int skippedBankCount) {
            this.restoredBankCount = restoredBankCount;
            this.skippedBankCount = skippedBankCount;
        }
    }
}
