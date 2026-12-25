package app.quiz.kpsrs.core.fsrs;

/**
 * 一张卡片的 FSRS 记忆状态（不可变，更新返回新实例）。
 * state 见 {@link CardState}；stability 单位天，未学习为 null；difficulty 范围 [1, 10]；
 * step 在 {@link CardState#REVIEW} 为 null；dueAt/lastReviewAt 为 epoch 毫秒；
 * cardId 仅用于调度排序，不参与算法计算。
 */
public final class FsrsCard {
    private final int state;
    private final Integer step;
    private final Double stability;
    private final Double difficulty;
    private final long dueAt;
    private final Long lastReviewAt;
    private final long cardId;

    public FsrsCard(int state, Integer step, Double stability, Double difficulty,
            long dueAt, Long lastReviewAt, long cardId) {
        this.state = state;
        this.step = step;
        this.stability = stability;
        this.difficulty = difficulty;
        this.dueAt = dueAt;
        this.lastReviewAt = lastReviewAt;
        this.cardId = cardId;
    }

    /** 仅指定到期时间的新卡，其余取学习态默认值。 */
    public FsrsCard(long dueAt) {
        this(CardState.LEARNING, 0, null, null, dueAt, null, 0L);
    }

    public int getState() {
        return state;
    }

    public Integer getStep() {
        return step;
    }

    public Double getStability() {
        return stability;
    }

    public Double getDifficulty() {
        return difficulty;
    }

    public long getDueAt() {
        return dueAt;
    }

    public Long getLastReviewAt() {
        return lastReviewAt;
    }

    public long getCardId() {
        return cardId;
    }
}
