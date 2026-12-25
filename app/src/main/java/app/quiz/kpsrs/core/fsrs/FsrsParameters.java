package app.quiz.kpsrs.core.fsrs;

/**
 * FSRS-6 默认参数与常量，数值来自 py-fsrs 6.3.4（scheduler.py）。
 */
public final class FsrsParameters {
    /** 21 个模型参数（FSRS-6 默认值）。 */
    public static final double[] DEFAULT = new double[] {
            0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194,
            0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629,
            1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    };

    public static final int PARAMETER_COUNT = 21;

    /** 稳定性下限（天）。 */
    public static final double STABILITY_MIN = 0.001;

    public static final double MIN_DIFFICULTY = 1.0;
    public static final double MAX_DIFFICULTY = 10.0;

    public static final long DAY_MS = 86_400_000L;

    private FsrsParameters() {
    }
}
