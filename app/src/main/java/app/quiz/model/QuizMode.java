package app.quiz.model;

/** 练习模式常量。 */
public final class QuizMode {

    public static final String SEQUENTIAL = "sequential";
    public static final String WEIGHTED = "weighted";
    public static final String WRONG = "wrong";

    private QuizMode() {
    }

    public static boolean isValid(String s) {
        return SEQUENTIAL.equals(s) || WEIGHTED.equals(s) || WRONG.equals(s);
    }
}
