package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.Upsert;

import app.quiz.data.entity.QuestionEmbeddingEntity;

import java.util.List;

@Dao
public interface QuestionEmbeddingDao {
    @Upsert
    void upsertAll(List<QuestionEmbeddingEntity> embeddings);

    @Query("SELECT * FROM question_embeddings WHERE bank_id = :bankId ORDER BY question_id")
    List<QuestionEmbeddingEntity> getByBankId(String bankId);

    @Query("SELECT * FROM question_embeddings ORDER BY bank_id, question_id")
    List<QuestionEmbeddingEntity> getAll();

    /** 只取聚类结果，供权重分组的语义簇口径使用（不加载向量 BLOB）。 */
    @Query("SELECT question_id AS questionId, cluster_id AS clusterId " +
            "FROM question_embeddings WHERE bank_id = :bankId")
    List<ClusterRow> getClusterRows(String bankId);

    /** 已带语义簇的题目数量（cluster_id >= 0）。 */
    @Query("SELECT COUNT(*) FROM question_embeddings WHERE bank_id = :bankId AND cluster_id >= 0")
    int countClustered(String bankId);

    /** 已形成的语义簇数量，供首页展示聚类结果。 */
    @Query("SELECT COUNT(DISTINCT cluster_id) FROM question_embeddings WHERE bank_id = :bankId AND cluster_id >= 0")
    int countClusterGroups(String bankId);

    /** 题目与所属语义簇投影。 */
    class ClusterRow {
        public String questionId;
        public int clusterId;
    }
}
