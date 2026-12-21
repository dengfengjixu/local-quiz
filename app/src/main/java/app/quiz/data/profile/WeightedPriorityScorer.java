package app.quiz.data.profile;

import com.google.gson.JsonObject;
import app.quiz.data.util.WeightCalculator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 章节顺序练习完成后的综合出题评分（纯 JVM，不依赖 Android / Room）。
 *
 * 在纯遗忘紧迫度与端侧 AI 融合权重的基础上，叠加以章节为范围的稳健相对时间排序与掌握度：
 * <pre>
 * u_q = 0.50 × 时间遗忘因子 + 0.50 × 掌握度因子
 * </pre>
 * <ul>
 *   <li>时间遗忘因子：按章节内题目的 FSRS+AI 权重做百分位排名归一后映射到 [0.50, 1.00]，
 *       避免绝对间隔把第一天拉满、最后一天压到最低，也降低单个离群题对整体区间的影响；</li>
 *   <li>掌握度因子：0.75 × 正确率缺口 + 0.25 × 连错惩罚（连错 3 次封顶），
 *       累计正确率来自 answeredTotal / correctTotal，无样本时退回中性或 FSRS 难度代理。</li>
 * </ul>
 * 无任何差异时时间因子取中性值，仅由掌握度区分题目。
 */
public final class WeightedPriorityScorer {

    /** 时间遗忘因子在综合评分中的权重。 */
    static final double TIME_WEIGHT = 0.50;
    /** 掌握度因子在综合评分中的权重。 */
    static final double MASTERY_WEIGHT = 0.50;
    /** 章节内时间因子归一后的下限与上限。 */
    static final double TIME_MIN = 0.50;
    static final double TIME_MAX = 1.00;
    /** 无作答样本时的中性掌握度（与 WeightCalculator 共用）。 */
    static final double NEUTRAL_MASTERY = WeightCalculator.NEUTRAL_MASTERY;

    private static final double MIN_URGENCY = 0.05;
    private static final double MAX_URGENCY = 1.0;
    private static final double EPSILON = 1e-9;

    /** 单题现有 FSRS+AI 融合权重提供者。 */
    public interface BaseUrgency {
        double of(String questionId, JsonObject stats);
    }

    private WeightedPriorityScorer() {
    }

    /**
     * 计算章节内每道题的综合紧迫度，返回按输入顺序排列的 id → [0.05, 1.0] 映射。
     * 空输入或无效条目会被跳过；任何异常值回退为最高紧迫度，保证方向安全。
     */
    public static Map<String, Double> score(List<UserProfile.Entry> entries, BaseUrgency base) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (entries == null || entries.isEmpty()) {
            return out;
        }

        List<String> ids = new ArrayList<>(entries.size());
        List<JsonObject> parsedStats = new ArrayList<>(entries.size());
        List<Double> baseWeights = new ArrayList<>(entries.size());

        for (UserProfile.Entry entry : entries) {
            if (entry == null || entry.id == null) {
                continue;
            }
            JsonObject stats = entry.statsObject();
            double weight = base == null ? MAX_URGENCY : base.of(entry.id, stats);
            if (!Double.isFinite(weight)) {
                weight = MAX_URGENCY;
            }
            weight = clamp(weight, MIN_URGENCY, MAX_URGENCY);
            ids.add(entry.id);
            parsedStats.add(stats);
            baseWeights.add(weight);
        }
        if (ids.isEmpty()) {
            return out;
        }

        double[] normalized = rankNormalize(baseWeights);
        for (int i = 0; i < ids.size(); i++) {
            double timeScore = TIME_MIN + (TIME_MAX - TIME_MIN) * normalized[i];
            double mastery = mastery(parsedStats.get(i));
            double composite = TIME_WEIGHT * timeScore + MASTERY_WEIGHT * mastery;
            out.put(ids.get(i), clamp(composite, MIN_URGENCY, MAX_URGENCY));
        }
        return out;
    }

    /**
     * 百分位排名归一（0~1，并列取平均排名）：相比 min-max 不易被单个离群权重拉伸整体区间。
     * 全部相等或只有一个样本时返回中性值 0.5。
     */
    private static double[] rankNormalize(List<Double> values) {
        int n = values.size();
        double[] out = new double[n];
        if (n == 0) {
            return out;
        }
        if (n == 1) {
            out[0] = 0.5;
            return out;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> {
            int cmp = Double.compare(values.get(a), values.get(b));
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        double[] ranks = new double[n];
        int i = 0;
        while (i < n) {
            int j = i + 1;
            while (j < n && Math.abs(values.get(order[j]) - values.get(order[i])) <= EPSILON) {
                j++;
            }
            double avgRank = (i + j - 1) / 2.0;
            for (int k = i; k < j; k++) {
                ranks[order[k]] = avgRank;
            }
            i = j;
        }
        for (int k = 0; k < n; k++) {
            out[k] = ranks[k] / (n - 1.0);
        }
        return out;
    }

    /** 掌握度因子：复用 WeightCalculator 统一的「答错/未掌握」独立信号。 */
    static double mastery(JsonObject stats) {
        return WeightCalculator.masterySignal(stats);
    }

    private static double clamp(double value, double min, double max) {
        if (!Double.isFinite(value)) {
            return min;
        }
        return Math.min(max, Math.max(min, value));
    }
}
