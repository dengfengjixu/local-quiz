package app.quiz.data.util;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import app.quiz.kpsrs.core.fsrs.CardState;
import app.quiz.kpsrs.core.fsrs.FsrsCard;
import app.quiz.kpsrs.core.fsrs.FsrsRating;
import app.quiz.kpsrs.core.fsrs.FsrsScheduler;

/**
 * 权重优先引擎（Single Source of Truth）。
 *
 * 单题紧迫度由两个独立信号融合：
 * <ul>
 *   <li>遗忘紧迫度 forget = 1 - R(now)，R 使用连续天数计算可提取性；</li>
 *   <li>掌握度 mastery = 0.75 × 正确率缺口 + 0.25 × 连错惩罚，独立于遗忘曲线。</li>
 * </ul>
 * 单题基础权重 = 0.75 × forget + 0.25 × mastery；端侧 AI 特征由 {@link #aiFeatures} 提供，
 * 最终 FSRS + 端侧 AI 融合在 AiWeightEngine 中完成。
 *
 * FSRS 状态直接持久化在 question_progress.statsJson 中，随现有进度一起备份 / 恢复：
 * fsrsState / fsrsStep / fsrsStability / fsrsDifficulty / fsrsDueAt / fsrsLastReviewAt。
 *
 * 答对按 Good、答错按 Again 推进状态；FSRS 状态推进仍使用整天口径。
 * 纯静态方法，无状态，线程安全。
 */
public final class WeightCalculator {

    /** 权重下限：保留抽样区分度，避免 Fenwick 前缀和出现 0 权重。 */
    private static final double MIN_WEIGHT = 0.05;
    private static final double MAX_WEIGHT = 1.0;
    private static final double DAY_MS = 86_400_000.0;

    /** 单题基础权重中：遗忘紧迫度与「答错/未掌握」信号的占比。 */
    private static final double FORGET_WEIGHT = 0.75;
    private static final double MASTERY_WEIGHT = 0.25;
    /** 掌握度内部：正确率缺口与连错惩罚的权重。 */
    private static final double ACCURACY_GAP_WEIGHT = 0.75;
    private static final double WRONG_STREAK_WEIGHT = 0.25;
    /** 连错次数达到该值即视为连错惩罚满分。 */
    private static final double WRONG_STREAK_FULL = 3.0;
    /** 无作答样本时的中性掌握度。 */
    public static final double NEUTRAL_MASTERY = 0.5;

    /** 端侧 AI 模型输入特征数量，顺序必须与 assets/ai/weight_model.tflite 一致。 */
    public static final int AI_FEATURE_COUNT = 9;

    private static final FsrsScheduler SCHEDULER = new FsrsScheduler();

    private WeightCalculator() {
    }

    // ===== 权重计算 =====

    /**
     * 从 statsJson 计算当前权重（β₁：遗忘紧迫度）。
     * 缺失 / 损坏 / 旧格式数据一律按「未练习」处理，返回最高权重。
     */
    public static double calculateWeightFromJson(String statsJson, long nowMs) {
        if (statsJson == null || statsJson.isEmpty())
            return MAX_WEIGHT;
        try {
            return calculateWeight(JsonParser.parseString(statsJson).getAsJsonObject(), nowMs);
        } catch (Throwable ignored) {
            return MAX_WEIGHT;
        }
    }

    /** JsonObject 版本权重，供已解析 stats 的调用方复用（避免重复序列化）。 */
    public static double calculateWeight(JsonObject s, long nowMs) {
        if (s == null)
            return MAX_WEIGHT;
        try {
            return calculateUrgency(s, nowMs);
        } catch (Throwable ignored) {
            return MAX_WEIGHT;
        }
    }

    /**
     * 当前 FSRS 可提取性 R：新题 / 无复习记录 / 数据损坏均返回 0。
     */
    public static double retrievability(String statsJson, long nowMs) {
        if (statsJson == null || statsJson.isEmpty())
            return 0.0;
        try {
            return retrievability(JsonParser.parseString(statsJson).getAsJsonObject(), nowMs);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /** JsonObject 版本的当前 FSRS 可提取性 R，供端侧 AI 特征使用。 */
    public static double retrievability(JsonObject s, long nowMs) {
        if (s == null)
            return 0.0;
        try {
            if (!s.has("fsrsLastReviewAt") || s.get("fsrsLastReviewAt").isJsonNull())
                return 0.0;
            double r = SCHEDULER.retrievabilityContinuous(readCard(s, nowMs), nowMs);
            if (!Double.isFinite(r))
                return 0.0;
            return clamp(r, 0.0, 1.0);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /**
     * 端侧 AI 模型输入特征（顺序固定）：
     * 0 遗忘紧迫度 1-R，1 R，2 逾期天数/30，3 稳定性/100，4 难度/10，
     * 5 访问次数/20，6 连错次数/3，7 连对次数/5，8 平均耗时/120。
     */
    public static float[] aiFeatures(JsonObject stats, long now) {
        JsonObject s = stats != null ? stats : new JsonObject();
        double r = retrievability(s, now);
        double urgency = clamp(1.0 - r, 0.0, 1.0);

        Long lastReviewAt = optLongOrNull(s, "fsrsLastReviewAt");
        // 特征 2 为「距上次复习天数 / 30」，保持与 weight_model.tflite 训练时的语义一致。
        double elapsedDaysSinceReview = lastReviewAt == null ? 0.0
                : Math.max(0.0, (now - lastReviewAt) / DAY_MS);

        Double stability = optDouble(s, "fsrsStability");
        Double difficulty = optDouble(s, "fsrsDifficulty");
        double stabilityNorm = stability == null ? 0.0 : clamp(stability / 100.0, 0.0, 1.0);
        double difficultyNorm = difficulty == null ? 0.5 : clamp(difficulty / 10.0, 0.0, 1.0);

        int visitCount = Math.max(0, optInt(s, "visitCount", 0));
        int wrongStreak = Math.max(0, optInt(s, "wrongStreak", 0));
        int correctStreak = Math.max(0, optInt(s, "correctCount", 0));
        double avgTimeNorm = clamp(averageTimePerVisit(s) / 120.0, 0.0, 1.0);

        return new float[] {
                (float) urgency,
                (float) r,
                (float) clamp(elapsedDaysSinceReview / 30.0, 0.0, 1.0),
                (float) stabilityNorm,
                (float) difficultyNorm,
                (float) clamp(visitCount / 20.0, 0.0, 1.0),
                (float) clamp(wrongStreak / 3.0, 0.0, 1.0),
                (float) clamp(correctStreak / 5.0, 0.0, 1.0),
                (float) avgTimeNorm
        };
    }

    /**
     * 独立于 FSRS 遗忘曲线的「答错 / 未掌握」信号，取值 [0,1]，越大越需要练。
     *
     * 综合累计正确率缺口（主要）与当前连错次数（次要）；stats 缺少累计对错字段时
     * 用 FSRS 难度作为代理，完全没有样本时取中性值 0.5。
     */
    public static double masterySignal(JsonObject stats) {
        if (stats == null || stats.size() == 0) {
            return NEUTRAL_MASTERY;
        }
        int answered = Math.max(0, optInt(stats, "answeredTotal", 0));
        if (answered > 0) {
            int correct = Math.max(0, Math.min(answered, optInt(stats, "correctTotal", 0)));
            double accuracyGap = 1.0 - (double) correct / answered;
            double wrongStreak = clamp(optInt(stats, "wrongStreak", 0) / WRONG_STREAK_FULL,
                    0.0, 1.0);
            return clamp(ACCURACY_GAP_WEIGHT * accuracyGap
                    + WRONG_STREAK_WEIGHT * wrongStreak, 0.0, 1.0);
        }
        Double difficulty = optDouble(stats, "fsrsDifficulty");
        if (difficulty == null) {
            return NEUTRAL_MASTERY;
        }
        double difficultyGap = clamp(difficulty / 10.0, 0.0, 1.0);
        double wrongStreak = clamp(optInt(stats, "wrongStreak", 0) / WRONG_STREAK_FULL,
                0.0, 1.0);
        return clamp(ACCURACY_GAP_WEIGHT * difficultyGap
                + WRONG_STREAK_WEIGHT * wrongStreak, 0.0, 1.0);
    }

    /**
     * 纯遗忘紧迫度 1 - R(now)，不含掌握度与其他信号。
     * 未练习 / 缺失复习记录 / 损坏数据返回最高值 1.0。
     */
    public static double forgettingUrgency(JsonObject stats, long nowMs) {
        if (stats == null || !stats.has("fsrsLastReviewAt")
                || stats.get("fsrsLastReviewAt").isJsonNull()) {
            return MAX_WEIGHT;
        }
        double r = retrievability(stats, nowMs);
        if (!Double.isFinite(r)) {
            return MAX_WEIGHT;
        }
        return clamp(1.0 - r, 0.0, 1.0);
    }

    /**
     * 单题基础紧迫度 = 0.75 × 遗忘紧迫度 + 0.25 × 掌握度信号，钳制到 [MIN_WEIGHT, MAX_WEIGHT]。
     * 不使用两位小数量化，保留连续权重供加权抽样区分。
     */
    private static double calculateUrgency(JsonObject s, long nowMs) {
        double forget = forgettingUrgency(s, nowMs);
        if (forget >= MAX_WEIGHT && (!s.has("fsrsLastReviewAt")
                || s.get("fsrsLastReviewAt").isJsonNull())) {
            return MAX_WEIGHT;
        }
        double mastery = masterySignal(s);
        return clampWeight(FORGET_WEIGHT * forget + MASTERY_WEIGHT * mastery);
    }

    private static double clampWeight(double w) {
        return clamp(w, MIN_WEIGHT, MAX_WEIGHT);
    }

    private static double clamp(double val, double min, double max) {
        return Math.min(max, Math.max(min, val));
    }

    // ===== Stats 更新（返回修改后的 JsonObject） =====

    /** 平均单次耗时（秒），由累计耗时 / 作答次数推导，不单独持久化。 */
    public static double averageTimePerVisit(JsonObject stats) {
        if (stats == null) {
            return 0.0;
        }
        int visits = Math.max(0, optInt(stats, "visitCount", 0));
        if (visits == 0) {
            return 0.0;
        }
        int total = Math.max(0, optInt(stats, "totalTimeSpent", 0));
        return Math.round((double) total / visits);
    }

    /** 创建初始 stats：FSRS 新卡状态 + 统计字段。 */
    public static JsonObject createInitialStats(long now) {
        JsonObject s = new JsonObject();
        s.addProperty("wrongStreak", 0);
        s.addProperty("correctCount", 0);
        s.addProperty("answeredTotal", 0);
        s.addProperty("correctTotal", 0);
        s.addProperty("totalTimeSpent", 0);
        s.addProperty("visitCount", 0);
        s.addProperty("maxTimeSpent", 0);
        s.addProperty("lastTimeSpentSec", 0);
        s.addProperty("weight", MAX_WEIGHT);
        ProgressJson.ensureStatsVersion(s);
        writeCard(s, new FsrsCard(CardState.LEARNING, 0, null, null, now, null, 0L));
        return s;
    }

    /**
     * 确保 stats 包含所有必需字段。
     * 缺少 fsrs 字段的数据按未练习的新卡补齐，保留已有统计字段。
     */
    public static JsonObject ensureFields(JsonObject s, long now) {
        if (s == null)
            return createInitialStats(now);
        ProgressJson.ensureStatsVersion(s);
        ensureInt(s, "wrongStreak");
        ensureInt(s, "correctCount");
        ensureInt(s, "answeredTotal");
        ensureInt(s, "correctTotal");
        ensureInt(s, "totalTimeSpent");
        ensureInt(s, "visitCount");
        ensureInt(s, "maxTimeSpent");
        ensureInt(s, "lastTimeSpentSec");
        // 平均耗时由 totalTimeSpent / visitCount 推导，清理 stats 中的冗余字段。
        s.remove("avgTimePerVisit");
        if (!s.has("weight") || s.get("weight").isJsonNull())
            s.addProperty("weight", calculateUrgency(s, now));
        if (!s.has("fsrsState") || s.get("fsrsState").isJsonNull())
            writeCard(s, new FsrsCard(CardState.LEARNING, 0, null, null, now, null, 0L));
        return s;
    }

    /**
     * 答题后更新统计与 FSRS 状态。
     *
     * 答对 → Good；答错 → Again。状态推进后立即刷新权重。
     * 直接在传入的 JsonObject 上 mutate（调用方持有引用）。
     */
    public static void applyCorrectness(JsonObject stats, boolean isCorrect, long now) {
        stats = ensureFields(stats, now);

        if (!isCorrect) {
            stats.addProperty("wrongStreak", stats.get("wrongStreak").getAsInt() + 1);
            stats.addProperty("correctCount", 0);
        } else {
            stats.addProperty("wrongStreak", 0);
            stats.addProperty("correctCount", stats.get("correctCount").getAsInt() + 1);
        }

        // 累计对错只增不清零：供用户画像计算组级正确率，避免连对连错的瞬时值干扰。
        stats.addProperty("answeredTotal", stats.get("answeredTotal").getAsInt() + 1);
        if (isCorrect) {
            stats.addProperty("correctTotal", stats.get("correctTotal").getAsInt() + 1);
        }

        int rating = isCorrect ? FsrsRating.GOOD : FsrsRating.AGAIN;
        FsrsCard updated = SCHEDULER.review(readCard(stats, now), rating, now);
        writeCard(stats, updated);
        stats.addProperty("weight", calculateUrgency(stats, now));
    }

    /**
     * 记录答题耗时。
     * 直接在传入的 JsonObject 上 mutate。
     */
    public static void updateQuestionStats(JsonObject stats, int timeSpentSec, long now) {
        if (stats == null)
            stats = createInitialStats(now);
        stats = ensureFields(stats, now);

        int totalTimeSpent = stats.get("totalTimeSpent").getAsInt() + timeSpentSec;
        int visitCount = stats.get("visitCount").getAsInt() + 1;
        stats.addProperty("totalTimeSpent", totalTimeSpent);
        stats.addProperty("visitCount", visitCount);
        int maxTimeSpent = Math.max(stats.get("maxTimeSpent").getAsInt(), timeSpentSec);
        stats.addProperty("maxTimeSpent", maxTimeSpent);
        stats.addProperty("lastTimeSpentSec", timeSpentSec);
        stats.addProperty("weight", calculateUrgency(stats, now));
    }

    // ===== FSRS 状态编解码 =====

    private static FsrsCard readCard(JsonObject s, long now) {
        int state = optInt(s, "fsrsState", CardState.LEARNING);
        Integer step = optInteger(s, "fsrsStep", 0);
        Double stability = optDouble(s, "fsrsStability");
        Double difficulty = optDouble(s, "fsrsDifficulty");
        long dueAt = optLong(s, "fsrsDueAt", now);
        Long lastReviewAt = optLongOrNull(s, "fsrsLastReviewAt");
        return new FsrsCard(state, step, stability, difficulty, dueAt, lastReviewAt, 0L);
    }

    private static void writeCard(JsonObject s, FsrsCard card) {
        s.addProperty("fsrsState", card.getState());
        putNullableInt(s, "fsrsStep", card.getStep());
        putNullableDouble(s, "fsrsStability", card.getStability());
        putNullableDouble(s, "fsrsDifficulty", card.getDifficulty());
        s.addProperty("fsrsDueAt", card.getDueAt());
        putNullableLong(s, "fsrsLastReviewAt", card.getLastReviewAt());
    }

    private static void ensureInt(JsonObject s, String key) {
        if (!s.has(key) || s.get(key).isJsonNull())
            s.addProperty(key, 0);
    }

    private static int optInt(JsonObject s, String key, int fallback) {
        try {
            return s.has(key) && !s.get(key).isJsonNull() ? s.get(key).getAsInt() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Integer optInteger(JsonObject s, String key, Integer fallback) {
        try {
            return s.has(key) && !s.get(key).isJsonNull() ? s.get(key).getAsInt() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Double optDouble(JsonObject s, String key) {
        try {
            return s.has(key) && !s.get(key).isJsonNull() ? s.get(key).getAsDouble() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long optLong(JsonObject s, String key, long fallback) {
        try {
            return s.has(key) && !s.get(key).isJsonNull() ? s.get(key).getAsLong() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Long optLongOrNull(JsonObject s, String key) {
        try {
            return s.has(key) && !s.get(key).isJsonNull() ? s.get(key).getAsLong() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void putNullableInt(JsonObject s, String key, Integer value) {
        if (value == null)
            s.remove(key);
        else
            s.addProperty(key, value);
    }

    private static void putNullableDouble(JsonObject s, String key, Double value) {
        if (value == null)
            s.remove(key);
        else
            s.addProperty(key, value);
    }

    private static void putNullableLong(JsonObject s, String key, Long value) {
        if (value == null)
            s.remove(key);
        else
            s.addProperty(key, value);
    }
}
