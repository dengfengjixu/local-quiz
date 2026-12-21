package app.quiz.quiz;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 选项乱序与「展示字母 ↔ 题库原始字母」映射（纯逻辑，无 Android / 数据库依赖）。
 *
 * 同一题在渲染、判色、提交还原时必须复用同一份排列，否则展示与判分坐标系会错位；
 * 调用方负责按题目 ID 缓存实例。
 */
public final class OptionOrder {

    /** 展示选项：label=展示字母，text=去掉序号前缀的正文 */
    public static final class Item {
        public final String label;
        public final String text;

        public Item(String label, String text) {
            this.label = label;
            this.text = text == null ? "" : text;
        }
    }

    private final List<Item> items;
    private final Map<String, String> displayToOriginal;
    private final Map<String, String> originalToDisplay;

    private OptionOrder(List<Item> items, Map<String, String> displayToOriginal,
            Map<String, String> originalToDisplay) {
        this.items = items;
        this.displayToOriginal = displayToOriginal;
        this.originalToDisplay = originalToDisplay;
    }

    /** 判断题固定「正确 / 错误」，不做乱序。 */
    public static OptionOrder judge(String trueText, String falseText) {
        List<Item> items = new ArrayList<>(2);
        items.add(new Item("A", trueText));
        items.add(new Item("B", falseText));
        Map<String, String> identity = new HashMap<>(4);
        identity.put("A", "A");
        identity.put("B", "B");
        return new OptionOrder(items, identity, new HashMap<>(identity));
    }

    /** 非判断题型：Fisher-Yates 打乱原始选项，展示字母按乱序后的位置重新编号。 */
    public static OptionOrder shuffled(List<String> rawOptions, Random rng) {
        int n = rawOptions == null ? 0 : rawOptions.size();
        List<Integer> order = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        Collections.shuffle(order, rng);

        List<Item> items = new ArrayList<>(n);
        Map<String, String> d2o = new HashMap<>(n * 2);
        Map<String, String> o2d = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            String displayLetter = String.valueOf((char) ('A' + i));
            String originalLetter = String.valueOf((char) ('A' + order.get(i)));
            items.add(new Item(displayLetter, stripOptionPrefix(rawOptions.get(order.get(i)))));
            d2o.put(displayLetter, originalLetter);
            o2d.put(originalLetter, displayLetter);
        }
        return new OptionOrder(items, d2o, o2d);
    }

    public List<Item> items() {
        return items;
    }

    public int size() {
        return items.size();
    }

    /** 展示字母答案 → 题库原始字母答案（multiple 逐个映射后重排序）。 */
    public String toOriginalAnswer(String type, String displayAnswer) {
        if (displayAnswer == null || displayAnswer.isEmpty()) {
            return displayAnswer;
        }
        if ("multiple".equals(type)) {
            List<String> orig = new ArrayList<>();
            for (String p : splitMulti(displayAnswer)) {
                orig.add(displayToOriginal.getOrDefault(p, p));
            }
            Collections.sort(orig);
            return String.join(",", orig);
        }
        return displayToOriginal.getOrDefault(displayAnswer, displayAnswer);
    }

    /** 判断某个展示选项是否为正确答案（expected 为题库原始坐标系）。 */
    public boolean isCorrectOption(String type, String expected, String displayLabel) {
        if (expected == null || expected.isEmpty() || displayLabel == null) {
            return false;
        }
        String value = displayToOriginal.getOrDefault(displayLabel, displayLabel);
        if ("judge".equals(type)) {
            String expectedValue = "true".equalsIgnoreCase(expected.trim()) ? "A" : "B";
            return value.equals(expectedValue);
        }
        if ("multiple".equals(type)) {
            return parseMultipleLetters(expected).contains(value.toUpperCase(Locale.ROOT));
        }
        return value.equalsIgnoreCase(expected.trim());
    }

    /** 把 expected 映射到乱序后的展示字母并渲染为「X. 正文」。 */
    public String formatAnswer(String type, String expected) {
        String raw = expected == null ? "" : expected;
        if ("judge".equals(type)) {
            boolean isTrue = "true".equalsIgnoreCase(raw.trim());
            return items.isEmpty() ? raw : (isTrue ? items.get(0).text : items.get(1).text);
        }
        if ("multiple".equals(type)) {
            List<String> letters = parseMultipleLetters(raw);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < letters.size(); i++) {
                if (i > 0) {
                    sb.append("；");
                }
                sb.append(displayOptionText(letters.get(i)));
            }
            return sb.length() > 0 ? sb.toString() : "-";
        }
        return displayOptionText(raw.trim());
    }

    /** 原始字母 → 展示字母 → 展示位文本（"C. xxx"）。 */
    private String displayOptionText(String originalLetter) {
        if (originalLetter == null || originalLetter.isEmpty()) {
            return "-";
        }
        String displayLetter = originalToDisplay.getOrDefault(
                originalLetter.toUpperCase(Locale.ROOT), originalLetter.toUpperCase(Locale.ROOT));
        int idx = displayLetter.charAt(0) - 'A';
        if (idx < 0 || idx >= items.size()) {
            return displayLetter;
        }
        return displayLetter + ". " + items.get(idx).text;
    }

    /** 多选字母解析：连续字母 "ABD" → [A,B,D]；逗号分隔 → 分段。 */
    public static List<String> parseMultipleLetters(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        String compact = raw.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (compact.matches("[A-Z]{2,}")) {
            for (char c : compact.toCharArray()) {
                out.add(String.valueOf(c));
            }
        } else {
            for (String p : raw.split(",")) {
                String t = p.trim().toUpperCase(Locale.ROOT);
                if (!t.isEmpty()) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    /** 多选答案拆分（逗号分隔，保序）。 */
    public static List<String> splitMulti(String value) {
        List<String> out = new ArrayList<>();
        if (value != null && !value.isEmpty()) {
            for (String p : value.split(",")) {
                if (!p.isEmpty()) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    private static String stripOptionPrefix(String s) {
        return s == null ? "" : s.replaceFirst("^[A-Z]\\.\\s*", "").trim();
    }
}
