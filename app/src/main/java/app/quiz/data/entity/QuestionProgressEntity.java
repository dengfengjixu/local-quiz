package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;

/**
 * 题目练习进度（复合主键 bankId+questionId）。
 *
 * statsJson：FSRS 状态、统计与融合权重（随进度备份、恢复）。
 * 完成标记、连错次数与错题本标记为独立列：每答一题只更新本行。
 *
 * 外键指向题库与题目（复合主键），删库/删题时由数据库级联清理，避免孤儿进度。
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

    /** 是否至少作答过一次（等价于旧 doneIds 数组成员） */
    @ColumnInfo(name = "done_once", defaultValue = "0")
    public boolean doneOnce;

    /** 是否在顺序练习中作答过（章节完成度判定） */
    @ColumnInfo(name = "sequential_done", defaultValue = "0")
    public boolean sequentialDone;

    /** 是否在权重优先中作答过 */
    @ColumnInfo(name = "weighted_done", defaultValue = "0")
    public boolean weightedDone;

    /** 当前连续答错次数；任意模式答对清零，仅用于连错惩罚与 AI 特征。 */
    @ColumnInfo(name = "wrong_streak", defaultValue = "0")
    public int wrongStreak;

    /** 是否在错题本中；任意模式答错置为 true，仅在错题重练模式答对时移出。 */
    @ColumnInfo(name = "in_wrong_book", defaultValue = "0")
    public boolean inWrongBook;
}
