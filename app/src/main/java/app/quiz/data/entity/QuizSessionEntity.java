package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;

/**
 * 一轮答题会话（每个题库 × 模式 × 章节范围一行）。
 *
 * chapterKey 区分会话范围：""=整库会话，"c:"+章节=该章节会话（"c:" 即默认章节），
 * 因此切换章节答题时各自的进度互不覆盖。
 *
 * idsJson 只在会话创建时写一次；每次判答只更新 currentIndex
 * 与 quiz_session_results 的单行结果，避免整包重写。
 * 所属题库删除时会话由外键级联清理。
 */
@Entity(tableName = "quiz_sessions",
        primaryKeys = { "bank_id", "mode", "chapter_key" },
        foreignKeys = @ForeignKey(entity = BankEntity.class,
                parentColumns = "bank_id",
                childColumns = "bank_id",
                onDelete = ForeignKey.CASCADE))
public class QuizSessionEntity {
    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId;
    @NonNull
    public String mode;
    @NonNull
    @ColumnInfo(name = "chapter_key")
    public String chapterKey = "";

    /** 当前待答位置 */
    @ColumnInfo(name = "current_index")
    public int currentIndex;

    /** 本轮题目 ID 序列（JSON 字符串，仅在会话创建时写入） */
    @NonNull
    @ColumnInfo(name = "ids_json")
    public String idsJson = "[]";
}
