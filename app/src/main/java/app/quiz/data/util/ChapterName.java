package app.quiz.data.util;

/**
 * 章节名归一化。
 * 题库未提供 chapter（null / 空白）时统一归入默认章节（空串）。
 */
public final class ChapterName {

    private ChapterName() {
    }

    public static String normalize(String chapter) {
        return chapter == null ? "" : chapter.trim();
    }
}
