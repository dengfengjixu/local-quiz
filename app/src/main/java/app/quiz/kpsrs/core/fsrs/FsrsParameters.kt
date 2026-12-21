package app.quiz.kpsrs.core.fsrs

/**
 * FSRS-6 默认参数与常量，数值来自 py-fsrs 6.3.4（scheduler.py）。
 */
object FsrsParameters {

    /** 21 个模型参数（FSRS-6 默认值）。 */
    @JvmField
    val DEFAULT: DoubleArray = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194,
        0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629,
        1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    )

    const val PARAMETER_COUNT = 21

    /** 稳定性下限（天）。 */
    const val STABILITY_MIN = 0.001

    const val MIN_DIFFICULTY = 1.0
    const val MAX_DIFFICULTY = 10.0

    const val DAY_MS = 86_400_000L
}
