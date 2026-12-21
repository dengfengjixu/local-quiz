package app.quiz.data.analysis;

import static org.junit.Assert.assertTrue;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import app.quiz.data.ai.AiWeightMath;
import app.quiz.data.profile.QuestionGrouping;
import app.quiz.data.profile.UserProfile;
import app.quiz.data.util.QuestionSelector;
import app.quiz.data.util.WeightCalculator;

import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 权重模块分析执行器（JUnit 形式，供 scripts/weight_analysis.py 调用）。
 *
 * 输入：app/build/weight-analysis/snapshot.json（由脚本从真机数据库导出，只读）。
 * 输出：app/build/weight-analysis/result.json，覆盖 FSRS / 一类题画像 / Fenwick 抽样 / 端侧 AI 四层指标。
 *
 * 说明：
 * <ul>
 *   <li>真实部分：题库结构（题目、章节、分类、语义簇）、已有进度、AI 校准参数；</li>
 *   <li>模拟部分：设备上尚无答题记录，学习轨迹用确定性伪随机器模拟，
 *       但每一次判答都走真实的 WeightCalculator（updateQuestionStats + applyCorrectness）；</li>
 *   <li>TFLite 推理依赖 Android 运行时，JVM 单测无法执行，AI 层只验证 AiWeightMath 数学契约。</li>
 * </ul>
 * 快照缺失时自动跳过，不影响常规单测。
 */
public class WeightModuleAnalysisTest {

    private static final long DAY = 86_400_000L;
    private static final int TRIALS = 10_000;

    @Test
    public void analyze() throws Exception {
        File dir = workDir();
        File snapshotFile = new File(dir, "snapshot.json");
        Assume.assumeTrue("缺少权重分析快照，请先运行 scripts/weight_analysis.py：" + snapshotFile,
                snapshotFile.isFile());

        JsonObject snapshot = parse(new String(
                Files.readAllBytes(snapshotFile.toPath()), StandardCharsets.UTF_8));
        long exportedAt = snapshot.get("exportedAt").getAsLong();
        JsonObject bank = snapshot.getAsJsonObject("bank");
        JsonObject aiPrefs = snapshot.has("ai") ? snapshot.getAsJsonObject("ai") : new JsonObject();

        Map<String, Integer> clusters = new HashMap<>();
        if (snapshot.has("clusters")) {
            for (Map.Entry<String, JsonElement> entry : snapshot.getAsJsonObject("clusters").entrySet()) {
                clusters.put(entry.getKey(), entry.getValue().getAsInt());
            }
        }

        List<Question> questions = new ArrayList<>();
        for (JsonElement element : snapshot.getAsJsonArray("questions")) {
            JsonObject row = element.getAsJsonObject();
            String id = row.get("id").getAsString();
            String chapter = str(row, "chapter");
            String category = str(row, "category");
            Integer clusterId = clusters.get(id);
            questions.add(new Question(id, chapter, category,
                    clusterId == null ? -1 : clusterId));
        }
        assertTrue("快照题目为空", !questions.isEmpty());

        List<String> ids = new ArrayList<>();
        Map<String, Question> byId = new LinkedHashMap<>();
        for (Question question : questions) {
            ids.add(question.id);
            byId.put(question.id, question);
        }

        // 章节按名称稳定排序后分配模拟掌握度：索引越小越熟练、耗时越短。
        TreeSet<String> chapterNames = new TreeSet<>();
        for (Question question : questions) {
            chapterNames.add(question.chapter);
        }
        Map<String, Integer> chapterIndex = new HashMap<>();
        int chapterCursor = 0;
        for (String chapter : chapterNames) {
            chapterIndex.put(chapter, chapterCursor++);
        }
        for (Question question : questions) {
            int index = chapterIndex.get(question.chapter);
            question.ability = clamp(0.88 - 0.23 * index, 0.30, 0.92);
            question.baseSeconds = 20 + 24 * index;
        }

        Map<String, JsonObject> stats = new HashMap<>();
        int initialRows = 0;
        int doneOnce = 0;
        int sequentialDone = 0;
        int weightedDone = 0;
        int wrongTotal = 0;
        int answeredTotal = 0;
        int correctTotal = 0;
        if (snapshot.has("progress")) {
            for (JsonElement element : snapshot.getAsJsonArray("progress")) {
                JsonObject row = element.getAsJsonObject();
                String questionId = row.get("questionId").getAsString();
                if (!byId.containsKey(questionId)) {
                    continue;
                }
                doneOnce += intOf(row, "doneOnce");
                sequentialDone += intOf(row, "sequentialDone");
                weightedDone += intOf(row, "weightedDone");
                wrongTotal += intOf(row, "wrongCount");
                JsonObject progressStats = null;
                if (row.has("statsJson") && !row.get("statsJson").isJsonNull()) {
                    progressStats = parse(row.get("statsJson").getAsString());
                    stats.put(questionId, progressStats);
                    initialRows++;
                }
                answeredTotal += intOf(progressStats, "answeredTotal");
                correctTotal += intOf(progressStats, "correctTotal");
            }
        }
        // 真机已有答题记录时直接分析真实数据，不再模拟学习轨迹。
        boolean simulated = initialRows == 0;

        JsonObject root = obj();
        put(root, "generatedAt", System.currentTimeMillis());
        root.add("meta", meta(snapshot, bank, aiPrefs, questions, initialRows, chapterNames));

        // ===== 初始状态（真机现状）=====
        List<Double> initialWeights = new ArrayList<>();
        for (String id : ids) {
            initialWeights.add(WeightCalculator.calculateWeight(stats.get(id), exportedAt));
        }
        JsonObject initial = obj();
        put(initial, "progressRows", initialRows);
        put(initial, "questionCount", ids.size());
        put(initial, "doneOnce", doneOnce);
        put(initial, "sequentialDone", sequentialDone);
        put(initial, "weightedDone", weightedDone);
        put(initial, "wrongTotal", wrongTotal);
        put(initial, "answeredTotal", answeredTotal);
        put(initial, "correctTotal", correctTotal);
        put(initial, "accuracy", answeredTotal == 0 ? null
                : round((double) correctTotal / answeredTotal, 4));
        initial.add("weightStats", stats(initialWeights));
        root.add("initial", initial);

        // ===== 学习轨迹：真机无进度时模拟，有进度时直接用真实数据 =====
        long t0 = exportedAt;
        long analysisAt;
        if (simulated) {
            JsonArray rounds = arr();
            rounds.add(round("R1 顺序练习（全量）", 0L, ids.size(),
                    answerRound(ids, stats, byId, t0, 1)));
            List<String> r2 = weightedPick(questions, ids, stats, t0 + 3 * DAY,
                    Math.max(1, ids.size() / 2));
            rounds.add(round("R2 权重优先（抽取 " + r2.size() + " 题）", 3 * DAY, r2.size(),
                    answerRound(r2, stats, byId, t0 + 3 * DAY, 2)));
            List<String> r3 = weightedPick(questions, ids, stats, t0 + 10 * DAY,
                    Math.max(1, ids.size() / 2));
            rounds.add(round("R3 权重优先（抽取 " + r3.size() + " 题）", 10 * DAY, r3.size(),
                    answerRound(r3, stats, byId, t0 + 10 * DAY, 3)));
            root.add("simulation", rounds);
            analysisAt = t0 + 11 * DAY;
        } else {
            root.add("simulation", arr());
            analysisAt = exportedAt;
        }
        put(root, "simulated", simulated);
        put(root, "analysisAt", analysisAt);

        Map<String, Double> urgency = new HashMap<>();
        for (String id : ids) {
            urgency.put(id, WeightCalculator.calculateWeight(stats.get(id), analysisAt));
        }
        UserProfile profile = profileOf(questions, ids, stats, analysisAt);
        List<Double> weights = profile.weightsFor(ids);
        Map<String, Double> weightById = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            weightById.put(ids.get(i), weights.get(i));
        }

        JsonObject fsrs = obj();
        fsrs.add("weightStats", stats(weightValues(urgency, ids)));
        fsrs.add("urgencyHistogram", histogram(urgency, ids));
        fsrs.add("groups", groupStats(questions, ids, stats, weights, analysisAt));
        fsrs.add("curves", curves(questions, stats, analysisAt));
        put(fsrs, "newQuestionWeight",
                WeightCalculator.calculateWeightFromJson(null, analysisAt));
        put(fsrs, "freshCorrectWeight", freshWeight(analysisAt, true));
        put(fsrs, "freshWrongWeight", freshWeight(analysisAt, false));
        root.add("fsrs", fsrs);

        JsonObject profileJson = obj();
        MassSummary mass = massSummary(questions, ids, weightById, urgency);
        profileJson.add("groups", mass.groups);
        put(profileJson, "quotaSum", round(mass.quotaSum, 9));
        put(profileJson, "massSum", round(mass.massSum, 9));
        profileJson.add("checks", profileChecks());
        root.add("profile", profileJson);

        root.add("selector", selectorAnalysis(questions, ids, weights, weightById));
        root.add("ai", aiAnalysis(stats, ids, aiPrefs, analysisAt));

        JsonArray checks = arr();
        checks.add(check("权重取值在 [0.05, 1.0]", allInRange(urgency.values()), "min="
                + round(Collections.min(urgency.values()), 4) + ", max="
                + round(Collections.max(urgency.values()), 4)));
        checks.add(check("未练习题目权重 = 1.0",
                WeightCalculator.calculateWeightFromJson(null, analysisAt) == 1.0, "1.0"));
        checks.add(check("立即答对题目权重回落到下限 0.05",
                freshWeight(analysisAt, true) == 0.05, String.valueOf(freshWeight(analysisAt, true))));
        checks.add(check("组配额之和 = 1.0", Math.abs(mass.quotaSum - 1.0) < 1e-9,
                "配额和=" + round(mass.quotaSum, 9) + "，组质量之和=" + round(mass.massSum, 9)));
        checks.add(check("组总质量与组规模无关", sizeInvariancePasses(), "2 题组与 8 题组总质量相等"));
        checks.add(check("抽样结果去重且全覆盖", selectorCoversAll, TRIALS + " 次全量抽样"));
        checks.add(check("权重越高平均名次越靠前", selectorPositionCorrelation < -0.5,
                "corr=" + round(selectorPositionCorrelation, 4)));
        checks.add(check("首选概率与权重占比一致", selectorMaxProbabilityGap < 0.02,
                "maxGap=" + round(selectorMaxProbabilityGap, 4)));
        checks.add(check("AI α=0 时输出等于 FSRS 权重",
                AiWeightMath.blend(0.73, 0.10, 0) == 0.73, "0.73"));
        checks.add(check("AI 融合值位于 FSRS 与 AI 两端之间",
                AiWeightMath.blend(0.05, 1.0, 30) > 0.05
                        && AiWeightMath.blend(1.0, 0.05, 30) < 1.0,
                "blend(0.05,1.0,30)=" + AiWeightMath.blend(0.05, 1.0, 30)));
        checks.add(check("AI 非法输入回退 FSRS",
                AiWeightMath.blend(0.42, Double.NaN, 100) == 0.42
                        && AiWeightMath.blend(Double.NaN, Double.NaN, 100) == 1.0, "NaN 回退"));
        checks.add(check("AI 特征 9 维且均在 [0,1]", featureContractPasses(stats, ids, analysisAt),
                "30 题特征逐项校验"));
        checks.add(check("权重随遗忘时间单调不减", curveMonotonic(fsrs.getAsJsonArray("curves")),
                "0/1/3/7/14/30 天"));
        checks.add(check("分组回退顺序为 簇→分类→章节→未分组",
                QuestionGrouping.keyOf(0, "x", "y").equals("c:0")
                        && QuestionGrouping.keyOf(-1, "分类", "章节").equals("k:分类")
                        && QuestionGrouping.keyOf(-1, "", " 章节 ").equals("h:章节")
                        && QuestionGrouping.keyOf(-1, "", "").equals("k:未分组"), "4 条规则"));
        root.add("checks", checks);

        // 每题的最终画像明细（供报告取样展示），按画像权重降序。
        List<String> ranked = new ArrayList<>(ids);
        ranked.sort((a, b) -> Double.compare(weightById.get(b), weightById.get(a)));
        JsonArray samples = arr();
        for (String id : ranked) {
            Question question = byId.get(id);
            JsonObject row = obj();
            put(row, "id", id);
            put(row, "group", groupLabel(question.groupKey));
            put(row, "urgency", round(urgency.get(id), 4));
            put(row, "weight", round(weightById.get(id), 6));
            put(row, "accuracy", accuracy(stats.get(id)));
            put(row, "visits", intOf(stats.get(id), "visitCount"));
            put(row, "avgTime", round(Math.max(0.0, avgTimeOf(stats.get(id))), 1));
            put(row, "daysSinceReview", daysSince(stats.get(id), analysisAt));
            samples.add(row);
        }
        root.add("samples", samples);

        Files.write(new File(dir, "result.json").toPath(),
                new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
                        .toJson(root).getBytes(StandardCharsets.UTF_8));
    }

    // ===== 模拟学习 =====

    /** 按真实提交顺序（先记耗时、再判答）更新单题 stats，返回答对题数。 */
    private static int answerRound(List<String> order, Map<String, JsonObject> stats,
            Map<String, Question> byId, long now, int round) {
        int correct = 0;
        for (String id : order) {
            Question question = byId.get(id);
            if (question == null) {
                continue;
            }
            JsonObject s = stats.get(id);
            s = s == null ? WeightCalculator.createInitialStats(now)
                    : WeightCalculator.ensureFields(s, now);
            int seconds = (int) Math.round(question.baseSeconds
                    * (0.8 + 0.6 * unitHash(id, round * 31)));
            WeightCalculator.updateQuestionStats(s, seconds, now);
            boolean ok = unitHash(id, round * 17 + 3) < abilityForRound(question, round);
            WeightCalculator.applyCorrectness(s, ok, now);
            if (ok) {
                correct++;
            }
            stats.put(id, s);
        }
        return correct;
    }

    private static double abilityForRound(Question question, int round) {
        double delta = round == 1 ? 0.0 : (round == 2 ? -0.03 : 0.07);
        return clamp(question.ability + delta, 0.05, 0.97);
    }

    private static List<String> weightedPick(List<Question> questions, List<String> ids,
            Map<String, JsonObject> stats, long now, int count) {
        UserProfile profile = profileOf(questions, ids, stats, now);
        return QuestionSelector.selectByWeights(ids, profile.weightsFor(ids), count);
    }

    /** 与 QuizRepository#buildProfile 同口径：语义簇→分类→章节分组，紧迫度取 FSRS 权重。 */
    private static UserProfile profileOf(List<Question> questions, List<String> ids,
            Map<String, JsonObject> stats, long now) {
        Set<String> scope = new HashSet<>(ids);
        List<UserProfile.Entry> entries = new ArrayList<>(questions.size());
        for (Question question : questions) {
            if (!scope.contains(question.id)) {
                continue;
            }
            JsonObject s = stats.get(question.id);
            entries.add(new UserProfile.Entry(question.id, question.groupKey,
                    s == null ? null : s.toString()));
        }
        return UserProfile.build(entries, (questionId, s) -> WeightCalculator.calculateWeight(s, now));
    }

    // ===== 抽样分析 =====

    private static boolean selectorCoversAll;
    private static double selectorPositionCorrelation;
    private static double selectorMaxProbabilityGap;

    private static JsonObject selectorAnalysis(List<Question> questions, List<String> ids,
            List<Double> weights, Map<String, Double> weightById) {
        int n = ids.size();
        Map<String, Integer> indexOf = new HashMap<>();
        for (int i = 0; i < n; i++) {
            indexOf.put(ids.get(i), i);
        }
        List<String> ranked = new ArrayList<>(ids);
        ranked.sort((a, b) -> Double.compare(weightById.get(b), weightById.get(a)));
        Set<String> top10 = new HashSet<>(ranked.subList(0, Math.min(10, n)));

        Map<String, Integer> groupIndex = new LinkedHashMap<>();
        for (Question question : questions) {
            if (!groupIndex.containsKey(question.groupKey)) {
                groupIndex.put(question.groupKey, groupIndex.size());
            }
        }
        double[] groupFirst10 = new double[groupIndex.size()];

        double totalWeight = 0.0;
        for (double w : weights) {
            totalWeight += w;
        }

        double[] positionSum = new double[n];
        double[] firstPick = new double[n];
        double[] first5 = new double[n];
        double top10Hits = 0.0;
        boolean covered = true;
        for (int trial = 0; trial < TRIALS; trial++) {
            List<String> picked = QuestionSelector.selectByWeights(ids, weights, n);
            Set<String> unique = new HashSet<>(picked);
            if (picked.size() != n || unique.size() != n) {
                covered = false;
            }
            for (int i = 0; i < picked.size(); i++) {
                String id = picked.get(i);
                Integer qi = indexOf.get(id);
                if (qi == null) {
                    continue;
                }
                positionSum[qi] += i + 1;
                if (i == 0) {
                    firstPick[qi]++;
                }
                if (i < 5) {
                    first5[qi]++;
                }
                if (i < 10) {
                    Question question = questionsByKey(questions, id);
                    if (question != null) {
                        Integer gi = groupIndex.get(question.groupKey);
                        if (gi != null) {
                            groupFirst10[gi]++;
                        }
                    }
                    if (top10.contains(id)) {
                        top10Hits++;
                    }
                }
            }
        }
        selectorCoversAll = covered;

        List<Double> avgPosition = new ArrayList<>(n);
        List<Double> pickShare = new ArrayList<>(n);
        double maxGap = 0.0;
        for (int i = 0; i < n; i++) {
            avgPosition.add(positionSum[i] / TRIALS);
            double share = firstPick[i] / TRIALS;
            pickShare.add(share);
            maxGap = Math.max(maxGap, Math.abs(share - weights.get(i) / totalWeight));
        }
        selectorMaxProbabilityGap = maxGap;
        selectorPositionCorrelation = pearson(weights, avgPosition);

        List<Double> top5Position = new ArrayList<>();
        List<Double> bottom5Position = new ArrayList<>();
        for (int i = 0; i < Math.min(5, n); i++) {
            top5Position.add(avgPosition.get(indexOf.get(ranked.get(i))));
            bottom5Position.add(avgPosition.get(indexOf.get(ranked.get(n - 1 - i))));
        }

        JsonObject out = obj();
        put(out, "trials", TRIALS);
        put(out, "questions", n);
        put(out, "weightPositionCorrelation", round(selectorPositionCorrelation, 4));
        put(out, "weightFirstPickCorrelation", round(pearson(weights, pickShare), 4));
        put(out, "maxFirstPickGap", round(maxGap, 4));
        put(out, "top5AvgPosition", round(mean(top5Position), 2));
        put(out, "bottom5AvgPosition", round(mean(bottom5Position), 2));
        put(out, "uniformBaselinePosition", round((n + 1) / 2.0, 2));
        put(out, "top10HitsInFirst10", round(top10Hits / TRIALS, 2));
        put(out, "top10TheoreticalHits", round(10.0 * massOf(top10, weightById) / totalWeight, 2));

        JsonArray groupComposition = arr();
        double massTotal = totalWeight;
        for (Map.Entry<String, Integer> entry : groupIndex.entrySet()) {
            JsonObject row = obj();
            put(row, "group", groupLabel(entry.getKey()));
            put(row, "actual", round(groupFirst10[entry.getValue()] / TRIALS, 2));
            double groupMass = 0.0;
            for (Question question : questions) {
                if (question.groupKey.equals(entry.getKey())) {
                    groupMass += weightById.get(question.id);
                }
            }
            put(row, "expected", round(groupMass / massTotal * 10.0, 2));
            groupComposition.add(row);
        }
        put(out, "massTotal", round(massTotal, 6));
        out.add("firstTenGroupComposition", groupComposition);

        JsonArray top = arr();
        for (int i = 0; i < Math.min(5, n); i++) {
            JsonObject row = obj();
            put(row, "id", ranked.get(i));
            put(row, "weight", round(weightById.get(ranked.get(i)), 4));
            put(row, "avgPosition", round(avgPosition.get(indexOf.get(ranked.get(i))), 2));
            put(row, "firstPickShare", round(pickShare.get(indexOf.get(ranked.get(i))), 4));
            put(row, "first5Share", round(first5[indexOf.get(ranked.get(i))] / TRIALS, 4));
            top.add(row);
        }
        out.add("highestWeights", top);

        JsonArray bottom = arr();
        for (int i = 0; i < Math.min(5, n); i++) {
            JsonObject row = obj();
            String id = ranked.get(n - 1 - i);
            put(row, "id", id);
            put(row, "weight", round(weightById.get(id), 4));
            put(row, "avgPosition", round(avgPosition.get(indexOf.get(id)), 2));
            put(row, "firstPickShare", round(pickShare.get(indexOf.get(id)), 4));
            put(row, "first5Share", round(first5[indexOf.get(id)] / TRIALS, 4));
            bottom.add(row);
        }
        out.add("lowestWeights", bottom);

        // 边界：权重列表缺失 / 非法时按 1.0 兜底，不崩且数量正确。
        List<String> fallback = QuestionSelector.selectByWeights(ids, null, n);
        List<Double> bad = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            bad.add(i % 3 == 0 ? Double.NaN : (i % 3 == 1 ? -1.0 : 2.0));
        }
        List<String> badPicked = QuestionSelector.selectByWeights(ids, bad, n);
        put(out, "fallbackMissingWeights", fallback.size() == n && new HashSet<>(fallback).size() == n);
        put(out, "fallbackIllegalWeights", badPicked.size() == n
                && new HashSet<>(badPicked).size() == n);
        put(out, "countClampedToSize",
                QuestionSelector.selectByWeights(ids, weights, n * 3).size() == n);
        put(out, "zeroCountEmpty",
                QuestionSelector.selectByWeights(ids, weights, 0).isEmpty());
        return out;
    }

    private static Question questionsByKey(List<Question> questions, String id) {
        for (Question question : questions) {
            if (question.id.equals(id)) {
                return question;
            }
        }
        return null;
    }

    private static double massOf(Set<String> ids, Map<String, Double> weightById) {
        double sum = 0.0;
        for (String id : ids) {
            sum += weightById.get(id);
        }
        return sum;
    }

    // ===== 画像 / 分组 =====

    /** 组总质量与反解配额：质量 = 配额 × (0.70 + 0.30 × 组内平均紧迫度)。 */
    private static MassSummary massSummary(List<Question> questions, List<String> ids,
            Map<String, Double> weightById, Map<String, Double> urgency) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Question question : questions) {
            groups.computeIfAbsent(question.groupKey, key -> new ArrayList<>()).add(question.id);
        }
        JsonArray out = arr();
        double quotaSum = 0.0;
        double massSum = 0.0;
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            double mass = 0.0;
            double urgencySum = 0.0;
            for (String id : entry.getValue()) {
                mass += weightById.get(id);
                urgencySum += urgency.get(id);
            }
            double meanUrgency = urgencySum / entry.getValue().size();
            double quota = mass / (0.70 + 0.30 * meanUrgency);
            JsonObject row = obj();
            put(row, "group", groupLabel(entry.getKey()));
            put(row, "size", entry.getValue().size());
            put(row, "quota", round(quota, 6));
            put(row, "mass", round(mass, 6));
            put(row, "meanUrgency", round(meanUrgency, 4));
            put(row, "avgQuestionWeight", round(mass / entry.getValue().size(), 6));
            out.add(row);
            quotaSum += quota;
            massSum += mass;
        }
        MassSummary summary = new MassSummary();
        summary.groups = out;
        summary.quotaSum = quotaSum;
        summary.massSum = massSum;
        return summary;
    }

    private static final class MassSummary {
        JsonArray groups;
        double quotaSum;
        double massSum;
    }

    private static JsonArray groupStats(List<Question> questions, List<String> ids,
            Map<String, JsonObject> stats, List<Double> weights, long now) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Question question : questions) {
            groups.computeIfAbsent(question.groupKey, key -> new ArrayList<>()).add(question.id);
        }
        Map<String, Double> weightById = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            weightById.put(ids.get(i), weights.get(i));
        }
        JsonArray out = arr();
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            double urgencySum = 0.0;
            double weightSum = 0.0;
            double timeSum = 0.0;
            int answered = 0;
            int correct = 0;
            int timeCount = 0;
            for (String id : entry.getValue()) {
                JsonObject s = stats.get(id);
                urgencySum += WeightCalculator.calculateWeight(s, now);
                weightSum += weightById.get(id);
                if (s != null) {
                    answered += intOf(s, "answeredTotal");
                    correct += intOf(s, "correctTotal");
                    double avgTime = avgTimeOf(s);
                    if (avgTime >= 0) {
                        timeSum += avgTime;
                        timeCount++;
                    }
                }
            }
            JsonObject row = obj();
            put(row, "group", groupLabel(entry.getKey()));
            put(row, "size", entry.getValue().size());
            put(row, "meanUrgency", round(urgencySum / entry.getValue().size(), 4));
            put(row, "mass", round(weightSum, 6));
            put(row, "avgQuestionWeight", round(weightSum / entry.getValue().size(), 6));
            put(row, "accuracy", answered == 0 ? null : round((double) correct / answered, 4));
            put(row, "answered", answered);
            put(row, "avgTime", timeCount == 0 ? null : round(timeSum / timeCount, 1));
            out.add(row);
        }
        return out;
    }

    private static JsonArray curves(List<Question> questions, Map<String, JsonObject> stats,
            long analysisAt) {
        Map<String, List<Question>> groups = new LinkedHashMap<>();
        for (Question question : questions) {
            groups.computeIfAbsent(question.groupKey, key -> new ArrayList<>()).add(question);
        }
        long[] offsets = { 0L, 1L, 3L, 7L, 14L, 30L };
        JsonArray out = arr();
        for (Map.Entry<String, List<Question>> entry : groups.entrySet()) {
            Question least = null;
            Question most = null;
            double leastUrgency = Double.MAX_VALUE;
            double mostUrgency = -1.0;
            for (Question question : entry.getValue()) {
                double u = WeightCalculator.calculateWeight(stats.get(question.id), analysisAt);
                if (u < leastUrgency) {
                    leastUrgency = u;
                    least = question;
                }
                if (u > mostUrgency) {
                    mostUrgency = u;
                    most = question;
                }
            }
            out.add(curve(least, stats, analysisAt, offsets));
            if (most != null && least != null && !most.id.equals(least.id)) {
                out.add(curve(most, stats, analysisAt, offsets));
            }
        }
        return out;
    }

    private static JsonObject curve(Question question, Map<String, JsonObject> stats,
            long analysisAt, long[] offsets) {
        JsonObject out = obj();
        if (question == null) {
            return out;
        }
        JsonObject s = stats.get(question.id);
        put(out, "id", question.id);
        put(out, "group", groupLabel(question.groupKey));
        put(out, "daysSinceReview", daysSince(s, analysisAt));
        JsonArray points = arr();
        for (long offset : offsets) {
            JsonObject point = obj();
            put(point, "days", offset);
            put(point, "weight", WeightCalculator.calculateWeight(s, analysisAt + offset * DAY));
            points.add(point);
        }
        out.add("points", points);
        return out;
    }

    private static boolean curveMonotonic(JsonArray curves) {
        for (JsonElement element : curves) {
            JsonArray points = element.getAsJsonObject().getAsJsonArray("points");
            double previous = -1.0;
            for (JsonElement point : points) {
                double weight = point.getAsJsonObject().get("weight").getAsDouble();
                if (weight < previous - 1e-9) {
                    return false;
                }
                previous = weight;
            }
        }
        return true;
    }

    // ===== 端侧 AI =====

    private static JsonObject aiAnalysis(Map<String, JsonObject> stats, List<String> ids,
            JsonObject prefs, long now) {
        JsonObject out = obj();
        double a = doubleOf(prefs, "a", 1.0);
        double b = doubleOf(prefs, "b", 0.0);
        int samples = intOf(prefs, "samples");
        put(out, "calibrationA", a);
        put(out, "calibrationB", b);
        put(out, "samples", samples);
        put(out, "effectiveAlpha", round(AiWeightMath.aiAlpha(samples), 4));

        JsonArray ramp = arr();
        for (int s : new int[] { 0, 5, 10, 15, 20, 30, 60, 120 }) {
            JsonObject row = obj();
            put(row, "samples", s);
            put(row, "alpha", round(AiWeightMath.aiAlpha(s), 4));
            ramp.add(row);
        }
        out.add("alphaRamp", ramp);

        JsonArray blend = arr();
        for (double fsrs : new double[] { 0.2, 0.5, 0.8 }) {
            for (double ai : new double[] { 0.05, 0.3, 0.5, 0.8 }) {
                JsonObject row = obj();
                put(row, "fsrs", fsrs);
                put(row, "ai", ai);
                put(row, "blended", AiWeightMath.blend(fsrs, ai, 30));
                blend.add(row);
            }
        }
        out.add("blendTable", blend);

        JsonArray fallback = arr();
        fallback.add(check("AI 权重 NaN 回退 FSRS", AiWeightMath.blend(0.42, Double.NaN, 100) == 0.42,
                "0.42"));
        fallback.add(check("FSRS 权重 NaN 取上限", AiWeightMath.blend(Double.NaN, Double.NaN, 100) == 1.0,
                "1.0"));
        fallback.add(check("冷启动 α=0", AiWeightMath.aiAlpha(0) == 0.0, "0.0"));
        out.add("fallbackChecks", fallback);

        // 边界压测：随机输入下输出必须始终在 [0.05, 1.0] 且保留两位小数。
        java.util.Random random = new java.util.Random(20261214L);
        boolean boundsOk = true;
        double min = 1.0;
        double max = 0.05;
        for (int i = 0; i < 10_000; i++) {
            double fsrs = random.nextDouble();
            double ai = random.nextDouble();
            int s = random.nextInt(80);
            double value = AiWeightMath.blend(fsrs, ai, s);
            if (value < 0.05 - 1e-9 || value > 1.0 + 1e-9
                    || Math.abs(value * 100 - Math.rint(value * 100)) > 1e-6) {
                boundsOk = false;
            }
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        JsonObject bounds = obj();
        put(bounds, "trials", 10_000);
        put(bounds, "pass", boundsOk);
        put(bounds, "min", min);
        put(bounds, "max", max);
        out.add("boundsFuzz", bounds);

        // 在线校准数学验证：真实规律 sigmoid(1.6z)，初始 a=1,b=0 偏保守。
        double ca = 1.0;
        double cb = 0.0;
        double brierBefore = 0.0;
        double brierAfter = 0.0;
        int steps = 400;
        for (int i = 0; i < steps; i++) {
            double z = (unitHash("logit", i) - 0.5) * 4.0;
            boolean correct = unitHash("truth", i) < AiWeightMath.sigmoid(1.6 * z);
            double pBefore = AiWeightMath.sigmoid(1.0 * z + 0.0);
            double label = correct ? 1.0 : 0.0;
            brierBefore += Math.pow(pBefore - label, 2);
            double[] next = AiWeightMath.updateCalibration(ca, cb, z, correct, i);
            ca = next[0];
            cb = next[1];
            double pAfter = AiWeightMath.sigmoid(ca * z + cb);
            brierAfter += Math.pow(pAfter - label, 2);
        }
        JsonObject calibration = obj();
        put(calibration, "steps", steps);
        put(calibration, "aStart", 1.0);
        put(calibration, "bStart", 0.0);
        put(calibration, "aEnd", round(ca, 4));
        put(calibration, "bEnd", round(cb, 4));
        put(calibration, "brierStart", round(brierBefore / steps, 4));
        put(calibration, "brierEnd", round(brierAfter / steps, 4));
        out.add("calibration", calibration);

        JsonArray featureRanges = arr();
        double[] mins = new double[WeightCalculator.AI_FEATURE_COUNT];
        double[] maxs = new double[WeightCalculator.AI_FEATURE_COUNT];
        double[] sums = new double[WeightCalculator.AI_FEATURE_COUNT];
        Arrays.fill(mins, Double.MAX_VALUE);
        Arrays.fill(maxs, -Double.MAX_VALUE);
        for (String id : ids) {
            float[] features = WeightCalculator.aiFeatures(stats.get(id), now);
            for (int i = 0; i < features.length; i++) {
                mins[i] = Math.min(mins[i], features[i]);
                maxs[i] = Math.max(maxs[i], features[i]);
                sums[i] += features[i];
            }
        }
        String[] names = { "1-R 遗忘紧迫度", "R 可提取性", "逾期天数/30", "稳定性/100", "难度/10",
                "访问次数/20", "连错/3", "连对/5", "平均耗时/120" };
        for (int i = 0; i < WeightCalculator.AI_FEATURE_COUNT; i++) {
            JsonObject row = obj();
            put(row, "index", i);
            put(row, "name", names[i]);
            put(row, "min", round(mins[i], 4));
            put(row, "max", round(maxs[i], 4));
            put(row, "mean", round(sums[i] / ids.size(), 4));
            featureRanges.add(row);
        }
        out.add("featureRanges", featureRanges);
        return out;
    }

    private static boolean featureContractPasses(Map<String, JsonObject> stats, List<String> ids,
            long now) {
        for (String id : ids) {
            float[] features = WeightCalculator.aiFeatures(stats.get(id), now);
            if (features.length != WeightCalculator.AI_FEATURE_COUNT) {
                return false;
            }
            for (float value : features) {
                if (!Float.isFinite(value) || value < 0f || value > 1f) {
                    return false;
                }
            }
        }
        return true;
    }

    // ===== 小工具 =====

    private static JsonObject meta(JsonObject snapshot, JsonObject bank, JsonObject aiPrefs,
            List<Question> questions, int initialRows, Set<String> chapters) {
        JsonObject out = obj();
        put(out, "bankId", str(bank, "bankId"));
        put(out, "bankName", str(bank, "name"));
        put(out, "bankUuid", str(bank, "uuid"));
        put(out, "questionCount", questions.size());
        put(out, "chapterCount", chapters.size());
        int clustered = 0;
        for (Question question : questions) {
            if (question.clusterId >= 0) {
                clustered++;
            }
        }
        put(out, "clusteredQuestions", clustered);
        put(out, "clusterFallback", clustered == 0 ? "category" : "cluster");
        put(out, "initialProgressRows", initialRows);
        put(out, "device", snapshot.has("device") ? snapshot.get("device") : new JsonObject());
        out.add("aiPrefs", aiPrefs);
        return out;
    }

    private static JsonObject round(String name, long offset, int answered, int correct) {
        JsonObject out = obj();
        put(out, "name", name);
        put(out, "at", offset);
        put(out, "answered", answered);
        put(out, "correct", correct);
        put(out, "accuracy", answered == 0 ? null : round((double) correct / answered, 4));
        return out;
    }

    private static JsonArray profileChecks() {
        JsonArray checks = arr();
        List<UserProfile.Entry> entries = new ArrayList<>();
        List<String> smallIds = new ArrayList<>();
        List<String> bigIds = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String id = "small" + i;
            smallIds.add(id);
            entries.add(new UserProfile.Entry(id, "k:小", null));
        }
        for (int i = 0; i < 8; i++) {
            String id = "big" + i;
            bigIds.add(id);
            entries.add(new UserProfile.Entry(id, "k:大", null));
        }
        UserProfile profile = UserProfile.build(entries, (id, s) -> 1.0);
        double smallMass = 0.0;
        for (double w : profile.weightsFor(smallIds)) {
            smallMass += w;
        }
        double bigMass = 0.0;
        for (double w : profile.weightsFor(bigIds)) {
            bigMass += w;
        }
        checks.add(check("组总质量与组规模无关", Math.abs(smallMass - bigMass) < 1e-9,
                "2 题组=" + round(smallMass, 6) + "，8 题组=" + round(bigMass, 6)));

        UserProfile empty = UserProfile.build(Collections.emptyList(), null);
        List<Double> fallback = empty.weightsFor(Arrays.asList("a", "b"));
        checks.add(check("空画像回退单位权重",
                fallback.get(0) == 1.0 && fallback.get(1) == 1.0, fallback.toString()));

        UserProfile broken = UserProfile.build(Arrays.asList(
                new UserProfile.Entry("broken", "k:x", "{not json"),
                new UserProfile.Entry("missing", "k:x", null)), (id, s) -> 0.5);
        List<Double> brokenWeights = broken.weightsFor(Arrays.asList("broken", "missing"));
        boolean finite = true;
        for (double w : brokenWeights) {
            finite &= Double.isFinite(w) && w > 0;
        }
        checks.add(check("损坏 stats 不破坏画像", finite, brokenWeights.toString()));
        return checks;
    }

    private static boolean sizeInvariancePasses() {
        for (JsonElement element : profileChecks()) {
            JsonObject check = element.getAsJsonObject();
            if ("组总质量与组规模无关".equals(check.get("name").getAsString())) {
                return check.get("pass").getAsBoolean();
            }
        }
        return false;
    }

    private static double freshWeight(long now, boolean correct) {
        JsonObject stats = WeightCalculator.createInitialStats(now);
        WeightCalculator.applyCorrectness(stats, correct, now);
        return WeightCalculator.calculateWeight(stats, now);
    }

    private static List<Double> weightValues(Map<String, Double> urgency, List<String> ids) {
        List<Double> values = new ArrayList<>(ids.size());
        for (String id : ids) {
            values.add(urgency.get(id));
        }
        return values;
    }

    private static JsonArray histogram(Map<String, Double> urgency, List<String> ids) {
        double[][] bins = { { 0.0, 0.2 }, { 0.2, 0.4 }, { 0.4, 0.6 }, { 0.6, 0.8 }, { 0.8, 1.00001 } };
        int[] counts = new int[bins.length];
        for (String id : ids) {
            double value = urgency.get(id);
            for (int i = 0; i < bins.length; i++) {
                if (value >= bins[i][0] && value < bins[i][1]) {
                    counts[i]++;
                    break;
                }
            }
        }
        JsonArray out = arr();
        for (int i = 0; i < bins.length; i++) {
            JsonObject row = obj();
            put(row, "range", String.format(java.util.Locale.US, "%.2f-%.2f", bins[i][0],
                    Math.min(1.0, bins[i][1])));
            put(row, "count", counts[i]);
            out.add(row);
        }
        return out;
    }

    private static JsonObject stats(List<Double> values) {
        JsonObject out = obj();
        if (values.isEmpty()) {
            return out;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        put(out, "min", round(sorted.get(0), 4));
        put(out, "p25", round(percentile(sorted, 0.25), 4));
        put(out, "median", round(percentile(sorted, 0.50), 4));
        put(out, "p75", round(percentile(sorted, 0.75), 4));
        put(out, "max", round(sorted.get(sorted.size() - 1), 4));
        put(out, "mean", round(mean(sorted), 4));
        put(out, "distinct", new HashSet<>(values).size());
        return out;
    }

    private static double percentile(List<Double> sorted, double q) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        double position = (sorted.size() - 1) * q;
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sorted.get(lower);
        }
        double fraction = position - lower;
        return sorted.get(lower) * (1 - fraction) + sorted.get(upper) * fraction;
    }

    private static boolean allInRange(Iterable<Double> values) {
        for (double value : values) {
            if (!Double.isFinite(value) || value < 0.05 - 1e-9 || value > 1.0 + 1e-9) {
                return false;
            }
        }
        return true;
    }

    private static double mean(List<Double> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.size();
    }

    private static double pearson(List<Double> xs, List<Double> ys) {
        int n = Math.min(xs.size(), ys.size());
        if (n < 2) {
            return 0.0;
        }
        double mx = 0.0;
        double my = 0.0;
        for (int i = 0; i < n; i++) {
            mx += xs.get(i);
            my += ys.get(i);
        }
        mx /= n;
        my /= n;
        double cov = 0.0;
        double vx = 0.0;
        double vy = 0.0;
        for (int i = 0; i < n; i++) {
            double dx = xs.get(i) - mx;
            double dy = ys.get(i) - my;
            cov += dx * dy;
            vx += dx * dx;
            vy += dy * dy;
        }
        if (vx <= 1e-12 || vy <= 1e-12) {
            return 0.0;
        }
        return cov / Math.sqrt(vx * vy);
    }

    private static double accuracy(JsonObject stats) {
        if (stats == null) {
            return 0.0;
        }
        int answered = intOf(stats, "answeredTotal");
        if (answered <= 0) {
            return -1.0;
        }
        return round((double) intOf(stats, "correctTotal") / answered, 4);
    }

    private static Integer daysSince(JsonObject stats, long now) {
        if (stats == null || !stats.has("fsrsLastReviewAt") || stats.get("fsrsLastReviewAt").isJsonNull()) {
            return null;
        }
        return (int) ((now - stats.get("fsrsLastReviewAt").getAsLong()) / DAY);
    }

    /** 平均单次耗时（秒）：优先由累计耗时 / 次数推导，旧快照回退 avgTimePerVisit。 */
    private static double avgTimeOf(JsonObject stats) {
        if (stats == null) {
            return -1.0;
        }
        int visits = intOf(stats, "visitCount");
        if (visits > 0) {
            return (double) intOf(stats, "totalTimeSpent") / visits;
        }
        return doubleOf(stats, "avgTimePerVisit", -1);
    }

    private static String groupLabel(String key) {
        if (key == null || key.length() < 3) {
            return key;
        }
        if (key.startsWith("c:")) {
            return "语义簇 #" + key.substring(2);
        }
        return key.substring(2);
    }

    private static double unitHash(String id, int salt) {
        long hash = 1125899906842597L;
        for (int i = 0; i < id.length(); i++) {
            hash = 31 * hash + id.charAt(i);
        }
        hash = hash * 31 + salt;
        hash ^= (hash >>> 33);
        hash *= 0xff51afd7ed558ccdL;
        hash ^= (hash >>> 33);
        return (hash >>> 11) / (double) (1L << 53);
    }

    private static double clamp(double value, double min, double max) {
        return Math.min(max, Math.max(min, value));
    }

    private static int intOf(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull()
                    ? object.get(key).getAsInt() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static double doubleOf(JsonObject object, String key, double fallback) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull()
                    ? object.get(key).getAsDouble() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String str(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull()
                    ? object.get(key).getAsString() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }

    private static JsonObject obj() {
        return new JsonObject();
    }

    private static JsonArray arr() {
        return new JsonArray();
    }

    private static void put(JsonObject object, String key, Object value) {
        if (value == null) {
            object.add(key, JsonNull.INSTANCE);
        } else if (value instanceof Number) {
            object.addProperty(key, (Number) value);
        } else if (value instanceof Boolean) {
            object.addProperty(key, (Boolean) value);
        } else if (value instanceof JsonElement) {
            object.add(key, (JsonElement) value);
        } else {
            object.addProperty(key, String.valueOf(value));
        }
    }

    private static JsonObject check(String name, boolean pass, String detail) {
        JsonObject out = obj();
        put(out, "name", name);
        put(out, "pass", pass);
        put(out, "detail", detail);
        return out;
    }

    private static File workDir() {
        File cwd = new File("").getAbsoluteFile();
        File appDir = "app".equals(cwd.getName()) ? cwd : new File(cwd, "app");
        return new File(appDir, "build/weight-analysis");
    }

    /** 一道题的真机元数据 + 模拟学习参数。 */
    private static final class Question {
        final String id;
        final String chapter;
        final String category;
        final int clusterId;
        final String groupKey;
        double ability;
        int baseSeconds;

        Question(String id, String chapter, String category, int clusterId) {
            this.id = id;
            this.chapter = chapter;
            this.category = category;
            this.clusterId = clusterId;
            this.groupKey = QuestionGrouping.keyOf(clusterId, category, chapter);
        }
    }
}
