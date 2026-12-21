package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.Ignore;
import androidx.room3.Index;
import androidx.room3.PrimaryKey;

/** 题库表（主键 bankId，列表按 createdAt 倒序） */
@Entity(
        tableName = "question_banks",
        indices = {@Index(value = "uuid", unique = true)}
)
public class BankEntity {

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId;
    /** manifest.json 中的稳定题库标识，非空且唯一。 */
    @NonNull
    public String uuid = "";
    public String name;
    public String category;
    @ColumnInfo(name = "question_count")
    public int questionCount;
    /** 题库级进度计数缓存：随判答、恢复、清空进度在事务内同步更新，首页读取 O(1)。 */
    @ColumnInfo(name = "done_count", defaultValue = "0")
    public int doneCount;
    @ColumnInfo(name = "wrong_count", defaultValue = "0")
    public int wrongCount;
    @ColumnInfo(name = "sequential_done", defaultValue = "0")
    public int sequentialDone;
    @ColumnInfo(name = "weighted_done", defaultValue = "0")
    public int weightedDone;
    @ColumnInfo(name = "created_at")
    public long createdAt;
    @ColumnInfo(name = "updated_at")
    public long updatedAt;

    /** Room / Gson 反序列化所需无参构造 */
    public BankEntity() {
    }

    @Ignore
    public BankEntity(String bankId, String uuid, String name, int questionCount,
            long createdAt, long updatedAt, String category) {
        this.bankId = bankId;
        this.uuid = uuid == null ? "" : uuid;
        this.name = name;
        this.questionCount = questionCount;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.category = category;
    }
}
