package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;
import androidx.room3.Ignore;
import androidx.room3.Index;
import androidx.room3.PrimaryKey;

/**
 * 用户进度（user_progress，固定单行 userId="current_user"）。
 * activeBankId 外键指向 question_banks，题库删除时由数据库置空。
 */
@Entity(tableName = "user_progress",
        indices = @Index(value = "active_bank_id"),
        foreignKeys = @ForeignKey(entity = BankEntity.class,
                parentColumns = "bank_id",
                childColumns = "active_bank_id",
                onDelete = ForeignKey.SET_NULL))
public class ProgressEntity {
    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "user_id")
    public String userId = "";

    @ColumnInfo(name = "active_bank_id")
    public String activeBankId;

    public ProgressEntity() {
    }

    @Ignore
    public ProgressEntity(@NonNull String userId, String activeBankId) {
        this.userId = userId;
        this.activeBankId = activeBankId;
    }
}
