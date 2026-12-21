package app.quiz.data.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单题库进度备份文件（明文 JSON，纯 JVM 可单测）。
 *
 * 题库标识、导出信息、AI 校准参数与逐题进度合并到一个 JSON 对象，字段统一使用
 * 小写加下划线并拆分「当前连错次数」与「错题本标记」：
 *
 * <pre>
 * {
 *   "version": 1,
 *   "exported_at": 1730000000000,
 *   "app_version": "1.0.0",
 *   "bank": { "uuid": "…", "bank_id": "…", "name": "…" },
 *   "ai": { "a": 1.0, "b": 0.0, "samples": 42, "w": [ … ], "groups": { … } },
 *   "questions": [ {
 *     "question_id": "…",
 *     "stats_json": { … },
 *     "sequential_done": true,
 *     "weighted_done": true,
 *     "wrong_streak": 2,
 *     "in_wrong_book": true
 *   } ]
 * }
 * </pre>
 *
 * - 题目数量由 `questions` 长度推导；
 * - 逐题只写非默认字段（`sequential_done` / `weighted_done` / `wrong_streak` /
 *   `in_wrong_book` / `stats_json`）；
 * - `wrong_streak` 是当前连续答错次数，`in_wrong_book` 是错题本成员标记，两者独立；
 * - 只包含已作答题目，不包含答题会话。
 */
public final class ProgressBackup {

    /** 当前备份格式版本；仅接受该版本，字段为全小写下划线风格。 */
    public static final int VERSION = 1;

    private ProgressBackup() {
    }

    /** 单道已做题目的进度。 */
    public static final class Question {
        /** 题目 ID（对应 questions.id） */
        public String questionId;
        /** 单题统计 + FSRS 状态 + 当前权重；可为空 */
        public JsonObject statsJson;
        public boolean sequentialDone;
        public boolean weightedDone;
        /** 当前连续答错次数 */
        public int wrongStreak;
        /** 是否在错题本中 */
        public boolean inWrongBook;
    }

    /** 端侧 AI 校准参数。 */
    public static final class Ai {
        public final double a;
        public final double b;
        public final int samples;
        /** 9 维个性化特征权重；旧备份或未学习时为 null */
        public final double[] weights;
        /** 一类题分组偏置；旧备份或未学习时为 null */
        public final Map<String, Double> groups;

        public Ai(double a, double b, int samples) {
            this(a, b, samples, null, null);
        }

        public Ai(double a, double b, int samples, double[] weights,
                Map<String, Double> groups) {
            this.a = a;
            this.b = b;
            this.samples = samples;
            this.weights = weights;
            this.groups = groups;
        }
    }

    /** 解析后的备份：题库标识 + 导出信息 + 逐题进度。 */
    public static final class Backup {
        public String uuid;
        public String bankId;
        public String name;
        public String appVersion;
        public long exportedAt;
        public Ai ai;
        public List<Question> questions;
    }

    /**
     * 构建备份 JSON 文本。
     * uuid 必须非空（题库具备 uuid 后才有意义），其余元数据为空时整块省略。
     */
    public static String build(String uuid, String bankId, String name, long exportedAt,
            String appVersion, Double calibrationA, Double calibrationB, Integer samples,
            List<Question> questions) {
        return build(uuid, bankId, name, exportedAt, appVersion, calibrationA, calibrationB,
                samples, null, null, questions);
    }

    /** 带个性化参数的完整版本：weights 为 9 维特征权重，groups 为分组偏置。 */
    public static String build(String uuid, String bankId, String name, long exportedAt,
            String appVersion, Double calibrationA, Double calibrationB, Integer samples,
            double[] weights, Map<String, Double> groups, List<Question> questions) {
        String normalizedUuid = BankUuids.normalize(uuid);
        if (normalizedUuid == null) {
            throw new IllegalArgumentException("题库缺少 uuid，无法备份");
        }
        JsonObject out = new JsonObject();
        out.addProperty("version", VERSION);
        out.addProperty("exported_at", exportedAt);
        if (appVersion != null && !appVersion.trim().isEmpty()) {
            out.addProperty("app_version", appVersion.trim());
        }

        JsonObject bank = new JsonObject();
        bank.addProperty("uuid", normalizedUuid);
        if (bankId != null && !bankId.trim().isEmpty()) {
            bank.addProperty("bank_id", bankId.trim());
        }
        if (name != null && !name.trim().isEmpty()) {
            bank.addProperty("name", name.trim());
        }
        out.add("bank", bank);

        if (calibrationA != null && calibrationB != null && samples != null) {
            JsonObject ai = new JsonObject();
            ai.addProperty("a", calibrationA);
            ai.addProperty("b", calibrationB);
            ai.addProperty("samples", samples);
            if (weights != null && weights.length > 0) {
                JsonArray weightArray = new JsonArray();
                for (double value : weights) {
                    weightArray.add(value);
                }
                ai.add("w", weightArray);
            }
            if (groups != null && !groups.isEmpty()) {
                JsonObject groupObject = new JsonObject();
                for (Map.Entry<String, Double> entry : groups.entrySet()) {
                    groupObject.addProperty(entry.getKey(), entry.getValue());
                }
                ai.add("groups", groupObject);
            }
            out.add("ai", ai);
        }

        JsonArray array = new JsonArray();
        if (questions != null) {
            for (Question question : questions) {
                if (question == null || BankUuids.normalize(question.questionId) == null) {
                    continue;
                }
                JsonObject item = new JsonObject();
                item.addProperty("question_id", question.questionId.trim());
                if (question.statsJson != null && !question.statsJson.isEmpty()) {
                    item.add("stats_json", question.statsJson);
                }
                if (question.sequentialDone) {
                    item.addProperty("sequential_done", true);
                }
                if (question.weightedDone) {
                    item.addProperty("weighted_done", true);
                }
                if (question.wrongStreak > 0) {
                    item.addProperty("wrong_streak", question.wrongStreak);
                }
                if (question.inWrongBook || question.wrongStreak > 0) {
                    item.addProperty("in_wrong_book", true);
                }
                array.add(item);
            }
        }
        out.add("questions", array);
        return out.toString();
    }

    /** 解析并校验备份 JSON；版本不符、缺题库 uuid 或无题目数据时直接拒绝。 */
    public static Backup parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("备份内容为空");
        }
        JsonObject obj;
        try {
            JsonElement element = JsonParser.parseString(json);
            if (element == null || !element.isJsonObject()) {
                throw new IllegalArgumentException("备份内容不是 JSON 对象");
            }
            obj = element.getAsJsonObject();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("备份数据已损坏", e);
        }

        Integer version = readInt(obj, "version");
        if (version == null || version != VERSION) {
            throw new IllegalArgumentException("仅支持 version=" + VERSION + " 的进度备份");
        }

        JsonElement bankElement = obj.get("bank");
        if (bankElement == null || !bankElement.isJsonObject()) {
            throw new IllegalArgumentException("备份缺少题库标识");
        }
        JsonObject bankObj = bankElement.getAsJsonObject();
        String uuid = readString(bankObj, "uuid");
        if (uuid == null) {
            throw new IllegalArgumentException("备份题库缺少 uuid");
        }

        JsonElement questionsElement = obj.get("questions");
        if (questionsElement == null || !questionsElement.isJsonArray()) {
            throw new IllegalArgumentException("备份缺少逐题进度");
        }
        List<Question> questions = new ArrayList<>();
        for (JsonElement item : questionsElement.getAsJsonArray()) {
            Question question = parseQuestion(item);
            if (question != null) {
                questions.add(question);
            }
        }
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("备份中没有有效的题目进度");
        }

        Backup backup = new Backup();
        backup.uuid = uuid;
        backup.bankId = readString(bankObj, "bank_id");
        backup.name = readString(bankObj, "name");
        backup.appVersion = readString(obj, "app_version");
        Long exportedAt = readLong(obj, "exported_at");
        backup.exportedAt = exportedAt == null ? 0L : exportedAt;
        backup.ai = readAi(obj.get("ai"));
        backup.questions = questions;
        return backup;
    }

    /** 逐题解析：question_id 缺失或 stats_json 不是对象时跳过该条，不拖垮整份备份。 */
    private static Question parseQuestion(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();
        String questionId = readString(obj, "question_id");
        if (questionId == null) {
            return null;
        }
        Question question = new Question();
        question.questionId = questionId;
        JsonElement stats = obj.get("stats_json");
        if (stats != null && stats.isJsonObject()) {
            question.statsJson = stats.getAsJsonObject();
        }
        question.sequentialDone = readBoolean(obj, "sequential_done");
        question.weightedDone = readBoolean(obj, "weighted_done");
        Integer wrongStreak = readInt(obj, "wrong_streak");
        question.wrongStreak = wrongStreak == null ? 0 : Math.max(0, wrongStreak);
        question.inWrongBook = readBoolean(obj, "in_wrong_book") || question.wrongStreak > 0;
        return question;
    }

    private static Ai readAi(JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject obj = element.getAsJsonObject();
        JsonElement a = obj.get("a");
        JsonElement b = obj.get("b");
        JsonElement samples = obj.get("samples");
        if (a == null || b == null || samples == null
                || !a.isJsonPrimitive() || !b.isJsonPrimitive() || !samples.isJsonPrimitive()) {
            return null;
        }
        try {
            double av = a.getAsDouble();
            double bv = b.getAsDouble();
            int count = samples.getAsInt();
            if (!Double.isFinite(av) || !Double.isFinite(bv) || count < 0) {
                return null;
            }
            double[] weights = null;
            JsonElement weightElement = obj.get("w");
            if (weightElement != null && weightElement.isJsonArray()) {
                JsonArray array = weightElement.getAsJsonArray();
                weights = new double[array.size()];
                for (int i = 0; i < array.size(); i++) {
                    weights[i] = array.get(i).getAsDouble();
                }
            }
            Map<String, Double> groups = null;
            JsonElement groupElement = obj.get("groups");
            if (groupElement != null && groupElement.isJsonObject()) {
                groups = new LinkedHashMap<>();
                JsonObject groupObject = groupElement.getAsJsonObject();
                for (String key : groupObject.keySet()) {
                    groups.put(key, groupObject.get(key).getAsDouble());
                }
            }
            return new Ai(av, bv, count, weights, groups);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean readBoolean(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || !value.isJsonPrimitive()) {
            return false;
        }
        try {
            return value.getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Integer readInt(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || !value.isJsonPrimitive()) {
            return null;
        }
        try {
            return value.getAsInt();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 时间戳统一为 epoch 毫秒（13 位），必须按 long 解析，用 int 会溢出。 */
    private static Long readLong(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || !value.isJsonPrimitive()) {
            return null;
        }
        try {
            return value.getAsLong();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String readString(JsonObject obj, String key) {
        JsonElement value = obj.get(key);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return null;
        }
        String text = value.getAsString();
        if (text == null) {
            return null;
        }
        text = text.trim();
        return text.isEmpty() ? null : text;
    }
}
