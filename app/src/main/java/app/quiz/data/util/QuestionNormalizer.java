package app.quiz.data.util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 题目归一化与 ID 生成工具。
 * 与后台共用内容哈希规范，确保同一道题跨题库、跨端得到相同 ID。
 */
public final class QuestionNormalizer {

    private QuestionNormalizer() {
    }

    /** 与 TS stripOptionPrefix 一致：去除前导字母+分隔符前缀 */
    private static final Pattern OPTION_PREFIX_PATTERN = Pattern.compile("^[A-Za-z][.、)．\\]:：\\s\\-]+");

    /** Android 不支持 UNICODE_CHARACTER_CLASS；显式覆盖 Unicode White_Space 字符集。 */
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("[\\s\\p{Z}\\u0085]+");

    private static final List<String> JUDGE_TRUTHY = Collections.unmodifiableList(Arrays.asList(
            "正确", "true", "t", "1", "yes", "对", "是"));

    /** 题型别名表（与 TS TYPE_ALIAS_MAP 对齐） */
    private static final java.util.Map<String, String> TYPE_ALIAS_MAP;

    static {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("单选", "single");
        m.put("single", "single");
        m.put("多选", "multiple");
        m.put("multiple", "multiple");
        m.put("multi", "multiple");
        m.put("不定项", "multiple");
        m.put("判断", "judge");
        m.put("judge", "judge");
        m.put("boolean", "judge");
        m.put("对错", "judge");
        m.put("是非", "judge");
        TYPE_ALIAS_MAP = Collections.unmodifiableMap(m);
    }

    /**
     * 题目固定 ID：固定 12 位，英文字母与数字混合（至少各 1 位）。
     * 题库制作工具生成时使用 58 字符表（去掉易混的 0 / O / I / l）；
     * 导入端字符表保持宽松，允许外部题库包自带 ID。
     */
    public static final Pattern QUESTION_ID_PATTERN =
            Pattern.compile("(?=.*[A-Za-z])(?=.*[0-9])[A-Za-z0-9]{12}");

    /** 校验并归一化题库源文件自带的题目 ID；不合法返回 null（调用方回退内容哈希）。 */
    public static String normalizeStableId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim();
        return QUESTION_ID_PATTERN.matcher(id).matches() ? id : null;
    }

    // ===== 公共归一化方法 =====

    public static String stripOptionPrefix(String s) {
        if (s == null)
            return "";
        Matcher m = OPTION_PREFIX_PATTERN.matcher(s);
        return m.replaceFirst("").trim();
    }

    public static String normalizeWhitespace(String s) {
        if (s == null)
            return "";
        return WHITESPACE_PATTERN.matcher(s).replaceAll(" ").trim();
    }

    public static List<String> normalizeOptions(List<?> raw) {
        if (raw == null)
            return Collections.emptyList();
        List<String> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            String s = stripOptionPrefix(String.valueOf(o == null ? "" : o).trim());
            if (!s.isEmpty())
                out.add(s);
        }
        return out;
    }

    /** 多选答案归一化：去重 + 排序，逗号分隔 */
    public static String normalizeMultiAnswer(Object answer) {
        List<String> arr;
        if (answer instanceof List) {
            arr = new ArrayList<>(((List<?>) answer).size());
            for (Object o : (List<?>) answer)
                arr.add(String.valueOf(o).trim());
        } else {
            String s = String.valueOf(answer == null ? "" : answer);
            String[] parts = s.split(",");
            arr = new ArrayList<>(parts.length);
            for (String p : parts)
                arr.add(p.trim());
        }
        Set<String> set = new LinkedHashSet<>();
        for (String s : arr)
            if (!s.isEmpty())
                set.add(s);
        List<String> sorted = new ArrayList<>(set);
        Collections.sort(sorted);
        return String.join(",", sorted);
    }

    /** 判答比较键：去首尾空白并统一大写，避免题库答案与提交答案大小写不一致导致误判。 */
    public static String normalizeAnswerKey(String answer) {
        return answer == null ? "" : answer.trim().toUpperCase(Locale.ROOT);
    }

    public static boolean parseJudgeAnswer(Object answer) {
        if (answer instanceof Boolean)
            return (Boolean) answer;
        String s = String.valueOf(answer == null ? "" : answer).trim().toLowerCase(Locale.ROOT);
        return JUDGE_TRUTHY.contains(s);
    }

    public static String cleanType(Object rawType) {
        if (rawType == null)
            return "";
        String key = String.valueOf(rawType).trim().toLowerCase(Locale.ROOT);
        String t = TYPE_ALIAS_MAP.get(key);
        return t == null ? "" : t;
    }

    /**
     * 归一化题目字段（用于 ID 生成）。后台必须使用同一规范：
     * - questionText: 去序号前缀、归一化空白、Locale.ROOT 小写
     * - options: 同样归一化后按 UTF-16 code unit 自然顺序排序（Java String.compareTo）
     * - answer: judge→true/false；multiple→去重、自然排序、逗号连接后小写；single→小写
     *
     * 禁止使用 localeCompare、拼音排序或 CASE_INSENSITIVE_ORDER，否则跨端 ID 可能不同。
     */
    public static NormalizedForId normalizeForId(String content, String type, List<String> options, Object answer) {
        String questionText = normalizeWhitespace(stripOptionPrefix(content == null ? "" : content))
                .toLowerCase(Locale.ROOT);
        List<String> opts = new ArrayList<>();
        for (String o : options == null ? Collections.<String>emptyList() : options) {
            String s = stripOptionPrefix(normalizeWhitespace(o)).toLowerCase(Locale.ROOT);
            if (!s.isEmpty())
                opts.add(s);
        }
        Collections.sort(opts);

        String cleanedType = cleanType(type == null ? "" : type);
        String effectiveType = cleanedType.isEmpty() ? (type == null ? "" : type) : cleanedType;
        String normalizedAnswer = normalizeAnswerForId(effectiveType, answer);

        return new NormalizedForId(questionText, opts, cleanedType, normalizedAnswer);
    }

    private static String normalizeAnswerForId(String type, Object rawAnswer) {
        String answer;
        if (rawAnswer == null) {
            answer = "";
        } else if (rawAnswer instanceof Boolean) {
            answer = ((Boolean) rawAnswer) ? "true" : "false";
        } else {
            answer = String.valueOf(rawAnswer);
        }
        String t = cleanType(type);
        if ("judge".equals(t))
            return parseJudgeAnswer(answer) ? "true" : "false";
        if ("multiple".equals(t))
            return normalizeMultiAnswer(answer).toLowerCase(Locale.ROOT);
        return answer.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 生成题目内容哈希：SHA-256([type, questionText, answer, ...options]) 前 12 位小写 hex。
     * 不包含 bankId 或 category；每段使用 UTF-8 字节，并以 4 字节小端序长度作为前缀。
     *
     * 该值只用于导入去重（content_hash），不再直接充当题目主键：
     * 题库源文件可用自带 id 保持标识稳定，改题不改变 id。
     */
    public static String generateContentHash(String questionText, List<String> options, String type,
            String answer) {
        List<String> parts = new ArrayList<>();
        parts.add(type == null ? "" : type);
        parts.add(questionText == null ? "" : questionText);
        parts.add(answer == null ? "" : answer);
        if (options != null)
            parts.addAll(options);

        // 计算总长度
        byte[][] byteParts = new byte[parts.size()][];
        int totalLen = 0;
        for (int i = 0; i < parts.size(); i++) {
            byte[] b = parts.get(i).getBytes(StandardCharsets.UTF_8);
            byteParts[i] = b;
            totalLen += 4 + b.length;
        }

        ByteBuffer buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN);
        for (byte[] b : byteParts) {
            buf.putInt(b.length);
            buf.put(b);
        }

        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(buf.array());
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /**
     * 题库内容指纹：SHA-256(排序后的 content|options|answer|type 拼接)。
     * 与 TS computeFingerprintFromNormalized 一致。
     */
    public static String computeFingerprint(List<NormalizedItem> items) {
        List<String> parts = new ArrayList<>(items.size());
        for (NormalizedItem q : items) {
            List<String> opts = new ArrayList<>();
            for (String o : q.options) {
                opts.add(o.trim().toLowerCase(Locale.ROOT));
            }
            Collections.sort(opts);
            String optsStr = String.join(",", opts);
            String answerStr = String.valueOf(q.answer == null ? "" : q.answer).trim().toLowerCase(Locale.ROOT);
            String contentStr = q.content.trim().toLowerCase(Locale.ROOT);
            parts.add(contentStr + "|" + optsStr + "|" + answerStr + "|" + q.type);
        }
        Collections.sort(parts);
        String joined = String.join("||", parts);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(joined.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash)
                sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    // ===== 辅助数据类 =====

    public static final class NormalizedForId {
        public final String questionText;
        public final List<String> options;
        public final String type;
        public final String answer;

        public NormalizedForId(String questionText, List<String> options, String type, String answer) {
            this.questionText = questionText;
            this.options = options;
            this.type = type;
            this.answer = answer;
        }
    }

    /** 用于指纹计算的归一化题目（与 TS buildNormalizedItem 输出对齐） */
    public static final class NormalizedItem {
        public final String content;
        public final List<String> options;
        public final Object answer; // judge: Boolean; multiple/single: String
        public final String type;
        public final String category;

        public NormalizedItem(String content, List<String> options, Object answer, String type, String category) {
            this.content = content;
            this.options = options;
            this.answer = answer;
            this.type = type;
            this.category = category;
        }
    }

    /**
     * 归一化单条题目数据（与 TS buildNormalizedItem 一致）。
     * 
     * @return 归一化结果，若无效返回 null
     */
    public static NormalizedItem buildNormalizedItem(String content, List<?> options, Object answer, String category) {
        if (content == null || content.trim().isEmpty())
            return null;
        String trimmedContent = content.trim();
        List<String> normalizedOptions = normalizeOptions(options);
        String trimmedCategory = category == null ? "" : category.trim();

        String type;
        Object normalizedAnswer;

        if (answer instanceof Boolean) {
            type = "judge";
            normalizedAnswer = answer;
        } else if (answer instanceof List) {
            type = "multiple";
            String multi = normalizeMultiAnswer(answer);
            if (multi.isEmpty())
                return null;
            if (normalizedOptions.isEmpty())
                return null;
            normalizedAnswer = multi;
        } else {
            type = "single";
            String ans = String.valueOf(answer == null ? "" : answer).trim();
            if (ans.isEmpty())
                return null;
            if (normalizedOptions.isEmpty())
                return null;
            normalizedAnswer = ans;
        }

        return new NormalizedItem(trimmedContent, normalizedOptions, normalizedAnswer, type, trimmedCategory);
    }
}
