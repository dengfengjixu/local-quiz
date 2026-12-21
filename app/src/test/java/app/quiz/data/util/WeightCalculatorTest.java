package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import app.quiz.kpsrs.core.fsrs.CardState;

import org.junit.Test;

/**
 * 权重优先模块（FSRS β₁）单元测试。
 * 时间固定为 2026-01-01T00:00:00Z，避免依赖系统时钟。
 */
public class WeightCalculatorTest {

    private static final long T0 = 1767225600000L;
    private static final long DAY = 86_400_000L;

    @Test
    public void initialStatsHaveMaxUrgencyAndFsrsFields() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        assertEquals(1.0, WeightCalculator.calculateWeightFromJson(stats.toString(), T0), 1e-9);
        assertTrue(stats.has("fsrsDueAt"));
        assertFalse(stats.has("fsrsLastReviewAt"));
    }

    @Test
    public void legacyStatsWithoutFsrsFallBackToMaxUrgency() {
        JsonObject legacy = JsonParser.parseString("{\"wrongStreak\":3,\"visitCount\":5}")
                .getAsJsonObject();
        JsonObject ensured = WeightCalculator.ensureFields(legacy, T0);
        assertEquals(3, ensured.get("wrongStreak").getAsInt());
        assertEquals(1.0, WeightCalculator.calculateWeightFromJson(ensured.toString(), T0), 1e-9);
    }

    @Test
    public void correctAnswerLowersUrgencyAndGrowsOverTime() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        WeightCalculator.updateQuestionStats(stats, 5, T0);
        WeightCalculator.applyCorrectness(stats, true, T0);

        assertTrue(stats.has("fsrsStability"));
        assertEquals(0.05, WeightCalculator.calculateWeightFromJson(stats.toString(), T0), 1e-9);

        double afterTenDays = WeightCalculator.calculateWeightFromJson(
                stats.toString(), T0 + 10 * DAY);
        assertTrue("权重应随遗忘增长", afterTenDays > 0.15);
        assertTrue(afterTenDays <= 1.0);
        assertTrue("权重不应被两位小数量化",
                Math.abs(afterTenDays * 100 - Math.round(afterTenDays * 100)) > 1e-4);
    }

    @Test
    public void wrongAnswerHasIndependentMasterySignal() {
        JsonObject correct = WeightCalculator.createInitialStats(T0);
        WeightCalculator.applyCorrectness(correct, true, T0);
        JsonObject wrong = WeightCalculator.createInitialStats(T0);
        WeightCalculator.applyCorrectness(wrong, false, T0);

        // 同一时刻两者 1-R 都为 0，答错题应凭独立的掌握度信号获得更高权重。
        assertEquals(0.0, WeightCalculator.forgettingUrgency(correct, T0), 1e-9);
        assertEquals(0.0, WeightCalculator.forgettingUrgency(wrong, T0), 1e-9);
        assertTrue(WeightCalculator.masterySignal(wrong)
                > WeightCalculator.masterySignal(correct));
        assertTrue(WeightCalculator.calculateWeight(wrong, T0)
                > WeightCalculator.calculateWeight(correct, T0));
        assertEquals(0.0, WeightCalculator.masterySignal(correct), 1e-9);
        assertEquals(0.75 + 0.25 / 3.0, WeightCalculator.masterySignal(wrong), 1e-9);
    }

    @Test
    public void forgettingUrgencyIsContinuousWithinDay() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        WeightCalculator.updateQuestionStats(stats, 5, T0);
        WeightCalculator.applyCorrectness(stats, true, T0);

        double sameTime = WeightCalculator.forgettingUrgency(stats, T0);
        double halfDay = WeightCalculator.forgettingUrgency(stats, T0 + DAY / 2);
        double oneDay = WeightCalculator.forgettingUrgency(stats, T0 + DAY);

        assertEquals(0.0, sameTime, 1e-9);
        assertTrue("半天内遗忘紧迫度应大于 0", halfDay > 0.0);
        assertTrue("一天内应连续增长", oneDay > halfDay);
    }

    @Test
    public void wrongAnswerSchedulesSoonerThanCorrectAnswer() {
        JsonObject good = WeightCalculator.createInitialStats(T0);
        WeightCalculator.applyCorrectness(good, true, T0);
        JsonObject again = WeightCalculator.createInitialStats(T0);
        WeightCalculator.applyCorrectness(again, false, T0);

        long goodDue = good.get("fsrsDueAt").getAsLong();
        long againDue = again.get("fsrsDueAt").getAsLong();
        assertTrue("Again 的到期时间必须早于 Good", againDue < goodDue);
    }

    @Test
    public void forgottenCardOutranksWellKnownCard() {
        long now = T0 + 100 * DAY;
        String strong = "{\"fsrsState\":" + CardState.REVIEW + ",\"fsrsStability\":50.0,\"fsrsDifficulty\":5.0,"
                + "\"fsrsLastReviewAt\":" + (now - DAY) + "}";
        String weak = "{\"fsrsState\":" + CardState.REVIEW + ",\"fsrsStability\":5.0,\"fsrsDifficulty\":5.0,"
                + "\"fsrsLastReviewAt\":" + (now - 20 * DAY) + "}";

        double strongWeight = WeightCalculator.calculateWeightFromJson(strong, now);
        double weakWeight = WeightCalculator.calculateWeightFromJson(weak, now);
        double newWeight = WeightCalculator.calculateWeightFromJson(null, now);

        assertTrue("生疏题权重应高于熟练题", weakWeight > strongWeight);
        assertTrue("未练习题目权重最高", newWeight > weakWeight);
        assertTrue(strongWeight >= 0.05 && strongWeight <= 1.0);
    }

    @Test
    public void malformedStatsFallBackToMaxUrgency() {
        assertEquals(1.0, WeightCalculator.calculateWeightFromJson("not-json", T0), 1e-9);
        assertEquals(1.0, WeightCalculator.calculateWeightFromJson("{}", T0), 1e-9);
        assertEquals(1.0, WeightCalculator.calculateWeightFromJson(null, T0), 1e-9);
    }

    @Test
    public void aiFeaturesFollowModelContract() {
        String statsJson = "{\"fsrsState\":" + CardState.REVIEW + ",\"fsrsStability\":30.0,\"fsrsDifficulty\":5.0,"
                + "\"fsrsLastReviewAt\":" + (T0 - 5 * DAY) + ",\"visitCount\":6,"
                + "\"totalTimeSpent\":270,\"wrongStreak\":1,\"correctCount\":2}";
        JsonObject stats = JsonParser.parseString(statsJson).getAsJsonObject();

        float[] features = WeightCalculator.aiFeatures(stats, T0);
        assertEquals(WeightCalculator.AI_FEATURE_COUNT, features.length);

        double r = WeightCalculator.retrievability(statsJson, T0);
        assertEquals(1.0 - r, features[0], 1e-6);
        assertEquals(r, features[1], 1e-6);
        // 平均耗时由 totalTimeSpent / visitCount 推导：270 / 6 = 45 秒
        assertEquals(45.0, WeightCalculator.averageTimePerVisit(stats), 1e-9);
        assertEquals(45f / 120f, features[8], 1e-6);
        for (float value : features) {
            assertTrue("特征必须在 [0,1] 内", value >= 0f && value <= 1f);
        }
    }

    @Test
    public void cumulativeAnswerCountersAccumulateAcrossSessions() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        WeightCalculator.applyCorrectness(stats, true, T0);
        WeightCalculator.applyCorrectness(stats, false, T0);
        WeightCalculator.applyCorrectness(stats, true, T0);

        assertEquals(3, stats.get("answeredTotal").getAsInt());
        assertEquals(2, stats.get("correctTotal").getAsInt());
        // 连对连错会复位，累计值不受影响。
        assertEquals(1, stats.get("correctCount").getAsInt());
        assertEquals(0, stats.get("wrongStreak").getAsInt());
    }

    @Test
    public void legacyStatsGetCumulativeCountersOnEnsure() {
        JsonObject legacy = JsonParser.parseString("{\"wrongStreak\":1,\"visitCount\":2}")
                .getAsJsonObject();
        WeightCalculator.ensureFields(legacy, T0);
        assertEquals(0, legacy.get("answeredTotal").getAsInt());
        assertEquals(0, legacy.get("correctTotal").getAsInt());
    }

    @Test
    public void fsrsStateSurvivesJsonRoundTrip() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        WeightCalculator.updateQuestionStats(stats, 8, T0);
        WeightCalculator.applyCorrectness(stats, false, T0);

        JsonObject reparsed = JsonParser.parseString(stats.toString()).getAsJsonObject();
        WeightCalculator.applyCorrectness(reparsed, true, T0 + DAY);

        assertTrue(reparsed.has("fsrsStability"));
        assertTrue(reparsed.has("fsrsDueAt"));
        assertTrue(reparsed.get("fsrsDueAt").getAsLong() > T0 + DAY);
        double weight = WeightCalculator.calculateWeightFromJson(
                reparsed.toString(), T0 + DAY);
        assertTrue(weight > 0.0 && weight <= 1.0);
    }
}
