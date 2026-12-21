package app.quiz.data.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 章节综合出题评分测试：相对时间归一压缩首末日差距、掌握度可反超时间差、
 * 连错封顶、历史 stats 难度代理与异常数据兜底。
 */
public class WeightedPriorityScorerTest {

    private static UserProfile.Entry entry(String id, String statsJson) {
        return new UserProfile.Entry(id, "k:章节", statsJson);
    }

    private static String stats(int answered, int correct, int wrongStreak) {
        return "{\"answeredTotal\":" + answered
                + ",\"correctTotal\":" + correct
                + ",\"wrongStreak\":" + wrongStreak + "}";
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void earlierAnswerKeepsLeadButRangeIsCompressed() {
        List<UserProfile.Entry> entries = Arrays.asList(
                entry("day1", stats(1, 1, 0)),
                entry("day5", stats(1, 1, 0)),
                entry("lastDay", stats(1, 1, 0)));
        Map<String, Double> base = new HashMap<>();
        base.put("day1", 0.30);
        base.put("day5", 0.15);
        base.put("lastDay", 0.05);

        Map<String, Double> scores = WeightedPriorityScorer.score(entries,
                (id, stats) -> base.get(id));

        assertTrue("更早作答的题仍应略靠前", scores.get("day1") > scores.get("day5"));
        assertTrue(scores.get("day5") > scores.get("lastDay"));
        // 相同掌握度下：时间因子被压缩到 [0.5, 1.0]，总分最多相差 0.5 × 0.5。
        double gap = scores.get("day1") - scores.get("lastDay");
        assertTrue("首末日权重差应被压缩", gap <= 0.25 + 1e-9);
        assertEquals(0.50, scores.get("day1"), 1e-9);
        assertEquals(0.25, scores.get("lastDay"), 1e-9);
    }

    @Test
    public void lowMasteryOutranksLaterCorrectAnswer() {
        List<UserProfile.Entry> entries = Arrays.asList(
                entry("firstDayCorrect", stats(1, 1, 0)),
                entry("wrongToday", stats(1, 0, 1)));
        Map<String, Double> base = new HashMap<>();
        base.put("firstDayCorrect", 0.30);
        base.put("wrongToday", 0.05);

        Map<String, Double> scores = WeightedPriorityScorer.score(entries,
                (id, stats) -> base.get(id));

        assertTrue("正确率低且有连错的题应排在更早答对题之前",
                scores.get("wrongToday") > scores.get("firstDayCorrect"));
    }

    @Test
    public void equalBaseWeightsUseNeutralTimeAndMasteryDecides() {
        List<UserProfile.Entry> entries = Arrays.asList(
                entry("good", stats(2, 2, 0)),
                entry("weak", stats(2, 0, 2)));

        Map<String, Double> scores = WeightedPriorityScorer.score(entries,
                (id, stats) -> 0.2);

        assertTrue(scores.get("weak") > scores.get("good"));
        double timeNeutral = WeightedPriorityScorer.TIME_WEIGHT
                * ((WeightedPriorityScorer.TIME_MIN + WeightedPriorityScorer.TIME_MAX) / 2.0);
        assertEquals(timeNeutral, scores.get("good"), 1e-9);
    }

    @Test
    public void masteryCombinesAccuracyGapAndWrongStreak() {
        assertEquals(0.0, WeightedPriorityScorer.mastery(parse(stats(4, 4, 0))), 1e-9);
        assertEquals(0.75 * 0.5 + 0.25 * (2.0 / 3.0),
                WeightedPriorityScorer.mastery(parse(stats(4, 2, 2))), 1e-9);

        // 连错惩罚在 3 次封顶。
        assertEquals(WeightedPriorityScorer.mastery(parse(stats(1, 0, 3))),
                WeightedPriorityScorer.mastery(parse(stats(1, 0, 9))), 1e-9);
    }

    @Test
    public void legacyStatsWithoutCumulativeCountersUseDifficultyProxy() {
        double hard = WeightedPriorityScorer.mastery(parse("{\"fsrsDifficulty\":9}"));
        double easy = WeightedPriorityScorer.mastery(parse("{\"fsrsDifficulty\":2}"));
        assertTrue("难度更高的历史 stats 掌握度应更低", hard > easy);
        assertEquals(WeightedPriorityScorer.NEUTRAL_MASTERY,
                WeightedPriorityScorer.mastery(parse("{}")), 1e-9);
        assertEquals(WeightedPriorityScorer.NEUTRAL_MASTERY,
                WeightedPriorityScorer.mastery(parse("{\"visitCount\":3}")), 1e-9);
    }

    @Test
    public void malformedOrMissingStatsStayFiniteAndInRange() {
        List<UserProfile.Entry> entries = Arrays.asList(
                entry("broken", "{not json"),
                entry("missing", null),
                entry("valid", stats(1, 1, 0)));
        Map<String, Double> scores = WeightedPriorityScorer.score(entries,
                (id, stats) -> "valid".equals(id) ? Double.NaN : 0.2);

        assertEquals(3, scores.size());
        for (Double score : scores.values()) {
            assertTrue(Double.isFinite(score));
            assertTrue(score >= 0.05 && score <= 1.0);
        }
    }

    @Test
    public void emptyInputReturnsEmptyScores() {
        assertTrue(WeightedPriorityScorer.score(null, (id, stats) -> 1.0).isEmpty());
        assertTrue(WeightedPriorityScorer.score(Arrays.asList(), (id, stats) -> 1.0).isEmpty());
    }

    @Test
    public void outlierWeightDoesNotCollapseOtherTimeScores() {
        List<UserProfile.Entry> entries = Arrays.asList(
                entry("outlier", stats(1, 1, 0)),
                entry("midA", stats(1, 1, 0)),
                entry("midB", stats(1, 1, 0)),
                entry("midC", stats(1, 1, 0)),
                entry("low", stats(1, 1, 0)));
        Map<String, Double> base = new HashMap<>();
        base.put("outlier", 1.0);
        base.put("midA", 0.24);
        base.put("midB", 0.22);
        base.put("midC", 0.20);
        base.put("low", 0.18);

        Map<String, Double> scores = WeightedPriorityScorer.score(entries,
                (id, stats) -> base.get(id));

        // 排名归一后，中间几题仍能保持区分度，而不是被单个离群值压到同一区间。
        assertTrue(scores.get("outlier") > scores.get("midA"));
        assertTrue(scores.get("midA") > scores.get("midB"));
        assertTrue(scores.get("midB") > scores.get("midC"));
        assertTrue(scores.get("midC") > scores.get("low"));
        assertEquals(0.50, scores.get("outlier"), 1e-9);
    }
}
