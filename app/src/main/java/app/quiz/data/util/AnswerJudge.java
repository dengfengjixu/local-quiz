package app.quiz.data.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import app.quiz.data.entity.QuestionEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 判答与答案归一化纯函数。
 *
 * 从 QuizRepository / QuizViewModel 中抽出，无 Android / 数据库依赖，可直接 JVM 单测。
 */
public final class AnswerJudge {

    private static final Logger LOG = Logger.getLogger("AnswerJudge");

    private AnswerJudge() {
    }

    /** 判答：把提交答案按题型归一化后与题库存储答案比较。 */
    public static boolean judge(QuestionEntity q, Object submittedAnswer) {
        if (q == null) {
            return false;
        }
        String type = q.type == null ? "single" : q.type;
        Object expected = deserializeAnswer(q.answer, type);
        Object normalizedSubmitted = normalizeSubmitted(submittedAnswer, type);
        return Objects.equals(expected, normalizedSubmitted);
    }

    /** 把提交答案归一化为与 {@link #deserializeAnswer} 同构的值。 */
    public static Object normalizeSubmitted(Object submittedAnswer, String type) {
        if (submittedAnswer == null) {
            return null;
        }
        if ("judge".equals(type)) {
            if (submittedAnswer instanceof Boolean) {
                return submittedAnswer;
            }
            String s = submittedAnswer.toString().trim();
            return Boolean.valueOf("true".equalsIgnoreCase(s));
        }
        if ("multiple".equals(type)) {
            TreeSet<String> out = new TreeSet<>();
            if (submittedAnswer instanceof String) {
                for (String p : ((String) submittedAnswer).split(",")) {
                    String t = QuestionNormalizer.normalizeAnswerKey(p);
                    if (!t.isEmpty()) {
                        out.add(t);
                    }
                }
            } else if (submittedAnswer instanceof List) {
                for (Object o : (List<?>) submittedAnswer) {
                    if (o == null) {
                        continue;
                    }
                    String t = QuestionNormalizer.normalizeAnswerKey(o.toString());
                    if (!t.isEmpty()) {
                        out.add(t);
                    }
                }
            } else if (submittedAnswer.getClass().isArray()) {
                Object[] arr = (Object[]) submittedAnswer;
                for (Object o : arr) {
                    if (o == null) {
                        continue;
                    }
                    String t = QuestionNormalizer.normalizeAnswerKey(o.toString());
                    if (!t.isEmpty()) {
                        out.add(t);
                    }
                }
            }
            return new ArrayList<>(out);
        }
        return QuestionNormalizer.normalizeAnswerKey(submittedAnswer.toString());
    }

    /** 把题库存储的 answer JSON 反序列化为业务对象（与 TS 行为一致）。 */
    public static Object deserializeAnswer(String answerJson, String type) {
        if (answerJson == null) {
            return null;
        }
        String trimmed = answerJson.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if ("judge".equals(type)) {
            if ("true".equalsIgnoreCase(trimmed) || "1".equals(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed) || "0".equals(trimmed)) {
                return Boolean.FALSE;
            }
            return Boolean.FALSE;
        }
        if ("multiple".equals(type)) {
            try {
                JsonElement el = JsonParser.parseString(trimmed);
                if (el.isJsonArray()) {
                    TreeSet<String> set = new TreeSet<>();
                    for (JsonElement e : el.getAsJsonArray()) {
                        if (e != null && !e.isJsonNull()) {
                            String t = QuestionNormalizer.normalizeAnswerKey(e.getAsString());
                            if (!t.isEmpty()) {
                                set.add(t);
                            }
                        }
                    }
                    return new ArrayList<>(set);
                }
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "解析多选答案失败，回退逗号分隔格式", e);
            }
            // 逗号分隔格式兜底（"B,C,D"），与 normalizeSubmitted 保持同构
            TreeSet<String> set = new TreeSet<>();
            for (String p : trimmed.split(",")) {
                String t = QuestionNormalizer.normalizeAnswerKey(p);
                if (!t.isEmpty()) {
                    set.add(t);
                }
            }
            return new ArrayList<>(set);
        }
        return QuestionNormalizer.normalizeAnswerKey(trimmed);
    }

    /** 把 options JSON 字符串解析为有序 List，失败返回空 List。 */
    public static List<String> parseOptions(String optionsJson) {
        List<String> out = new ArrayList<>();
        if (optionsJson == null || optionsJson.isEmpty()) {
            return out;
        }
        try {
            JsonElement el = JsonParser.parseString(optionsJson);
            if (el.isJsonArray()) {
                for (JsonElement e : el.getAsJsonArray()) {
                    if (e != null && !e.isJsonNull()) {
                        out.add(e.getAsString());
                    }
                }
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "解析题目选项失败", e);
            return new ArrayList<>();
        }
        return out;
    }
}
