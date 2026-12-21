package app.quiz.model;

/** 首页章节卡片模型：chapter 为空串表示默认章节。 */
public class ChapterUi {
    public String chapter = "";
    public int questionCount;
    /** 该章节已在顺序练习中作答过的题目数（含从容量 / 备份恢复的进度）。 */
    public int sequentialDoneCount;
    /** 该章节是否已在顺序练习中全部答完（false=仍需顺序练习，true=之后走权重优先）。 */
    public boolean sequentialCompleted;
    /** 该章节错题本中的题目数（in_wrong_book = 1），为 0 时「错题练习」不可点。 */
    public int wrongCount;

    public String displayName(String defaultName) {
        return chapter == null || chapter.isEmpty() ? defaultName : chapter;
    }
}
