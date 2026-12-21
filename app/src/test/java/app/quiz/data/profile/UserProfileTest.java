package app.quiz.data.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import app.quiz.data.util.WeightCalculator;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 用户画像单元测试：组配额与组规模无关、弱项组总质量更大、
 * 历史 stats 缺少累计对错时用难度代理且不崩。
 * 时间固定为 2026-01-01T00:00:00Z，避免依赖系统时钟。
 */
public class UserProfileTest {

    private static final long T0 = 1767225600000L;

    private static UserProfile build(List<UserProfile.Entry> entries) {
        return UserProfile.build(entries, (id, stats) -> WeightCalculator.calculateWeight(stats, T0));
    }

    /** 已掌握：连续答对三次、耗时短，当前局部紧迫度为最低档 0.05。 */
    private static String masteredStats() {
        JsonObject stats = WeightCalculator.createInitialStats(T0);
        for (int i = 0; i < 3; i++) {
            WeightCalculator.updateQuestionStats(stats, 5, T0);
            WeightCalculator.applyCorrectness(stats, true, T0);
        }
        return stats.toString();
    }

    private static double totalWeight(List<Double> weights) {
        double sum = 0;
        for (Double weight : weights) {
            sum += weight;
        }
        return sum;
    }

    @Test
    public void groupShareDoesNotDependOnGroupSize() {
        List<UserProfile.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            entries.add(new UserProfile.Entry("small" + i, "k:小", null));
        }
        for (int i = 0; i < 8; i++) {
            entries.add(new UserProfile.Entry("big" + i, "k:大", null));
        }

        UserProfile profile = build(entries);
        double small = totalWeight(profile.weightsFor(Arrays.asList("small0", "small1")));
        double big = totalWeight(profile.weightsFor(Arrays.asList(
                "big0", "big1", "big2", "big3", "big4", "big5", "big6", "big7")));

        assertEquals("同样特征下小组与大组的总权重应一致", small, big, 1e-9);
        assertEquals(1.0, small + big, 1e-9);
    }

    @Test
    public void weakGroupCarriesMoreTotalWeight() {
        List<UserProfile.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            entries.add(new UserProfile.Entry("good" + i, "k:已掌握", masteredStats()));
        }
        for (int i = 0; i < 4; i++) {
            entries.add(new UserProfile.Entry("bad" + i, "k:未开始", null));
        }

        UserProfile profile = build(entries);
        double good = totalWeight(profile.weightsFor(
                Arrays.asList("good0", "good1", "good2", "good3")));
        double bad = totalWeight(profile.weightsFor(
                Arrays.asList("bad0", "bad1", "bad2", "bad3")));

        assertTrue("未开始的一类题应占更大比重", bad > good * 5);
    }

    @Test
    public void lowAccuracyRaisesGroupWeight() {
        String goodStats = "{\"visitCount\":5,\"totalTimeSpent\":100,"
                + "\"answeredTotal\":5,\"correctTotal\":5}";
        String badStats = "{\"visitCount\":5,\"totalTimeSpent\":100,"
                + "\"answeredTotal\":5,\"correctTotal\":1}";

        // 局部紧迫度固定，只让正确率决定组权重差异。
        UserProfile profile = UserProfile.build(Arrays.asList(
                new UserProfile.Entry("good", "k:good", goodStats),
                new UserProfile.Entry("bad", "k:bad", badStats)), (id, stats) -> 0.5);

        double good = totalWeight(profile.weightsFor(Collections.singletonList("good")));
        double bad = totalWeight(profile.weightsFor(Collections.singletonList("bad")));
        assertTrue("正确率更低的一类题权重应更大", bad > good);
    }

    @Test
    public void legacyStatsWithoutCumulativeCountersUseDifficultyProxy() {
        String hard = "{\"visitCount\":3,\"totalTimeSpent\":90,\"fsrsDifficulty\":9}";
        String easy = "{\"visitCount\":3,\"totalTimeSpent\":90,\"fsrsDifficulty\":2}";

        UserProfile profile = build(Arrays.asList(
                new UserProfile.Entry("hard", "k:hard", hard),
                new UserProfile.Entry("easy", "k:easy", easy)));

        double hardWeight = profile.weightsFor(Collections.singletonList("hard")).get(0);
        double easyWeight = profile.weightsFor(Collections.singletonList("easy")).get(0);
        assertTrue("难度更高的历史 stats 应获得更高权重", hardWeight > easyWeight);
    }

    @Test
    public void brokenStatsDoNotBreakProfile() {
        UserProfile profile = build(Arrays.asList(
                new UserProfile.Entry("broken", "k:x", "{not json"),
                new UserProfile.Entry("missing", "k:x", null)));

        List<Double> weights = profile.weightsFor(Arrays.asList("broken", "missing"));
        assertEquals(2, weights.size());
        for (Double weight : weights) {
            assertTrue(weight > 0 && Double.isFinite(weight));
        }
    }

    @Test
    public void emptyProfileFallsBackToUnitWeights() {
        UserProfile profile = build(Collections.emptyList());
        assertEquals(Arrays.asList(1.0, 1.0), profile.weightsFor(Arrays.asList("a", "b")));
    }

    @Test
    public void unknownQuestionUsesProfileAverage() {
        List<UserProfile.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            entries.add(new UserProfile.Entry("q" + i, "k:x", null));
        }
        UserProfile profile = build(entries);

        double known = profile.weightsFor(Collections.singletonList("q0")).get(0);
        double unknown = profile.weightsFor(Collections.singletonList("ghost")).get(0);
        assertEquals(known, unknown, 1e-12);
    }
}
