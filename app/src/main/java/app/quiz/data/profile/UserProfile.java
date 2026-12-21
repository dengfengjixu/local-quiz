package app.quiz.data.profile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import app.quiz.data.util.WeightCalculator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户画像：把单题权重升级为「一类题」的权重。
 *
 * 每个组聚合四个维度的特征（均为 0~1，越大越需要练）：
 * <ul>
 *   <li>f1 遗忘压力 = 组内 mean(组级紧迫度)，默认链路传入纯遗忘紧迫度 1-R，新题按最高紧迫度计；</li>
 *   <li>f2 覆盖率缺口 = 1 - 已做 / 总数；</li>
 *   <li>f3 正确率缺口 = 1 - 累计正确率，无样本时取中性 0.5；</li>
 *   <li>f4 速度惩罚 = 组内 mean(min(平均耗时 / 120, 1))，平均耗时由 totalTimeSpent / visitCount 推导。</li>
 * </ul>
 *
 * 组权重 W_g = clamp(0.40 f1 + 0.25 f3 + 0.20 f2 + 0.15 f4, 0.05, 1.0)，
 * 再按组归一得到配额 quota_g = W_g / ΣW，组内单题权重
 * w_q = (quota_g / n_g) × (0.70 + 0.30 × 局部紧迫度)。
 * 组配额只取决于组权重、与组大小无关；组内用局部紧迫度做微调。
 * f1 默认与局部紧迫度使用同一回调，也支持分别传入纯遗忘紧迫度与综合评分，
 * 避免掌握度信号在组权重与单题权重中重复计权。
 *
 * 纯 JVM 实现，不依赖 Android / Room，单测可直接验证。
 */
public final class UserProfile {

    private static final double W_FORGET = 0.40;
    private static final double W_ACCURACY = 0.25;
    private static final double W_COVERAGE = 0.20;
    private static final double W_SPEED = 0.15;

    private static final double MIN_GROUP_WEIGHT = 0.05;
    private static final double MAX_GROUP_WEIGHT = 1.0;

    /** 组内无作答样本时的中性正确率缺口。 */
    private static final double NEUTRAL_ACCURACY_GAP = 0.5;
    /** 单题平均耗时达到该秒数即视为完全「慢」。 */
    private static final double SLOW_SECONDS = 120.0;

    private static final double LOCAL_BASE = 0.70;
    private static final double LOCAL_SPAN = 0.30;
    /** 画像中不含该题时的兜底权重（取画像内单题均值）。 */
    private static final double FALLBACK_WEIGHT = 1.0;

    /** 单题紧迫度回调；组级 f1 与组内倍率可分别传入不同口径。 */
    public interface LocalUrgency {
        double of(String questionId, JsonObject stats);
    }

    /** 画像输入：一道题的稳定 ID、所属组键与当前 statsJson（可为 null）。 */
    public static final class Entry {
        public final String id;
        public final String groupKey;
        public final String statsJson;
        /** 调用方已解析好的 stats 对象；非空时避免重复解析 JSON。 */
        public final JsonObject parsedStats;

        public Entry(String id, String groupKey, String statsJson) {
            this(id, groupKey, statsJson, null);
        }

        public Entry(String id, String groupKey, String statsJson, JsonObject parsedStats) {
            this.id = id;
            this.groupKey = groupKey;
            this.statsJson = statsJson;
            this.parsedStats = parsedStats;
        }

        JsonObject statsObject() {
            return parsedStats != null ? parsedStats : parse(statsJson);
        }
    }

    private final Map<String, Double> questionWeights;
    private final double fallbackWeight;

    private UserProfile(Map<String, Double> questionWeights, double fallbackWeight) {
        this.questionWeights = questionWeights;
        this.fallbackWeight = fallbackWeight;
    }

    /** 构建画像；entries 为空时返回空画像（调用方按无记录处理）。 */
    public static UserProfile build(List<Entry> entries, LocalUrgency urgency) {
        return build(entries, urgency, urgency);
    }

    /**
     * 构建画像，支持组级紧迫度与组内局部紧迫度分离：
     * groupUrgency 用于组级 f1（可用纯遗忘紧迫度），localUrgency 用于组内倍率（可用综合评分）。
     */
    public static UserProfile build(List<Entry> entries, LocalUrgency groupUrgency,
            LocalUrgency localUrgency) {
        if (entries == null || entries.isEmpty()) {
            return new UserProfile(Collections.emptyMap(), FALLBACK_WEIGHT);
        }

        List<Resolved> resolved = new ArrayList<>(entries.size());
        Map<String, GroupStats> groups = new LinkedHashMap<>();
        for (Entry entry : entries) {
            if (entry == null || entry.id == null) {
                continue;
            }
            String groupKey = entry.groupKey == null ? QuestionGrouping.UNGROUPED : entry.groupKey;
            JsonObject stats = entry.statsObject();
            double groupValue = clamp(groupUrgency == null ? 0.0
                    : groupUrgency.of(entry.id, stats), 0.0, 1.0);
            double localValue = clamp(localUrgency == null ? 0.0
                    : localUrgency.of(entry.id, stats), 0.0, 1.0);

            GroupStats group = groups.get(groupKey);
            if (group == null) {
                group = new GroupStats();
                groups.put(groupKey, group);
            }
            group.add(stats, groupValue);
            resolved.add(new Resolved(entry.id, groupKey, localValue));
        }
        if (resolved.isEmpty()) {
            return new UserProfile(Collections.emptyMap(), FALLBACK_WEIGHT);
        }

        double totalGroupWeight = 0.0;
        Map<String, Double> groupWeights = new HashMap<>(groups.size() * 2);
        for (Map.Entry<String, GroupStats> item : groups.entrySet()) {
            double weight = item.getValue().weight();
            groupWeights.put(item.getKey(), weight);
            totalGroupWeight += weight;
        }

        Map<String, Double> weights = new HashMap<>(resolved.size() * 2);
        double sum = 0.0;
        for (Resolved item : resolved) {
            GroupStats group = groups.get(item.groupKey);
            double quota = groupWeights.get(item.groupKey) / totalGroupWeight;
            double share = quota / group.size;
            double weight = share * (LOCAL_BASE + LOCAL_SPAN * item.localUrgency);
            weights.put(item.id, weight);
            sum += weight;
        }
        return new UserProfile(weights, sum / resolved.size());
    }

    /** 按给定 ID 顺序返回权重；画像未覆盖的题目取画像内均值。 */
    public List<Double> weightsFor(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }
        List<Double> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            Double weight = id == null ? null : questionWeights.get(id);
            out.add(weight == null ? fallbackWeight : weight);
        }
        return out;
    }

    private static JsonObject parse(String statsJson) {
        if (statsJson == null || statsJson.isEmpty()) {
            return new JsonObject();
        }
        try {
            return JsonParser.parseString(statsJson).getAsJsonObject();
        } catch (Throwable ignored) {
            return new JsonObject();
        }
    }

    private static double clamp(double value, double min, double max) {
        if (!Double.isFinite(value)) {
            return min;
        }
        return Math.min(max, Math.max(min, value));
    }

    private static int optInt(JsonObject stats, String key) {
        try {
            return stats.has(key) && !stats.get(key).isJsonNull() ? stats.get(key).getAsInt() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Double optDouble(JsonObject stats, String key) {
        try {
            return stats.has(key) && !stats.get(key).isJsonNull() ? stats.get(key).getAsDouble() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 组内累计特征。 */
    private static final class GroupStats {
        int size;
        double urgencySum;
        int practiced;
        double timeSum;
        int accuracySamples;
        double correctSamples;

        void add(JsonObject stats, double localUrgency) {
            size++;
            urgencySum += localUrgency;
            if (!practiced(stats)) {
                return;
            }
            practiced++;
            timeSum += clamp(WeightCalculator.averageTimePerVisit(stats) / SLOW_SECONDS, 0.0, 1.0);

            int answered = optInt(stats, "answeredTotal");
            if (answered > 0) {
                accuracySamples += answered;
                correctSamples += Math.min(answered, Math.max(0, optInt(stats, "correctTotal")));
            } else {
                // stats 缺少累计对错字段：用 FSRS 难度代理一次作答样本。
                accuracySamples++;
                correctSamples += difficultyAccuracy(stats);
            }
        }

        double weight() {
            if (size == 0) {
                return MIN_GROUP_WEIGHT;
            }
            double forget = urgencySum / size;
            double coverage = 1.0 - (double) practiced / size;
            double accuracyGap = accuracySamples == 0
                    ? NEUTRAL_ACCURACY_GAP
                    : 1.0 - correctSamples / accuracySamples;
            double speed = practiced == 0 ? 0.0 : timeSum / practiced;
            double total = W_FORGET * forget + W_ACCURACY * accuracyGap
                    + W_COVERAGE * coverage + W_SPEED * speed;
            return clamp(total, MIN_GROUP_WEIGHT, MAX_GROUP_WEIGHT);
        }

        private static boolean practiced(JsonObject stats) {
            return optInt(stats, "visitCount") > 0 || optInt(stats, "answeredTotal") > 0;
        }

        private static double difficultyAccuracy(JsonObject stats) {
            Double difficulty = optDouble(stats, "fsrsDifficulty");
            return difficulty == null ? NEUTRAL_ACCURACY_GAP : clamp(1.0 - difficulty / 10.0, 0.0, 1.0);
        }
    }

    /** 已解析的题目及其组归属。 */
    private static final class Resolved {
        final String id;
        final String groupKey;
        final double localUrgency;

        Resolved(String id, String groupKey, double localUrgency) {
            this.id = id;
            this.groupKey = groupKey;
            this.localUrgency = localUrgency;
        }
    }
}
