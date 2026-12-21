package app.quiz.model;

import java.util.Collections;
import java.util.List;

/**
 * 一轮练习的题目序列（类型化 DTO），由 QuizRepository 的 start*Quiz 方法返回。
 */
public final class QuestionSequence {

    /** 错题本为空 */
    public static final String REASON_WRONG_NONE = "wrong_none";
    /** 当前章节没有错题 */
    public static final String REASON_WRONG_CHAPTER_NONE = "wrong_chapter_none";
    /** 错题记录与题目数据不一致 */
    public static final String REASON_WRONG_DATA_ERROR = "wrong_data_error";

    /** 按作答顺序排列的题目 ID；空列表表示无可练习题目 */
    public final List<String> questionIds;
    /** 空列表时的原因码，正常序列为空串 */
    public final String reasonCode;
    /**
     * 本轮起始位置（0 基）：顺序练习会跳到第一道未作答的题目，
     * 题号与进度仍按完整题目序列展示。
     */
    public final int startIndex;
    /** 顺序练习范围内题目已全部作答完（应转为权重优先）。 */
    public final boolean allSequentialDone;

    private QuestionSequence(List<String> questionIds, String reasonCode, int startIndex,
            boolean allSequentialDone) {
        this.questionIds = questionIds == null ? Collections.emptyList() : questionIds;
        this.reasonCode = reasonCode == null ? "" : reasonCode;
        this.startIndex = Math.max(0, startIndex);
        this.allSequentialDone = allSequentialDone;
    }

    public static QuestionSequence of(List<String> questionIds) {
        return new QuestionSequence(questionIds, "", 0, false);
    }

    public static QuestionSequence of(List<String> questionIds, int startIndex) {
        return new QuestionSequence(questionIds, "", startIndex, false);
    }

    /** 顺序练习已全部作答完：题目序列仍返回，但调用方应转为权重优先。 */
    public static QuestionSequence sequentialDone(List<String> questionIds) {
        return new QuestionSequence(questionIds, "", 0, true);
    }

    public static QuestionSequence empty(String reasonCode) {
        return new QuestionSequence(Collections.emptyList(), reasonCode, 0, false);
    }

    public boolean isEmpty() {
        return questionIds.isEmpty();
    }
}
