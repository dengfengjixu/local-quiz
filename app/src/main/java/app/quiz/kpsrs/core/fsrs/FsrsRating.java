package app.quiz.kpsrs.core.fsrs;

/** FSRS 四档评分，取值与 py-fsrs 的 Rating 枚举一致（1=AGAIN…4=EASY）。 */
public final class FsrsRating {
    public static final int AGAIN = 1;
    public static final int HARD = 2;
    public static final int GOOD = 3;
    public static final int EASY = 4;

    private FsrsRating() {
    }

    /** 评分是否在合法区间 [1, 4]。 */
    public static boolean isValid(int rating) {
        return rating >= AGAIN && rating <= EASY;
    }
}
