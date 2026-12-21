package app.quiz.data.ai;

/**
 * 端侧 AI 权重纯数学逻辑：与 Android / TFLite 解耦，可在 JVM 单测中直接验证。
 *
 * 模型输出 logit z，本地在线学习只校准两个参数：
 *   p = sigmoid(a * z + b)
 * 其中 a 控制模型置信度、b 修正个人整体答题倾向。
 */
public final class AiWeightMath {

    public static final double MIN_WEIGHT = 0.05;
    public static final double MAX_WEIGHT = 1.0;

    /** AI 权重在最终权重中的最大占比。 */
    public static final double MAX_AI_BLEND = 0.35;
    /** 从 0 线性增长到最大占比所需的样本数。 */
    public static final int BLEND_RAMP_SAMPLES = 30;

    /** 在线学习基础步长，随样本数增加逐步衰减。 */
    public static final double BASE_LEARNING_RATE = 0.015;
    public static final double L2_TO_ONE = 0.001;

    public static final double CAL_A_MIN = 0.5;
    public static final double CAL_A_MAX = 2.0;
    public static final double CAL_B_MIN = -2.0;
    public static final double CAL_B_MAX = 2.0;

    /** 个性化特征权重维度，与 WeightCalculator.aiFeatures 的 9 维特征一一对应。 */
    public static final int FEATURE_COUNT = 9;
    public static final double FEATURE_WEIGHT_MIN = -1.5;
    public static final double FEATURE_WEIGHT_MAX = 1.5;
    /** 一类题分组偏置（按分类 / 章节聚合），用于修正该组预测的系统性偏差。 */
    public static final double GROUP_BIAS_MIN = -1.5;
    public static final double GROUP_BIAS_MAX = 1.5;
    /** 特征权重与组偏置的 L2 收缩，避免小样本把个别特征放大。 */
    public static final double L2_PERSONAL = 0.01;

    private AiWeightMath() {
    }

    public static double sigmoid(double z) {
        if (!Double.isFinite(z))
            return 0.5;
        if (z >= 0) {
            double e = Math.exp(-Math.min(z, 60.0));
            return 1.0 / (1.0 + e);
        }
        double e = Math.exp(Math.max(z, -60.0));
        return e / (1.0 + e);
    }

    public static double clamp(double value, double min, double max) {
        if (!Double.isFinite(value))
            return min;
        return Math.min(max, Math.max(min, value));
    }

    /** 当前 AI 权重占比：冷启动为 0，样本达到 BLEND_RAMP_SAMPLES 后保持上限。 */
    public static double aiAlpha(int samples) {
        if (samples <= 0)
            return 0.0;
        return Math.min(MAX_AI_BLEND, MAX_AI_BLEND * samples / BLEND_RAMP_SAMPLES);
    }

    /**
     * 融合 FSRS 权重与 AI 权重。
     * AI 权重非法时直接返回 FSRS 权重；结果为连续值，仅钳制到 [0.05, 1.0]，不做小数位量化。
     */
    public static double blend(double fsrsWeight, double aiWeight, int samples) {
        double base = Double.isFinite(fsrsWeight)
                ? clamp(fsrsWeight, MIN_WEIGHT, MAX_WEIGHT)
                : MAX_WEIGHT;
        if (!Double.isFinite(aiWeight))
            return base;
        double ai = clamp(aiWeight, MIN_WEIGHT, MAX_WEIGHT);
        double alpha = aiAlpha(samples);
        double blended = (1.0 - alpha) * base + alpha * ai;
        return clamp(blended, MIN_WEIGHT, MAX_WEIGHT);
    }

    /**
     * 用一条真实答题结果更新校准参数（逻辑回归 SGD）。
     *
     * @return 新参数 {a, b}
     */
    public static double[] updateCalibration(double a, double b, double z,
            boolean correct, int samples) {
        double safeA = Double.isFinite(a) ? clamp(a, CAL_A_MIN, CAL_A_MAX) : 1.0;
        double safeB = Double.isFinite(b) ? clamp(b, CAL_B_MIN, CAL_B_MAX) : 0.0;
        double safeZ = Double.isFinite(z) ? clamp(z, -8.0, 8.0) : 0.0;
        if (!Double.isFinite(z))
            return new double[] { safeA, safeB };

        double p = sigmoid(safeA * safeZ + safeB);
        double error = p - (correct ? 1.0 : 0.0);
        double lr = BASE_LEARNING_RATE / (1.0 + Math.max(0, samples) / 200.0);

        double nextA = safeA - lr * (error * safeZ + L2_TO_ONE * (safeA - 1.0));
        double nextB = safeB - lr * error;
        return new double[] {
                clamp(nextA, CAL_A_MIN, CAL_A_MAX),
                clamp(nextB, CAL_B_MIN, CAL_B_MAX)
        };
    }

    /**
     * 个性化打分：模型 logit 经 a 缩放后，叠加个人偏置 b、组偏置与 9 维特征权重。
     *
     * <pre>score = a·z + b + g(group) + Σ w_i·x_i</pre>
     *
     * 特征权重与组偏置初始为 0，此时与原实现（a·z + b）完全等价。
     */
    public static double score(double a, double b, double groupBias, double[] featureWeights,
            float[] features, double logit) {
        double safeA = Double.isFinite(a) ? clamp(a, CAL_A_MIN, CAL_A_MAX) : 1.0;
        double safeB = Double.isFinite(b) ? clamp(b, CAL_B_MIN, CAL_B_MAX) : 0.0;
        double safeG = Double.isFinite(groupBias) ? clamp(groupBias, GROUP_BIAS_MIN, GROUP_BIAS_MAX) : 0.0;
        double z = Double.isFinite(logit) ? clamp(logit, -8.0, 8.0) : 0.0;
        double total = safeA * z + safeB + safeG;
        if (features != null && featureWeights != null) {
            int count = Math.min(features.length, featureWeights.length);
            for (int i = 0; i < count; i++) {
                float x = Float.isFinite(features[i]) ? features[i] : 0f;
                double w = Double.isFinite(featureWeights[i])
                        ? clamp(featureWeights[i], FEATURE_WEIGHT_MIN, FEATURE_WEIGHT_MAX) : 0.0;
                total += w * x;
            }
        }
        return clamp(total, -12.0, 12.0);
    }

    /** 更新后的个性化校准参数快照。 */
    public static final class Calibration {
        public final double a;
        public final double b;
        public final double groupBias;
        public final double[] featureWeights;

        Calibration(double a, double b, double groupBias, double[] featureWeights) {
            this.a = a;
            this.b = b;
            this.groupBias = groupBias;
            this.featureWeights = featureWeights;
        }
    }

    /**
     * 用一条真实答题结果更新个性化参数（逻辑回归 SGD）。
     *
     * 同时更新 a / b / 组偏置与 9 维特征权重；权重带 L2 收缩，
     * 小样本阶段不会大幅偏移，样本越多步长越小。
     */
    public static Calibration updatePersonalization(double a, double b, double groupBias,
            double[] featureWeights, double logit, float[] features, boolean correct,
            int samples) {
        double safeA = Double.isFinite(a) ? clamp(a, CAL_A_MIN, CAL_A_MAX) : 1.0;
        double safeB = Double.isFinite(b) ? clamp(b, CAL_B_MIN, CAL_B_MAX) : 0.0;
        double safeG = Double.isFinite(groupBias)
                ? clamp(groupBias, GROUP_BIAS_MIN, GROUP_BIAS_MAX) : 0.0;
        double safeZ = Double.isFinite(logit) ? clamp(logit, -8.0, 8.0) : 0.0;
        double[] weights = new double[FEATURE_COUNT];
        for (int i = 0; i < FEATURE_COUNT; i++) {
            double value = featureWeights != null && i < featureWeights.length
                    ? featureWeights[i] : 0.0;
            weights[i] = Double.isFinite(value)
                    ? clamp(value, FEATURE_WEIGHT_MIN, FEATURE_WEIGHT_MAX) : 0.0;
        }

        double p = sigmoid(score(safeA, safeB, safeG, weights, features, safeZ));
        double error = p - (correct ? 1.0 : 0.0);
        double lr = BASE_LEARNING_RATE / (1.0 + Math.max(0, samples) / 200.0);

        double nextA = clamp(safeA - lr * (error * safeZ + L2_TO_ONE * (safeA - 1.0)),
                CAL_A_MIN, CAL_A_MAX);
        double nextB = clamp(safeB - lr * error, CAL_B_MIN, CAL_B_MAX);
        double nextG = clamp(safeG - lr * error, GROUP_BIAS_MIN, GROUP_BIAS_MAX);
        for (int i = 0; i < FEATURE_COUNT; i++) {
            double x = features != null && i < features.length && Float.isFinite(features[i])
                    ? features[i] : 0.0;
            weights[i] = clamp(weights[i] - lr * (error * x + L2_PERSONAL * weights[i]),
                    FEATURE_WEIGHT_MIN, FEATURE_WEIGHT_MAX);
        }
        return new Calibration(nextA, nextB, nextG, weights);
    }

}
