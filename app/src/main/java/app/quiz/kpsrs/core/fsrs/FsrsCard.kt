package app.quiz.kpsrs.core.fsrs

/** 卡片学习状态，取值与 py-fsrs 的 State 枚举保持一致。 */
object CardState {
    const val LEARNING = 1
    const val REVIEW = 2
    const val RELEARNING = 3
}

/**
 * 一张卡片的 FSRS 记忆状态（不可变，更新返回新实例）。
 * state 见 [CardState]；stability 单位天，未学习为 null；difficulty 范围 [1, 10]；
 * step 在 [CardState.REVIEW] 为 null；dueAt/lastReviewAt 为 epoch 毫秒；
 * cardId 仅用于调度排序，不参与算法计算。
 */
data class FsrsCard(
    val state: Int = CardState.LEARNING,
    val step: Int? = 0,
    val stability: Double? = null,
    val difficulty: Double? = null,
    val dueAt: Long,
    val lastReviewAt: Long? = null,
    val cardId: Long = 0,
)
