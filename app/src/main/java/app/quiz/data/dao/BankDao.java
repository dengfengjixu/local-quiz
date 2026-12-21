package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.Upsert;


import java.util.List;
import app.quiz.data.entity.BankEntity;

@Dao
public interface BankDao {

    /** 使用 Upsert（而非 REPLACE 的删后插入），避免触发子表外键级联删除。 */
    @Upsert
    void upsert(BankEntity bank);

    @Upsert
    void upsertAll(List<BankEntity> banks);

    @Query("SELECT * FROM question_banks ORDER BY created_at DESC")
    List<BankEntity> getAll();

    @Query("SELECT * FROM question_banks WHERE bank_id = :bankId LIMIT 1")
    BankEntity getById(String bankId);

    @Query("SELECT * FROM question_banks WHERE uuid = :uuid LIMIT 1")
    BankEntity getByUuid(String uuid);

    @Query("DELETE FROM question_banks WHERE bank_id = :bankId")
    void deleteById(String bankId);

    @Query("DELETE FROM question_banks")
    void deleteAll();

    @Query("UPDATE question_banks SET question_count = :count, updated_at = :updatedAt WHERE bank_id = :bankId")
    void updateQuestionCount(String bankId, int count, long updatedAt);

    /** 判答时增量维护题库级进度计数缓存，并用 MAX 兜底避免负数。 */
    @Query("UPDATE question_banks SET " +
            "done_count = MAX(0, done_count + :doneDelta), " +
            "wrong_count = MAX(0, wrong_count + :wrongDelta), " +
            "sequential_done = MAX(0, sequential_done + :sequentialDelta), " +
            "weighted_done = MAX(0, weighted_done + :weightedDelta) " +
            "WHERE bank_id = :bankId")
    void applyProgressDelta(String bankId, int doneDelta, int wrongDelta,
            int sequentialDelta, int weightedDelta);

    /** 恢复备份、重算统计时直接覆盖题库级进度计数缓存。 */
    @Query("UPDATE question_banks SET done_count = :done, wrong_count = :wrong, " +
            "sequential_done = :sequential, weighted_done = :weighted WHERE bank_id = :bankId")
    void setProgressCounts(String bankId, int done, int wrong, int sequential, int weighted);
}
