package app.quiz.kpsrs.core.fsrs

import kotlin.math.min
import kotlin.math.pow

/**
 * FSRS-6 调度器（纯 Kotlin，无 Android Framework 依赖，可在 JVM 单测直接运行）。
 *
 * 公式与默认参数移植自 py-fsrs 6.3.4 scheduler.py：
 * - 遗忘曲线：R(t, S) = (1 + FACTOR * t / S) ^ DECAY，DECAY = -w20，FACTOR = 0.9^(1/DECAY) - 1
 * - 初始稳定性：S0 = w[rating-1]
 * - 初始难度：D0 = w4 - e^(w5 * (rating - 1)) + 1，钳制到 [1, 10]
 * - 下次间隔：I = round(S / FACTOR * (desiredRetention^(1/DECAY) - 1))，钳制到 [1, maximumIntervalDays]
 *
 * 与 py-fsrs 的差异：本项目关闭 fuzzing（随机区间扰动），保证调度结果可解释、可复现、可测试。
 * 学习步与重学步默认 1 分钟 / 10 分钟，与 py-fsrs 默认值一致。
 *
 * @param parameters 21 个 FSRS-6 参数，默认 [FsrsParameters.DEFAULT]
 * @param desiredRetention 目标留存率，默认 0.9
 * @param learningStepsMs 学习步间隔（毫秒）
 * @param relearningStepsMs 重学步间隔（毫秒）
 * @param maximumIntervalDays 最大间隔天数
 */
class FsrsScheduler @JvmOverloads constructor(
    parameters: DoubleArray = FsrsParameters.DEFAULT,
    val desiredRetention: Double = 0.9,
    private val learningStepsMs: LongArray = DEFAULT_LEARNING_STEPS_MS,
    private val relearningStepsMs: LongArray = DEFAULT_RELEARNING_STEPS_MS,
    val maximumIntervalDays: Int = 36500,
) {

    init {
        require(parameters.size == FsrsParameters.PARAMETER_COUNT) {
            "FSRS 参数数量必须为 ${FsrsParameters.PARAMETER_COUNT}，当前 ${parameters.size}"
        }
        require(parameters[20] > 0.0) { "w20 必须为正数以保证遗忘曲线单调衰减" }
        require(desiredRetention > 0.0 && desiredRetention < 1.0) {
            "目标留存率必须在 (0, 1) 区间"
        }
    }

    private val parameters: DoubleArray = parameters.copyOf()
    private val decay: Double = -this.parameters[20]
    private val factor: Double = 0.9.pow(1.0 / decay) - 1.0

    /**
     * 计算卡片在当前时刻的可提取性 R。
     *
     * @return [0, 1]；新卡（无复习记录）返回 0
     */
    fun retrievability(card: FsrsCard, nowMillis: Long): Double {
        val stability = card.stability ?: return 0.0
        val lastReview = card.lastReviewAt ?: return 0.0
        val elapsedDays = maxOf(0, elapsedDays(lastReview, nowMillis))
        return (1.0 + factor * elapsedDays / stability).pow(decay)
    }

    /**
     * 使用连续天数计算可提取性，供权重排序与 AI 特征使用。
     * 与 [retrievability] 的区别仅在于不把时间截断为整天，避免同一天内权重完全相同、
     * 跨天时又发生跳变；FSRS 状态推进仍使用整天口径保持与 py-fsrs 一致。
     */
    fun retrievabilityContinuous(card: FsrsCard, nowMillis: Long): Double {
        val stability = card.stability ?: return 0.0
        val lastReview = card.lastReviewAt ?: return 0.0
        val elapsedDays = maxOf(0.0, (nowMillis - lastReview).toDouble() / FsrsParameters.DAY_MS)
        return (1.0 + factor * elapsedDays / stability).pow(decay)
    }

    /**
     * 按评分推进卡片状态。
     *
     * @param card 复习前状态
     * @param rating 评分，取值 [FsrsRating.AGAIN]..[FsrsRating.EASY]
     * @param nowMillis 本次复习时间（epoch 毫秒）
     * @return 更新后的卡片；不可变对象，原对象不变
     * @throws IllegalArgumentException 评分非法
     */
    fun review(card: FsrsCard, rating: Int, nowMillis: Long): FsrsCard {
        require(FsrsRating.isValid(rating)) { "非法评分: $rating" }

        var state = card.state
        var step = card.step
        var stability = card.stability
        var difficulty = card.difficulty
        val elapsed = card.lastReviewAt?.let { elapsedDays(it, nowMillis) }

        val interval: Long
        when (state) {
            CardState.LEARNING -> {
                if (stability == null || difficulty == null) {
                    stability = initialStability(rating)
                    difficulty = initialDifficulty(rating)
                } else if (elapsed != null && elapsed < 1) {
                    stability = shortTermStability(stability, rating)
                    difficulty = nextDifficulty(difficulty, rating)
                } else {
                    stability = nextStability(
                        difficulty, stability, retrievability(card, nowMillis), rating,
                    )
                    difficulty = nextDifficulty(difficulty, rating)
                }
                interval = nextLearningInterval(
                    learningStepsMs, step, rating, stability, CardState.LEARNING,
                ) { newState, newStep ->
                    state = newState
                    step = newStep
                }
            }

            CardState.REVIEW -> {
                val s = stability ?: error("Review 状态缺少 stability")
                val d = difficulty ?: error("Review 状态缺少 difficulty")
                stability = if (elapsed != null && elapsed < 1) {
                    shortTermStability(s, rating)
                } else {
                    nextStability(d, s, retrievability(card, nowMillis), rating)
                }
                difficulty = nextDifficulty(d, rating)
                if (rating == FsrsRating.AGAIN) {
                    if (relearningStepsMs.isEmpty()) {
                        interval = daysInterval(stability!!)
                    } else {
                        state = CardState.RELEARNING
                        step = 0
                        interval = relearningStepsMs[0]
                    }
                } else {
                    interval = daysInterval(stability!!)
                }
            }

            CardState.RELEARNING -> {
                val s = stability ?: error("Relearning 状态缺少 stability")
                val d = difficulty ?: error("Relearning 状态缺少 difficulty")
                stability = if (elapsed != null && elapsed < 1) {
                    shortTermStability(s, rating)
                } else {
                    nextStability(d, s, retrievability(card, nowMillis), rating)
                }
                difficulty = nextDifficulty(d, rating)
                interval = nextLearningInterval(
                    relearningStepsMs, step, rating, stability, CardState.RELEARNING,
                ) { newState, newStep ->
                    state = newState
                    step = newStep
                }
            }

            else -> error("未知卡片状态: $state")
        }

        return FsrsCard(
            state = state,
            step = step,
            stability = stability,
            difficulty = difficulty,
            dueAt = nowMillis + interval,
            lastReviewAt = nowMillis,
            cardId = card.cardId,
        )
    }

    /**
     * 学习 / 重学状态下的下一步间隔。
     * 与 py-fsrs 一致：步数越界且非 Again 时直接进入 Review。
     */
    private inline fun nextLearningInterval(
        steps: LongArray,
        step: Int?,
        rating: Int,
        stability: Double,
        learningState: Int,
        applyState: (Int, Int?) -> Unit,
    ): Long {
        val index = step ?: 0
        if (steps.isEmpty() || (index >= steps.size && rating != FsrsRating.AGAIN)) {
            applyState(CardState.REVIEW, null)
            return daysInterval(stability)
        }
        return when (rating) {
            FsrsRating.AGAIN -> {
                applyState(learningState, 0)
                steps[0]
            }

            FsrsRating.HARD -> when {
                index == 0 && steps.size == 1 -> (steps[0] * 1.5).toLong()
                index == 0 && steps.size >= 2 -> (steps[0] + steps[1]) / 2
                else -> steps[min(index, steps.lastIndex)]
            }

            FsrsRating.GOOD -> {
                if (index + 1 == steps.size) {
                    applyState(CardState.REVIEW, null)
                    daysInterval(stability)
                } else {
                    val next = index + 1
                    applyState(learningState, next)
                    steps[next]
                }
            }

            else -> {
                applyState(CardState.REVIEW, null)
                daysInterval(stability)
            }
        }
    }

    /** 初始稳定性 S0 = w[rating-1]，下限 [FsrsParameters.STABILITY_MIN]。 */
    private fun initialStability(rating: Int): Double =
        parameters[rating - 1].coerceAtLeast(FsrsParameters.STABILITY_MIN)

    /** 初始难度 D0 = w4 - e^(w5 * (rating - 1)) + 1。 */
    private fun initialDifficulty(rating: Int, clamp: Boolean = true): Double {
        val value = parameters[4] - Math.exp(parameters[5] * (rating - 1)) + 1.0
        return if (clamp) clampDifficulty(value) else value
    }

    /** 短期稳定性（同日多次复习）：S' = S * e^(w17 * (rating - 3 + w18)) * S^(-w19)。 */
    private fun shortTermStability(stability: Double, rating: Int): Double {
        var increase = Math.exp(parameters[17] * (rating - 3 + parameters[18])) *
            stability.pow(-parameters[19])
        if (rating != FsrsRating.AGAIN) {
            increase = increase.coerceAtLeast(1.0)
        }
        return (stability * increase).coerceAtLeast(FsrsParameters.STABILITY_MIN)
    }

    /** 难度更新：线性阻尼 + 向 Easy 初始难度均值回归。 */
    private fun nextDifficulty(difficulty: Double, rating: Int): Double {
        val delta = -(parameters[6] * (rating - 3))
        val damped = difficulty + (10.0 - difficulty) * delta / 9.0
        val meanReversion = parameters[7] * initialDifficulty(FsrsRating.EASY, clamp = false) +
            (1.0 - parameters[7]) * damped
        return clampDifficulty(meanReversion)
    }

    /** 合并遗忘 / 回忆两种稳定性更新。 */
    private fun nextStability(
        difficulty: Double,
        stability: Double,
        retrievability: Double,
        rating: Int,
    ): Double {
        val next = if (rating == FsrsRating.AGAIN) {
            nextForgetStability(difficulty, stability, retrievability)
        } else {
            nextRecallStability(difficulty, stability, retrievability, rating)
        }
        return next.coerceAtLeast(FsrsParameters.STABILITY_MIN)
    }

    /** 遗忘后稳定性：min(长期公式, 短期回退)。 */
    private fun nextForgetStability(
        difficulty: Double,
        stability: Double,
        retrievability: Double,
    ): Double {
        val longTerm = parameters[11] *
            difficulty.pow(-parameters[12]) *
            ((stability + 1.0).pow(parameters[13]) - 1.0) *
            Math.exp((1.0 - retrievability) * parameters[14])
        val shortTerm = stability / Math.exp(parameters[17] * parameters[18])
        return min(longTerm, shortTerm)
    }

    /** 成功回忆的稳定性增长。 */
    private fun nextRecallStability(
        difficulty: Double,
        stability: Double,
        retrievability: Double,
        rating: Int,
    ): Double {
        val hardPenalty = if (rating == FsrsRating.HARD) parameters[15] else 1.0
        val easyBonus = if (rating == FsrsRating.EASY) parameters[16] else 1.0
        return stability * (
            1.0 +
                Math.exp(parameters[8]) *
                (11.0 - difficulty) *
                stability.pow(-parameters[9]) *
                (Math.exp((1.0 - retrievability) * parameters[10]) - 1.0) *
                hardPenalty * easyBonus
            )
    }

    /** 由稳定性推算整数天间隔，与 py-fsrs 的 round（银行家舍入）保持一致。 */
    private fun nextIntervalDays(stability: Double): Int {
        val raw = stability / factor * (desiredRetention.pow(1.0 / decay) - 1.0)
        var days = Math.rint(raw).toInt()
        if (days < 1) days = 1
        if (days > maximumIntervalDays) days = maximumIntervalDays
        return days
    }

    private fun daysInterval(stability: Double): Long =
        nextIntervalDays(stability).toLong() * FsrsParameters.DAY_MS

    private fun clampDifficulty(value: Double): Double =
        value.coerceIn(FsrsParameters.MIN_DIFFICULTY, FsrsParameters.MAX_DIFFICULTY)

    /** 与 Python timedelta.days 一致的整日差（向下取整）。 */
    private fun elapsedDays(lastReviewAt: Long, nowMillis: Long): Int =
        Math.floorDiv(nowMillis - lastReviewAt, FsrsParameters.DAY_MS).toInt()

    companion object {
        /** py-fsrs 默认学习步：1 分钟、10 分钟。 */
        @JvmField
        val DEFAULT_LEARNING_STEPS_MS = longArrayOf(60_000L, 600_000L)

        /** py-fsrs 默认重学步：10 分钟。 */
        @JvmField
        val DEFAULT_RELEARNING_STEPS_MS = longArrayOf(600_000L)
    }
}
