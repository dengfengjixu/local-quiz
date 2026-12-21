package app.quiz.kpsrs.core.fsrs

/** 卡片学习状态，取值与 py-fsrs 的 State 枚举保持一致。 */
object CardState {
    const val LEARNING = 1
    const val REVIEW = 2
    const val RELEARNING = 3
}

/**
 * 一张卡片的 FSRS 记忆状态（不可变，所有更新返回新实例）。
 *
 * @param state 学习状态，见 [CardState]
 * @param step 学习 / 重学步数；[CardState.REVIEW] 状态为 null
 * @param stability 稳定性 S，单位天；未学习过为 null
 * @param difficulty 难度 D，范围 [1, 10]；未学习过为 null
 * @param dueAt 下次到期时间（epoch 毫秒）
 * @param lastReviewAt 上次复习时间（epoch 毫秒），未学习过为 null
 * @param cardId 数据库卡片 ID，仅用于调度排序，不参与算法计算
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
