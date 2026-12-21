package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;

/**
 * 题目的派生语义向量与聚类结果。
 * 独立于 questions 表，避免复习查询加载向量 BLOB；题目删除时由外键级联清理。
 */
@Entity(tableName = "question_embeddings",
        primaryKeys = { "bank_id", "question_id" },
        foreignKeys = @ForeignKey(entity = QuestionEntity.class,
                parentColumns = { "bank_id", "id" },
                childColumns = { "bank_id", "question_id" },
                onDelete = ForeignKey.CASCADE))
public class QuestionEmbeddingEntity {
    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId = "";

    @NonNull
    @ColumnInfo(name = "question_id")
    public String questionId = "";

    /** L2 归一化后的 float 数组（LiteRT 语义向量或哈希兜底向量）。 */
    @NonNull
    public byte[] vector = new byte[0];

    /** -1 表示尚未参与聚类。 */
    @ColumnInfo(name = "cluster_id", defaultValue = "-1")
    public int clusterId = -1;

    @ColumnInfo(name = "updated_at", defaultValue = "0")
    public long updatedAt;
}
