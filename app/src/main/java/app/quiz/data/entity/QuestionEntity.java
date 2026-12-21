package app.quiz.data.entity;

import androidx.annotation.NonNull;
import androidx.room3.ColumnInfo;
import androidx.room3.Entity;
import androidx.room3.ForeignKey;
import androidx.room3.Ignore;
import androidx.room3.Index;

import app.quiz.data.util.SearchTokenizer;

/**
 * 题目实体（主表，对应 SQLite questions 表）
 * - id: 题目固定标识，固定 12 位，英文字母与数字混合（至少各 1 位）。来源 JSON 自带 id 时直接使用；缺省时回退为内容哈希。
 *   与内容解耦，改错别字不会改变 id，进度、试卷、错题本引用不会断链。
 * - content_hash: 归一化内容指纹（SHA-256(type + content + answer + options) 前 12 位 hex），
 *   仅用于导入去重与「题目是否已存在」判定，不参与任何外部引用。
 * - 主键: (bankId, id)；同一内容在不同题库中各有一行，但 content_hash 相同。
 * - 所属题库外键级联：删除题库时自动清理该题库全部题目。
 * - answer 字段：judge 类型存 "true"/"false"；multiple 类型存 "A,B"；single 类型存 "A" 或原文
 * - category: 分类，可空
 * - chapter: 章节，可空（与 category 独立；空值归入默认章节）
 * - image_path: 题干图片在应用内部存储的绝对路径；无图为 null（不参与内容哈希）
 * - explain: 解析/说明文本，可空（不参与内容哈希，避免同一道题因补充解析产生新 ID）
 */
@Entity(tableName = "questions", primaryKeys = { "bank_id", "id" },
        indices = { @Index(value = "id"),
                @Index(value = { "bank_id", "content_hash" }, unique = true) },
        foreignKeys = @ForeignKey(entity = BankEntity.class,
                parentColumns = "bank_id",
                childColumns = "bank_id",
                onDelete = ForeignKey.CASCADE))
public class QuestionEntity {
    @NonNull
    public String id = "";

    @NonNull
    @ColumnInfo(name = "bank_id")
    public String bankId = "";

    /** 内容指纹：仅用于导入幂等去重，不参与题目标识与外部引用。 */
    @NonNull
    @ColumnInfo(name = "content_hash", defaultValue = "''")
    public String contentHash = "";

    public String content;

    /** JSON 数组字符串，例如 `["选项A","选项B","选项C","选项D"]` */
    public String options;

    /** 不同题型存储格式见类注释 */
    public String answer;

    /** single | multiple | judge */
    public String type;

    public String category;

    /** 章节名，可空；首页按此分组，空值归入「默认章节」 */
    public String chapter;

    @ColumnInfo(name = "image_path")
    public String imagePath;

    /** 解析/说明文本，可空 */
    @ColumnInfo(name = "explain")
    public String explain;

    /** 由题干、选项和分类生成的 FTS5 索引文本，不参与题目 ID 哈希。 */
    @NonNull
    @ColumnInfo(name = "search_text", defaultValue = "''")
    public String searchText = "";

    public QuestionEntity() {
    }

    @Ignore
    public QuestionEntity(@NonNull String id, String bankId, String content, String options,
            String answer, String type, String category) {
        this(id, bankId, content, options, answer, type, category, null);
    }

    @Ignore
    public QuestionEntity(@NonNull String id, String bankId, String content, String options,
            String answer, String type, String category, String imagePath) {
        this.id = id;
        this.bankId = bankId;
        this.content = content;
        this.options = options;
        this.answer = answer;
        this.type = type;
        this.category = category;
        this.imagePath = imagePath;
        this.searchText = SearchTokenizer.toSearchText(content, options, category);
    }
}
