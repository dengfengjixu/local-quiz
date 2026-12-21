package app.quiz.model;

/**
 * 单次答题提交结果（类型化 DTO），由 QuizRepository.submitAnswer 返回。
 */
public final class SubmitResult {

    /** 是否答对 */
    public final boolean correct;
    /** 题库原始坐标系下的标准答案（single/multiple 为字母，judge 为 true/false） */
    public final String expected;
    /** single | multiple | judge */
    public final String questionType;
    /** 本题是否第一次被作答（用于"新完成一题"的提示语义） */
    public final boolean newDone;

    public SubmitResult(boolean correct, String expected, String questionType, boolean newDone) {
        this.correct = correct;
        this.expected = expected == null ? "" : expected;
        this.questionType = questionType == null ? "single" : questionType;
        this.newDone = newDone;
    }
}
