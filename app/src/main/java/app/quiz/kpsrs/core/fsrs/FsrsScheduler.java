package app.quiz.kpsrs.core.fsrs;

/**
 * FSRS-6 调度器（纯 Java，无 Android 依赖，可在 JVM 单测运行），
 * 公式与默认参数移植自 py-fsrs 6.3.4 scheduler.py：
 * R(t,S) = (1 + FACTOR * t / S) ^ DECAY，DECAY = -w20，FACTOR = 0.9^(1/DECAY) - 1；
 * 与 py-fsrs 的差异：关闭 fuzzing（随机区间扰动），保证调度结果可解释、可复现、可测试。
 * 学习步 / 重学步默认 1 分钟 / 10 分钟，与 py-fsrs 默认值一致。
 */
public final class FsrsScheduler {
    /** py-fsrs 默认学习步：1 分钟、10 分钟。 */
    public static final long[] DEFAULT_LEARNING_STEPS_MS = new long[] {60_000L, 600_000L};

    /** py-fsrs 默认重学步：10 分钟。 */
    public static final long[] DEFAULT_RELEARNING_STEPS_MS = new long[] {600_000L};

    private final double[] parameters;
    private final double decay;
    private final double factor;
    private final double desiredRetention;
    private final long[] learningStepsMs;
    private final long[] relearningStepsMs;
    private final int maximumIntervalDays;

    public FsrsScheduler() {
        this(FsrsParameters.DEFAULT);
    }

    public FsrsScheduler(double[] parameters) {
        this(parameters, 0.9);
    }

    public FsrsScheduler(double[] parameters, double desiredRetention) {
        this(parameters, desiredRetention, DEFAULT_LEARNING_STEPS_MS,
                DEFAULT_RELEARNING_STEPS_MS, 36500);
    }

    public FsrsScheduler(double[] parameters, double desiredRetention,
            long[] learningStepsMs, long[] relearningStepsMs, int maximumIntervalDays) {
        if (parameters.length != FsrsParameters.PARAMETER_COUNT) {
            throw new IllegalArgumentException("FSRS 参数数量必须为 "
                    + FsrsParameters.PARAMETER_COUNT + "，当前 " + parameters.length);
        }
        if (!(parameters[20] > 0.0)) {
            throw new IllegalArgumentException("w20 必须为正数以保证遗忘曲线单调衰减");
        }
        if (!(desiredRetention > 0.0 && desiredRetention < 1.0)) {
            throw new IllegalArgumentException("目标留存率必须在 (0, 1) 区间");
        }
        this.parameters = parameters.clone();
        this.decay = -this.parameters[20];
        this.factor = Math.pow(0.9, 1.0 / decay) - 1.0;
        this.desiredRetention = desiredRetention;
        this.learningStepsMs = learningStepsMs;
        this.relearningStepsMs = relearningStepsMs;
        this.maximumIntervalDays = maximumIntervalDays;
    }

    public double getDesiredRetention() {
        return desiredRetention;
    }

    public int getMaximumIntervalDays() {
        return maximumIntervalDays;
    }

    /** 计算当前可提取性 R，范围 [0, 1]；新卡（无复习记录）返回 0。 */
    public double retrievability(FsrsCard card, long nowMillis) {
        Double stability = card.getStability();
        Long lastReview = card.getLastReviewAt();
        if (stability == null || lastReview == null) {
            return 0.0;
        }
        int elapsedDays = Math.max(0, elapsedDays(lastReview, nowMillis));
        return Math.pow(1.0 + factor * elapsedDays / stability, decay);
    }

    /**
     * 用连续天数计算 R（不截断整天），供权重排序与 AI 特征使用，避免同日权重相同、跨天跳变；
     * FSRS 状态推进仍使用整天口径以与 py-fsrs 一致。
     */
    public double retrievabilityContinuous(FsrsCard card, long nowMillis) {
        Double stability = card.getStability();
        Long lastReview = card.getLastReviewAt();
        if (stability == null || lastReview == null) {
            return 0.0;
        }
        double elapsedDays = Math.max(0.0,
                (nowMillis - lastReview) / (double) FsrsParameters.DAY_MS);
        return Math.pow(1.0 + factor * elapsedDays / stability, decay);
    }

    /** 按评分推进卡片状态；返回新实例，评分非法抛 IllegalArgumentException。 */
    public FsrsCard review(FsrsCard card, int rating, long nowMillis) {
        if (!FsrsRating.isValid(rating)) {
            throw new IllegalArgumentException("非法评分: " + rating);
        }

        int state = card.getState();
        Integer step = card.getStep();
        Double stability = card.getStability();
        Double difficulty = card.getDifficulty();
        Integer elapsed = card.getLastReviewAt() != null
                ? elapsedDays(card.getLastReviewAt(), nowMillis) : null;

        final long interval;
        switch (state) {
            case CardState.LEARNING: {
                if (stability == null || difficulty == null) {
                    stability = initialStability(rating);
                    difficulty = initialDifficulty(rating);
                } else if (elapsed != null && elapsed < 1) {
                    stability = shortTermStability(stability, rating);
                    difficulty = nextDifficulty(difficulty, rating);
                } else {
                    stability = nextStability(
                            difficulty, stability, retrievability(card, nowMillis), rating);
                    difficulty = nextDifficulty(difficulty, rating);
                }
                StateUpdate update = new StateUpdate(state, step);
                interval = nextLearningInterval(
                        learningStepsMs, step, rating, stability, CardState.LEARNING, update);
                state = update.state;
                step = update.step;
                break;
            }

            case CardState.REVIEW: {
                if (stability == null) {
                    throw new IllegalStateException("Review 状态缺少 stability");
                }
                if (difficulty == null) {
                    throw new IllegalStateException("Review 状态缺少 difficulty");
                }
                double s = stability;
                double d = difficulty;
                stability = (elapsed != null && elapsed < 1)
                        ? shortTermStability(s, rating)
                        : nextStability(d, s, retrievability(card, nowMillis), rating);
                difficulty = nextDifficulty(d, rating);
                if (rating == FsrsRating.AGAIN) {
                    if (relearningStepsMs.length == 0) {
                        interval = daysInterval(stability);
                    } else {
                        state = CardState.RELEARNING;
                        step = 0;
                        interval = relearningStepsMs[0];
                    }
                } else {
                    interval = daysInterval(stability);
                }
                break;
            }

            case CardState.RELEARNING: {
                if (stability == null) {
                    throw new IllegalStateException("Relearning 状态缺少 stability");
                }
                if (difficulty == null) {
                    throw new IllegalStateException("Relearning 状态缺少 difficulty");
                }
                double s = stability;
                double d = difficulty;
                stability = (elapsed != null && elapsed < 1)
                        ? shortTermStability(s, rating)
                        : nextStability(d, s, retrievability(card, nowMillis), rating);
                difficulty = nextDifficulty(d, rating);
                StateUpdate update = new StateUpdate(state, step);
                interval = nextLearningInterval(
                        relearningStepsMs, step, rating, stability, CardState.RELEARNING, update);
                state = update.state;
                step = update.step;
                break;
            }

            default:
                throw new IllegalStateException("未知卡片状态: " + state);
        }

        return new FsrsCard(
                state,
                step,
                stability,
                difficulty,
                nowMillis + interval,
                nowMillis,
                card.getCardId());
    }

    /** 学习/重学推进过程中对 state/step 的回写载体（等价 Kotlin 闭包对局部变量的修改）。 */
    private static final class StateUpdate {
        int state;
        Integer step;

        StateUpdate(int state, Integer step) {
            this.state = state;
            this.step = step;
        }
    }

    /** 学习/重学下一步间隔；与 py-fsrs 一致：步数越界且非 Again 时进入 Review。 */
    private long nextLearningInterval(
            long[] steps,
            Integer step,
            int rating,
            double stability,
            int learningState,
            StateUpdate applyState) {
        int index = step != null ? step : 0;
        if (steps.length == 0 || (index >= steps.length && rating != FsrsRating.AGAIN)) {
            applyState.state = CardState.REVIEW;
            applyState.step = null;
            return daysInterval(stability);
        }
        switch (rating) {
            case FsrsRating.AGAIN:
                applyState.state = learningState;
                applyState.step = 0;
                return steps[0];

            case FsrsRating.HARD:
                if (index == 0 && steps.length == 1) {
                    return (long) (steps[0] * 1.5);
                }
                if (index == 0 && steps.length >= 2) {
                    return (steps[0] + steps[1]) / 2;
                }
                return steps[Math.min(index, steps.length - 1)];

            case FsrsRating.GOOD: {
                if (index + 1 == steps.length) {
                    applyState.state = CardState.REVIEW;
                    applyState.step = null;
                    return daysInterval(stability);
                }
                int next = index + 1;
                applyState.state = learningState;
                applyState.step = next;
                return steps[next];
            }

            default:
                applyState.state = CardState.REVIEW;
                applyState.step = null;
                return daysInterval(stability);
        }
    }

    /** 初始稳定性 S0 = w[rating-1]，下限 {@link FsrsParameters#STABILITY_MIN}。 */
    private double initialStability(int rating) {
        return Math.max(parameters[rating - 1], FsrsParameters.STABILITY_MIN);
    }

    /** 初始难度 D0 = w4 - e^(w5 * (rating - 1)) + 1。 */
    private double initialDifficulty(int rating) {
        return initialDifficulty(rating, true);
    }

    private double initialDifficulty(int rating, boolean clamp) {
        double value = parameters[4] - Math.exp(parameters[5] * (rating - 1)) + 1.0;
        return clamp ? clampDifficulty(value) : value;
    }

    /** 短期稳定性（同日多次复习）：S' = S * e^(w17 * (rating - 3 + w18)) * S^(-w19)。 */
    private double shortTermStability(double stability, int rating) {
        double increase = Math.exp(parameters[17] * (rating - 3 + parameters[18]))
                * Math.pow(stability, -parameters[19]);
        if (rating != FsrsRating.AGAIN) {
            increase = Math.max(increase, 1.0);
        }
        return Math.max(stability * increase, FsrsParameters.STABILITY_MIN);
    }

    /** 难度更新：线性阻尼 + 向 Easy 初始难度均值回归。 */
    private double nextDifficulty(double difficulty, int rating) {
        double delta = -(parameters[6] * (rating - 3));
        double damped = difficulty + (10.0 - difficulty) * delta / 9.0;
        double meanReversion = parameters[7] * initialDifficulty(FsrsRating.EASY, false)
                + (1.0 - parameters[7]) * damped;
        return clampDifficulty(meanReversion);
    }

    private double nextStability(
            double difficulty,
            double stability,
            double retrievability,
            int rating) {
        double next = rating == FsrsRating.AGAIN
                ? nextForgetStability(difficulty, stability, retrievability)
                : nextRecallStability(difficulty, stability, retrievability, rating);
        return Math.max(next, FsrsParameters.STABILITY_MIN);
    }

    /** 遗忘后稳定性：min(长期公式, 短期回退)。 */
    private double nextForgetStability(
            double difficulty,
            double stability,
            double retrievability) {
        double longTerm = parameters[11]
                * Math.pow(difficulty, -parameters[12])
                * (Math.pow(stability + 1.0, parameters[13]) - 1.0)
                * Math.exp((1.0 - retrievability) * parameters[14]);
        double shortTerm = stability / Math.exp(parameters[17] * parameters[18]);
        return Math.min(longTerm, shortTerm);
    }

    /** 成功回忆的稳定性增长。 */
    private double nextRecallStability(
            double difficulty,
            double stability,
            double retrievability,
            int rating) {
        double hardPenalty = rating == FsrsRating.HARD ? parameters[15] : 1.0;
        double easyBonus = rating == FsrsRating.EASY ? parameters[16] : 1.0;
        return stability * (
                1.0
                        + Math.exp(parameters[8])
                        * (11.0 - difficulty)
                        * Math.pow(stability, -parameters[9])
                        * (Math.exp((1.0 - retrievability) * parameters[10]) - 1.0)
                        * hardPenalty * easyBonus
        );
    }

    /** 由稳定性推算整数天间隔；用 rint 保持与 py-fsrs 的银行家舍入一致。 */
    private int nextIntervalDays(double stability) {
        double raw = stability / factor * (Math.pow(desiredRetention, 1.0 / decay) - 1.0);
        int days = (int) Math.rint(raw);
        if (days < 1) {
            days = 1;
        }
        if (days > maximumIntervalDays) {
            days = maximumIntervalDays;
        }
        return days;
    }

    private long daysInterval(double stability) {
        return (long) nextIntervalDays(stability) * FsrsParameters.DAY_MS;
    }

    private double clampDifficulty(double value) {
        return Math.min(FsrsParameters.MAX_DIFFICULTY,
                Math.max(FsrsParameters.MIN_DIFFICULTY, value));
    }

    /** 与 Python timedelta.days 一致的整日差（向下取整）。 */
    private int elapsedDays(long lastReviewAt, long nowMillis) {
        return (int) Math.floorDiv(nowMillis - lastReviewAt, FsrsParameters.DAY_MS);
    }
}
