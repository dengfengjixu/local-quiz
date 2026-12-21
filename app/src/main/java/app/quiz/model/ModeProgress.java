package app.quiz.model;

/** 模式进度模型（done/total/percent）。 */
public class ModeProgress {
    public int done;
    public int total;
    public double percent;

    public static ModeProgress empty() {
        return new ModeProgress();
    }
}
