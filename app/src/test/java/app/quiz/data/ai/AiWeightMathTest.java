package app.quiz.data.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 端侧 AI 权重数学逻辑单元测试。 */
public class AiWeightMathTest {

    @Test
    public void coldStartUsesFsrsOnly() {
        assertEquals(0.7, AiWeightMath.blend(0.7, 0.1, 0), 1e-9);
        assertEquals(0.0, AiWeightMath.aiAlpha(0), 1e-9);
    }

    @Test
    public void alphaRampsUpAndStopsAtMax() {
        assertTrue(AiWeightMath.aiAlpha(15) > 0.0);
        assertEquals(AiWeightMath.MAX_AI_BLEND, AiWeightMath.aiAlpha(30), 1e-9);
        assertEquals(AiWeightMath.MAX_AI_BLEND, AiWeightMath.aiAlpha(1000), 1e-9);
    }

    @Test
    public void blendedWeightCombinesBothSignals() {
        // 65% * 1.0 + 35% * 0.05 = 0.6675，保留连续值不做两位小数量化
        assertEquals(0.6675, AiWeightMath.blend(1.0, 0.05, 30), 1e-12);
        assertTrue(AiWeightMath.blend(1.0, 0.05, 30) < 1.0);
        assertTrue(AiWeightMath.blend(0.05, 1.0, 30) > 0.05);
    }

    @Test
    public void invalidAiWeightFallsBackToFsrs() {
        assertEquals(0.42, AiWeightMath.blend(0.42, Double.NaN, 100), 1e-9);
        assertEquals(1.0, AiWeightMath.blend(Double.NaN, Double.NaN, 100), 1e-9);
    }

    @Test
    public void sigmoidIsStableAndBounded() {
        assertEquals(0.5, AiWeightMath.sigmoid(0.0), 1e-9);
        assertEquals(1.0, AiWeightMath.sigmoid(100.0), 1e-9);
        assertEquals(0.0, AiWeightMath.sigmoid(-100.0), 1e-9);
        assertEquals(0.5, AiWeightMath.sigmoid(Double.NaN), 1e-9);
    }

    @Test
    public void correctOutcomeRaisesConfidenceForPositiveLogit() {
        double[] next = AiWeightMath.updateCalibration(1.0, 0.0, 2.0, true, 0);
        assertTrue("答对后 a 应增大", next[0] > 1.0);
    }

    @Test
    public void wrongOutcomeLowersConfidenceForPositiveLogit() {
        double[] next = AiWeightMath.updateCalibration(1.0, 0.0, 2.0, false, 0);
        assertTrue("答错后 a 应减小", next[0] < 1.0);
    }

    @Test
    public void calibrationStaysInsideSafeBounds() {
        double a = 1.0;
        double b = 0.0;
        for (int i = 0; i < 5000; i++) {
            double[] next = AiWeightMath.updateCalibration(a, b, 8.0, false, i);
            a = next[0];
            b = next[1];
        }
        assertTrue(a >= AiWeightMath.CAL_A_MIN && a <= AiWeightMath.CAL_A_MAX);
        assertTrue(b >= AiWeightMath.CAL_B_MIN && b <= AiWeightMath.CAL_B_MAX);
    }

    @Test
    public void zeroPersonalizationMatchesLegacyScore() {
        float[] features = {0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f};
        double legacy = AiWeightMath.sigmoid(1.2 * 0.5 - 0.3);
        double score = AiWeightMath.score(1.2, -0.3, 0.0,
                new double[AiWeightMath.FEATURE_COUNT], features, 0.5);
        assertEquals(legacy, AiWeightMath.sigmoid(score), 1e-9);
    }

    @Test
    public void featureWeightsAndGroupBiasShiftScore() {
        float[] features = new float[AiWeightMath.FEATURE_COUNT];
        features[0] = 1.0f;
        double[] weights = new double[AiWeightMath.FEATURE_COUNT];
        weights[0] = 0.8;
        double base = AiWeightMath.score(1.0, 0.0, 0.0, new double[9], features, 0.0);
        assertTrue("正特征权重应抬高打分",
                AiWeightMath.score(1.0, 0.0, 0.0, weights, features, 0.0) > base);
        assertTrue("正组偏置应抬高打分",
                AiWeightMath.score(1.0, 0.0, 0.5, new double[9], features, 0.0) > base);
    }

    @Test
    public void repeatedCorrectAnswersLearnPositiveFeatureWeight() {
        double a = 1.0;
        double b = 0.0;
        double g = 0.0;
        double[] weights = new double[9];
        float[] features = {0.9f, 0.1f, 0, 0, 0, 0, 0, 0, 0};
        for (int i = 0; i < 200; i++) {
            AiWeightMath.Calibration next = AiWeightMath.updatePersonalization(
                    a, b, g, weights, 0.0, features, true, i);
            a = next.a;
            b = next.b;
            g = next.groupBias;
            weights = next.featureWeights;
        }
        assertTrue("持续答对且特征恒为正值，该特征权重应上升", weights[0] > 0.0);
        double withWeights = AiWeightMath.sigmoid(
                AiWeightMath.score(a, b, g, weights, features, 0.0));
        double withoutWeights = AiWeightMath.sigmoid(
                AiWeightMath.score(a, b, g, new double[9], features, 0.0));
        assertTrue("学到的权重应提升预测正确概率", withWeights > withoutWeights);
    }

    @Test
    public void personalizationStaysInsideSafeBounds() {
        double a = 1.0;
        double b = 0.0;
        double g = 0.0;
        double[] weights = new double[9];
        float[] features = {1, 1, 1, 1, 1, 1, 1, 1, 1};
        for (int i = 0; i < 5000; i++) {
            AiWeightMath.Calibration next = AiWeightMath.updatePersonalization(
                    a, b, g, weights, 8.0, features, false, i);
            a = next.a;
            b = next.b;
            g = next.groupBias;
            weights = next.featureWeights;
        }
        assertTrue(a >= AiWeightMath.CAL_A_MIN && a <= AiWeightMath.CAL_A_MAX);
        assertTrue(g >= AiWeightMath.GROUP_BIAS_MIN && g <= AiWeightMath.GROUP_BIAS_MAX);
        for (double w : weights) {
            assertTrue(w >= AiWeightMath.FEATURE_WEIGHT_MIN
                    && w <= AiWeightMath.FEATURE_WEIGHT_MAX);
        }
    }
}
