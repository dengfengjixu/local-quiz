package app.quiz.data.profile;

import app.quiz.data.util.ChapterName;

/**
 * 题目分组口径：用户画像里「一类题」的边界。
 *
 * 语义簇优先（clusterId >= 0），未聚类时回退分类，再回退章节，
 * 三者皆空的题目归入「未分组」。组键只在内存中聚合，不落库。
 */
public final class QuestionGrouping {

    public static final String UNGROUPED = "未分组";

    private static final String PREFIX_CLUSTER = "c:";
    private static final String PREFIX_CATEGORY = "k:";
    private static final String PREFIX_CHAPTER = "h:";

    private QuestionGrouping() {
    }

    /** 解析题目所属组键。 */
    public static String keyOf(int clusterId, String category, String chapter) {
        if (clusterId >= 0) {
            return PREFIX_CLUSTER + clusterId;
        }
        String categoryName = category == null ? "" : category.trim();
        if (!categoryName.isEmpty()) {
            return PREFIX_CATEGORY + categoryName;
        }
        String chapterName = ChapterName.normalize(chapter);
        if (!chapterName.isEmpty()) {
            return PREFIX_CHAPTER + chapterName;
        }
        return PREFIX_CATEGORY + UNGROUPED;
    }
}
