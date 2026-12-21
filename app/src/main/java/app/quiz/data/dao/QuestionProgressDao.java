package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.Upsert;

import java.util.List;
import app.quiz.data.entity.QuestionProgressEntity;

/**
 * 单题进度 DAO。
 *
 * 完成标记 / 错题次数以列维护，进度统计用聚合查询完成，
 * 避免每答一题重写题库级 JSON 整包。
 * 批量 upsertAll 用于备份恢复与题库级进度合并，内部分批提交（每批 300 行）
 * 以规避 SQLite 999 参数上限（每行 7 列，由调用方控制批次大小）。
 */
@Dao
public interface QuestionProgressDao {

    @Upsert
    void upsert(QuestionProgressEntity entity);

    @Upsert
    void upsertAll(List<QuestionProgressEntity> entities);

    @Query("SELECT * FROM question_progress WHERE bank_id = :bankId AND question_id = :questionId LIMIT 1")
    QuestionProgressEntity getById(String bankId, String questionId);

    @Query("SELECT * FROM question_progress WHERE bank_id = :bankId")
    List<QuestionProgressEntity> getByBankId(String bankId);

    @Query("SELECT question_id FROM question_progress WHERE bank_id = :bankId AND sequential_done = 1")
    List<String> getSequentialDoneIds(String bankId);

    @Query("SELECT question_id FROM question_progress WHERE bank_id = :bankId AND in_wrong_book = 1")
    List<String> getWrongQuestionIds(String bankId);

    /** 单题库完成 / 错题本 / 模式完成计数，用于恢复或重建题库级缓存。 */
    @Query("SELECT :bankId AS bankId, " +
            "COALESCE(SUM(CASE WHEN done_once = 1 THEN 1 ELSE 0 END), 0) AS doneCount, " +
            "COALESCE(SUM(CASE WHEN in_wrong_book = 1 THEN 1 ELSE 0 END), 0) AS wrongCount, " +
            "COALESCE(SUM(CASE WHEN sequential_done = 1 THEN 1 ELSE 0 END), 0) AS sequentialDone, " +
            "COALESCE(SUM(CASE WHEN weighted_done = 1 THEN 1 ELSE 0 END), 0) AS weightedDone " +
            "FROM question_progress WHERE bank_id = :bankId")
    BankProgressCounts getCountsForBank(String bankId);

    @Query("DELETE FROM question_progress WHERE bank_id = :bankId")
    void deleteByBankId(String bankId);

    @Query("DELETE FROM question_progress")
    void deleteAll();

    /** 聚合投影：字段名与 SQL 别名严格对应。 */
    class BankProgressCounts {
        public String bankId;
        public int doneCount;
        public int wrongCount;
        public int sequentialDone;
        public int weightedDone;
    }
}
