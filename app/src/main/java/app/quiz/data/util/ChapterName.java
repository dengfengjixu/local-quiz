package app.quiz.data.util;

/** 章节名归一化；未提供（null/空白）时归入默认章节空串。 */
public final class ChapterName {
    private ChapterName() {
    }

    public static String normalize(String chapter) {
        return chapter == null ? "" : chapter.trim();
    }
}
