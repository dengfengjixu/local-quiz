package app.quiz.data.repository;

import android.content.Context;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import app.quiz.data.AppDatabase;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionEmbeddingDao;
import app.quiz.data.entity.QuestionEmbeddingEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.util.QuestionClusterer;
import app.quiz.data.util.TextEmbedder;
import app.quiz.data.util.TextVectorizer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 入库后的语义向量生成与聚类刷新。复习链路不持有本类，也不会触发向量或聚类计算。
 * 题库导入提交后立即生成缺失向量并完成聚类；应用启动时补算缺失数据。
 *
 * 向量来源：LiteRT 端侧中文语义模型（{@link TextEmbedder}）；模型不可用时回退
 * {@link TextVectorizer} 哈希向量。两者维度不同，切换时旧向量会按维度校验自动重算。
 */
public final class SemanticEmbeddingRepository {
    private static final String TAG = "SemanticEmbedding";
    private static final int WRITE_BATCH_SIZE = 100;
    private static final int PROGRESS_STEP = 10;

    private final AppDatabase database;
    private final QuestionDao questionDao;
    private final QuestionEmbeddingDao embeddingDao;
    private final Context appContext;
    /** 惰性初始化：模型加载（数十 MB 资产 + 解释器）只发生在语义后台线程上。 */
    private volatile TextEmbedder embedder;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "semantic-embedding");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    /** 后台向量 / 聚类任务的实时状态，供界面展示聚类进度与结果。 */
    private final MutableLiveData<ClusterProgress> clusterProgress =
            new MutableLiveData<>(ClusterProgress.idle());

    /** 语义向量 / 聚类后台任务的实时状态。 */
    public static final class ClusterProgress {
        public final boolean running;
        public final boolean clustering;
        public final int processed;
        public final int total;
        public final boolean failed;

        ClusterProgress(boolean running, boolean clustering, int processed, int total,
                boolean failed) {
            this.running = running;
            this.clustering = clustering;
            this.processed = processed;
            this.total = total;
            this.failed = failed;
        }

        static ClusterProgress idle() {
            return new ClusterProgress(false, false, 0, 0, false);
        }
    }

    /** 题库维度的聚类统计（持久化自数据库）。 */
    public static final class BankClusterStats {
        public final int total;
        public final int clustered;
        public final int groups;

        public BankClusterStats(int total, int clustered, int groups) {
            this.total = total;
            this.clustered = clustered;
            this.groups = groups;
        }
    }

    public LiveData<ClusterProgress> getClusterProgress() {
        return clusterProgress;
    }

    /** 读取题库的聚类统计，用于恢复界面状态（如冷启动 / 回到首页时）。 */
    public BankClusterStats getClusterStats(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return new BankClusterStats(0, 0, 0);
        }
        return new BankClusterStats(
                questionDao.countByBankId(bankId),
                embeddingDao.countClustered(bankId),
                embeddingDao.countClusterGroups(bankId));
    }

    private void publishProgress(boolean running, boolean clustering, int processed, int total) {
        clusterProgress.postValue(new ClusterProgress(
                running, clustering, processed, total, false));
    }

    private void publishIdle() {
        clusterProgress.postValue(ClusterProgress.idle());
    }

    private void publishFailed() {
        clusterProgress.postValue(new ClusterProgress(false, false, 0, 0, true));
    }

    public SemanticEmbeddingRepository(AppDatabase database) {
        this(database, null);
    }

    public SemanticEmbeddingRepository(AppDatabase database, Context context) {
        this.database = database;
        this.questionDao = database.questionDao();
        this.embeddingDao = database.questionEmbeddingDao();
        this.appContext = context == null ? null : context.getApplicationContext();
    }

    /** 取向量器；首次调用发生在后台线程，避免拖慢应用启动。 */
    private TextEmbedder embedder() {
        TextEmbedder local = embedder;
        if (local == null) {
            synchronized (this) {
                local = embedder;
                if (local == null) {
                    local = TextEmbedder.create(appContext);
                    embedder = local;
                }
            }
        }
        return local;
    }

    /**
     * 导入链路调用：仅排队到专用语义后台线程生成缺失向量，不执行聚类。
     * 聚类已移出导入链路，进入权重优先时由 {@link #ensureClusteredSync(String)} 兜底补齐。
     * 不阻塞导入返回；失败只记录日志，不影响已提交的题库数据。
     */
    public void refreshAfterImport(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return;
        }
        executor.execute(() -> {
            try {
                generateMissing(bankId);
                publishIdle();
            } catch (RuntimeException e) {
                Log.e(TAG, "导入后语义向量生成失败，将在下次启动时补算", e);
                publishFailed();
            }
        });
    }

    /**
     * 权重优先前的同步兜底：当该题库存在 clusterId < 0 的题目，且题库内
     * 全部题目都已有当前维度的完整向量时，先同步补一次聚类再返回。
     *
     * @return true 表示执行了聚类；条件不满足或失败时返回 false（调用方回退分类/章节分组）
     */
    public boolean ensureClusteredSync(String bankId) {
        if (bankId == null || bankId.isEmpty()) {
            return false;
        }
        try {
            List<QuestionEmbeddingEntity> rows = embeddingDao.getByBankId(bankId);
            if (rows == null || rows.isEmpty()) {
                return false;
            }
            boolean hasUnclustered = false;
            for (QuestionEmbeddingEntity row : rows) {
                if (row.clusterId < 0) {
                    hasUnclustered = true;
                    break;
                }
            }
            if (!hasUnclustered) {
                return false;
            }
            int questionCount = questionDao.countByBankId(bankId);
            if (questionCount <= 0 || rows.size() != questionCount) {
                return false;
            }
            int expectedBytes = embedder().dimensions() * Float.BYTES;
            for (QuestionEmbeddingEntity row : rows) {
                if (row.vector == null || row.vector.length != expectedBytes) {
                    return false;
                }
            }
            publishProgress(true, true, 0, 0);
            clusterBanks(Collections.singletonList(bankId));
            publishIdle();
            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "权重优先前同步聚类失败，回退分类/章节分组", e);
            publishFailed();
            return false;
        }
    }

    /**
     * 同步生成该题库缺失的向量后立即刷新聚类（自测与性能测量使用）。
     * 失败只记录日志，不影响已提交的题库数据。
     */
    public void refreshNow(String bankId) {
        try {
            Set<String> pending = generateMissing(bankId);
            pending.add(bankId);
            publishProgress(true, true, 0, 0);
            clusterBanks(pending);
            publishIdle();
        } catch (RuntimeException e) {
            Log.e(TAG, "导入后语义向量/聚类刷新失败，将在下次启动时补算", e);
            publishFailed();
        }
    }

    /** 应用启动时补算缺失数据；不属于任何复习调用链。 */
    public void generateMissingAsync() {
        executor.execute(() -> {
            try {
                Set<String> pending = generateMissing(null);
                if (!pending.isEmpty()) {
                    publishProgress(true, true, 0, 0);
                    clusterBanks(pending);
                }
                publishIdle();
            } catch (RuntimeException e) {
                Log.e(TAG, "后台语义向量生成失败，将在下次启动时补算", e);
                publishFailed();
            }
        });
    }

    /** 生成缺失向量，返回需要（重新）聚类的题库集合。 */
    private Set<String> generateMissing(String bankId) {
        List<QuestionEntity> questions = bankId == null
                ? questionDao.getAll()
                : questionDao.getByBankId(bankId);
        List<QuestionEmbeddingEntity> existing = bankId == null
                ? embeddingDao.getAll()
                : embeddingDao.getByBankId(bankId);
        Map<String, QuestionEmbeddingEntity> existingByKey = new HashMap<>();
        Set<String> pending = new LinkedHashSet<>();
        for (QuestionEmbeddingEntity embedding : existing) {
            existingByKey.put(key(embedding.bankId, embedding.questionId), embedding);
            if (embedding.clusterId < 0) {
                pending.add(embedding.bankId);
            }
        }
        if (questions.isEmpty()) {
            return pending;
        }

        int total = questions.size();
        int processed = 0;
        publishProgress(true, false, 0, total);

        TextEmbedder embedder = embedder();
        int dimensions = embedder.dimensions();
        boolean modelAvailable = embedder.isModelAvailable();
        int skipped = 0;
        long now = System.currentTimeMillis();
        List<QuestionEmbeddingEntity> generated = new ArrayList<>();
        for (QuestionEntity question : questions) {
            processed++;
            QuestionEmbeddingEntity current = existingByKey.get(key(question.bankId, question.id));
            if (hasCurrentVector(current, dimensions)) {
                if (processed % PROGRESS_STEP == 0 || processed == total) {
                    publishProgress(true, false, processed, total);
                }
                continue;
            }
            pending.add(question.bankId);
            float[] vector = embedder.embed(question.content, question.options);
            if (vector == null) {
                if (modelAvailable) {
                    // 模型推理异常：不写入维度不符的兜底向量，避免聚类混用不同维度的向量。
                    skipped++;
                } else {
                    vector = TextVectorizer.vectorize(
                            question.content, question.options, question.category);
                }
            }
            if (vector != null) {
                QuestionEmbeddingEntity embedding = new QuestionEmbeddingEntity();
                embedding.bankId = question.bankId;
                embedding.questionId = question.id;
                embedding.vector = TextVectorizer.encode(vector);
                embedding.updatedAt = now;
                generated.add(embedding);
            }
            if (processed % PROGRESS_STEP == 0 || processed == total) {
                publishProgress(true, false, processed, total);
            }
        }
        for (int start = 0; start < generated.size(); start += WRITE_BATCH_SIZE) {
            int end = Math.min(start + WRITE_BATCH_SIZE, generated.size());
            embeddingDao.upsertAll(generated.subList(start, end));
        }
        if (skipped > 0) {
            Log.w(TAG, "语义向量生成跳过 " + skipped + " 条（模型推理失败）");
        }
        if (!generated.isEmpty()) {
            Log.i(TAG, "生成语义向量 " + generated.size() + " 条（维度 " + dimensions + "）");
        }
        return pending;
    }

    /** 对指定题库立即执行余弦 K-means，并把新的 clusterId 批量写回。 */
    private void clusterBanks(Collection<String> bankIds) {
        if (bankIds == null || bankIds.isEmpty()) {
            return;
        }
        int dimensions = embedder().dimensions();
        int expectedBytes = dimensions * Float.BYTES;
        List<QuestionEmbeddingEntity> changedRows = new ArrayList<>();
        for (String bankId : bankIds) {
            List<QuestionEmbeddingEntity> rows = embeddingDao.getByBankId(bankId);
            if (rows == null || rows.isEmpty()) {
                continue;
            }
            List<QuestionEmbeddingEntity> validRows = new ArrayList<>(rows.size());
            List<float[]> vectors = new ArrayList<>(rows.size());
            for (QuestionEmbeddingEntity row : rows) {
                if (row.vector != null && row.vector.length == expectedBytes) {
                    validRows.add(row);
                    vectors.add(TextVectorizer.decode(row.vector));
                } else if (row.clusterId >= 0) {
                    // 维度不符（旧模型向量）的题目退出语义分组，回退分类 / 章节口径。
                    row.clusterId = -1;
                    changedRows.add(row);
                }
            }
            if (validRows.isEmpty()) {
                continue;
            }
            int[] assignments = QuestionClusterer.cluster(vectors);
            boolean changed = false;
            for (int i = 0; i < validRows.size(); i++) {
                if (validRows.get(i).clusterId != assignments[i]) {
                    validRows.get(i).clusterId = assignments[i];
                    changed = true;
                }
            }
            if (changed) {
                changedRows.addAll(validRows);
            }
        }
        if (changedRows.isEmpty()) {
            return;
        }
        AppDatabase.runInTransaction(database, () -> {
            for (int start = 0; start < changedRows.size(); start += WRITE_BATCH_SIZE) {
                int end = Math.min(start + WRITE_BATCH_SIZE, changedRows.size());
                embeddingDao.upsertAll(changedRows.subList(start, end));
            }
        });
        Log.i(TAG, "语义聚类刷新完成，更新 " + changedRows.size() + " 条");
    }

    private static boolean hasCurrentVector(QuestionEmbeddingEntity embedding, int dimensions) {
        return embedding != null && embedding.vector != null
                && embedding.vector.length == dimensions * Float.BYTES;
    }

    private static String key(String bankId, String questionId) {
        return bankId + '\u0000' + questionId;
    }
}
