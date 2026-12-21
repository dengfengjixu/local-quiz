package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;
import androidx.room3.Index;

/**
 * 会话中已答题目的单条结果。
 *
 * 以 (bankId, mode, chapterKey, questionId) 为主键，答一题只 upsert 一行，
 * 用于恢复后保持本轮正确率统计完整，并保证不同章节会话的结果互不串扰。
 * 外键级联指向题库与题目：删库或删题时结果行自动清理。
 */
@Entity(tableName = "quiz_session_results",
        primaryKeys = { "bank_id", "mode", "chapter_key", "question_id" },
        indices = @Index(value = { "bank_id", "question_id" }),
        foreignKeys = {
                @ForeignKey(entity = BankEntity.class,
                        parentColumns = "bank_id",
                        childColumns = "bank_id",
                        onDelete = ForeignKey.CASCADE),
                @ForeignKey(entity = QuestionEntity.class,
                        parentColumns = { "bank_id", "id" },
                        childColumns = { "bank_id", "question_id" },
                        onDelete = ForeignKey.CASCADE)
        })
public class QuizSessionResultEntity {
    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId;
    @NonNull
    public String mode;
    @NonNull
    @ColumnInfo(name = "chapter_key")
    public String chapterKey = "";
    @NonNull
    @ColumnInfo(name = "question_id")
    public String questionId;
    public boolean ok;
}
