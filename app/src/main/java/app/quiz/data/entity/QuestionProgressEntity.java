package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;

/**
 * 题目练习进度（主键 bankId+questionId，外键级联清理）。
 * statsJson 存 FSRS 状态与融合权重（随备份恢复）；完成标记、连错、错题本为独立列，每题仅更新本行。
 */
@Entity(tableName = "question_progress",
        primaryKeys = { "bank_id", "question_id" },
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
public class QuestionProgressEntity {
    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId;
    @NonNull
    @ColumnInfo(name = "question_id")
    public String questionId;
    @ColumnInfo(name = "stats_json")
    public String statsJson;

    /** 是否至少作答过一次。 */
    @ColumnInfo(name = "done_once", defaultValue = "0")
    public boolean doneOnce;

    /** 是否在顺序练习中作答过（用于章节完成度判定）。 */
    @ColumnInfo(name = "sequential_done", defaultValue = "0")
    public boolean sequentialDone;

    /** 是否在权重优先中作答过。 */
    @ColumnInfo(name = "weighted_done", defaultValue = "0")
    public boolean weightedDone;

    /** 连续答错次数；任意模式答对清零，用于连错惩罚与 AI 特征。 */
    @ColumnInfo(name = "wrong_streak", defaultValue = "0")
    public int wrongStreak;

    /** 是否在错题本；任意模式答错置 true，仅错题重练模式答对时移出。 */
    @ColumnInfo(name = "in_wrong_book", defaultValue = "0")
    public boolean inWrongBook;
}
