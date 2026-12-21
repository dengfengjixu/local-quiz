package app.quiz.data.dao;

import androidx.room3.Dao;
import androidx.room3.Query;
import androidx.room3.RawQuery;
import androidx.room3.RoomRawQuery;
import androidx.room3.Upsert;


import java.util.List;
import app.quiz.data.entity.QuestionEntity;

@Dao
public interface QuestionDao {

    /** 原位 upsert，避免 REPLACE 删后插入级联清理该题的进度与会话结果。 */
    @Upsert
    void insertAll(List<QuestionEntity> questions);

    /**
     * FTS5 全文检索。
     * 使用普通 FTS5 表并通过 rowid 关联 questions 表，触发器自动同步索引。
     * MATCH 表达式由 SearchTokenizer 统一生成并通过参数绑定传入。
     * 结果条数不设上限，由调用方按相关性重排。
     */
    @RawQuery
    List<QuestionEntity> searchByFts(RoomRawQuery query);

    @Query("SELECT * FROM questions WHERE bank_id = :bankId ORDER BY rowid")
    List<QuestionEntity> getByBankId(String bankId);

    /**
     * 只取 ID 列，避免加载整行。
     * 用于合并导入去重与权重抽样；ORDER BY rowid 保证返回稳定的导入顺序。
     */
    @Query("SELECT id FROM questions WHERE bank_id = :bankId ORDER BY rowid")
    List<String> getIdsByBankId(String bankId);

    /**
     * 取题目稳定 ID 与内容指纹，用于合并导入时按内容判重（而非按 ID）。
     * 同一内容在库中已存在则跳过，保证重复导入幂等。
     */
    @Query("SELECT id, content_hash AS contentHash FROM questions WHERE bank_id = :bankId")
    List<ContentHashRow> getContentHashRows(String bankId);

    @Query("SELECT * FROM questions ORDER BY rowid")
    List<QuestionEntity> getAll();

    @Query("SELECT * FROM questions WHERE bank_id = :bankId AND id IN (:ids)")
    List<QuestionEntity> getByIdsInBank(String bankId, List<String> ids);

    /** 仅供全库搜索使用；相同内容 ID 可能对应多个题库中的多行。 */
    @Query("SELECT * FROM questions WHERE id IN (:ids)")
    List<QuestionEntity> getByIdsAcrossBanks(List<String> ids);

    /** 按题目 ID 前缀检索（输入已限定为十六进制字符，使用 GLOB 保留索引前缀匹配）。 */
    @Query("SELECT * FROM questions WHERE id GLOB :pattern ORDER BY rowid")
    List<QuestionEntity> searchByIdPrefix(String pattern);

    @Query("SELECT * FROM questions WHERE bank_id = :bankId AND id GLOB :pattern ORDER BY rowid")
    List<QuestionEntity> searchByIdPrefixInBank(String bankId, String pattern);

    @Query("DELETE FROM questions WHERE bank_id = :bankId")
    void deleteByBankId(String bankId);

    /** 图片落盘后回填路径（先提交数据库、再写文件，避免文件系统回滚不一致）。 */
    @Query("UPDATE questions SET image_path = :path WHERE bank_id = :bankId AND id = :id")
    void updateImagePath(String bankId, String id, String path);

    /** 合并导入后校正题库计数 */
    @Query("SELECT COUNT(*) FROM questions WHERE bank_id = :bankId")
    int countByBankId(String bankId);

    @Query("DELETE FROM questions")
    void deleteAll();

    @Query("SELECT COUNT(*) FROM questions")
    int countAll();

    // ===== 章节（首页分组） =====

    /** 按章节分组计数：空章节归一为空串，顺序按题目首次出现位置。 */
    @Query("SELECT COALESCE(TRIM(chapter), '') AS chapter, COUNT(*) AS questionCount " +
            "FROM questions WHERE bank_id = :bankId " +
            "GROUP BY COALESCE(TRIM(chapter), '') ORDER BY MIN(rowid)")
    List<ChapterCountRow> getChapterCounts(String bankId);

    @Query("SELECT id FROM questions WHERE bank_id = :bankId " +
            "AND (chapter IS NULL OR TRIM(chapter) = '') ORDER BY rowid")
    List<String> getIdsByBankIdInDefaultChapter(String bankId);

    @Query("SELECT id FROM questions WHERE bank_id = :bankId AND TRIM(chapter) = :chapter ORDER BY rowid")
    List<String> getIdsByBankIdInChapter(String bankId, String chapter);

    /** 一次取出题目 ID 与章节，用于计算各章节的顺序练习完成度。 */
    @Query("SELECT id, chapter FROM questions WHERE bank_id = :bankId")
    List<QuestionChapterRow> getQuestionChapters(String bankId);

    /** 一次取出题目 ID / 分类 / 章节，用于用户画像分组（不加载题干与选项 JSON）。 */
    @Query("SELECT id, category, chapter FROM questions WHERE bank_id = :bankId ORDER BY rowid")
    List<QuestionGroupRow> getQuestionGroupRows(String bankId);

    /** 章节分组查询投影。 */
    class ChapterCountRow {
        public String chapter;
        public int questionCount;
    }

    /** 题目 ID 与章节投影。 */
    class QuestionChapterRow {
        public String id;
        public String chapter;
    }

    /** 题目分组投影。 */
    class QuestionGroupRow {
        public String id;
        public String category;
        public String chapter;
    }

    /** 题目稳定 ID 与内容指纹投影。 */
    class ContentHashRow {
        public String id;
        public String contentHash;
    }
}
