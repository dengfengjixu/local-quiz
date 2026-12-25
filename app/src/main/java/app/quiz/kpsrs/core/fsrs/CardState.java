package app.quiz.kpsrs.core.fsrs;

/** 卡片学习状态，取值与 py-fsrs 的 State 枚举保持一致。 */
public final class CardState {
    public static final int LEARNING = 1;
    public static final int REVIEW = 2;
    public static final int RELEARNING = 3;

    private CardState() {
    }
}
