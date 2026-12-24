package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class QuestionNormalizerTest {
    @Test
    public void goldenVectors_matchBackendContentHashes() {
        assertEquals("85eee9145a5d", idOf(
                "  What\n is   JAVA? ", "SINGLE",
                Arrays.asList("B. Byte", "A. Alpha", "C. 🚀 Rocket"), "a"));
        assertEquals("4af864a989e7", idOf(
                "Java  支持哪些\u3000平台?", "多选",
                Arrays.asList("B. 视窗", "A、安卓", "C: 🍎 苹果"),
                "C,A,C,B"));
        assertEquals("bf21c8e98d90", idOf(
                " Earth   is round. ", "判断", Collections.emptyList(), "正确"));
    }

    @Test
    public void equivalentContent_hasStableId() {
        String expected = idOf("What is Java?", "single",
                Arrays.asList("A. Alpha", "B. Byte", "C. 🚀 Rocket"), "A");
        assertEquals(expected, idOf("  WHAT\nIS   java?  ", "单选",
                Arrays.asList("c: 🚀   ROCKET", "A、ALPHA", "b. byte"), " a "));

        String multi = idOf("Java 支持哪些平台?", "multiple",
                Arrays.asList("安卓", "视窗", "🍎 苹果"), "A,B,C");
        assertEquals(multi, idOf(" java  支持哪些平台? ", "多选",
                Arrays.asList("C. 🍎 苹果", "A. 安卓", "B. 视窗"), " c, A, b "));

        String categoryA = idOfItem("分类甲");
        String categoryB = idOfItem("分类乙");
        assertEquals(categoryA, categoryB);
    }

    @Test
    public void normalization_supportsUnicodeWhitespaceWithoutJvmOnlyFlags() {
        List<String> options = Arrays.asList("A. 答案一", "B. 答案二");
        assertEquals(idOf("Android 导入 测试", "single", options, "A"),
                idOf(" \u00A0Android\u0085导入\u3000测试 \u00A0", "single", options, "A"));
    }

    @Test
    public void semanticChanges_changeId() {
        String base = idOf("What is Java?", "single",
                Arrays.asList("Alpha", "Byte"), "A");
        assertNotEquals(base, idOf("What is Kotlin?", "single",
                Arrays.asList("Alpha", "Byte"), "A"));
        assertNotEquals(base, idOf("What is Java?", "multiple",
                Arrays.asList("Alpha", "Byte"), "A"));
        assertNotEquals(base, idOf("What is Java?", "single",
                Arrays.asList("Alpha", "Byte"), "B"));
        assertNotEquals(base, idOf("What is Java?", "single",
                Arrays.asList("Alpha", "Changed"), "A"));
    }

    @Test
    public void answerMatchKey_isCaseInsensitiveAndTrimmed() {
        assertEquals("A", QuestionNormalizer.normalizeAnswerKey(" a "));
        assertEquals("A,C", QuestionNormalizer.normalizeAnswerKey("a,c"));
        assertEquals("", QuestionNormalizer.normalizeAnswerKey(null));
    }

    @Test
    public void bankFingerprint_isStableAndContentSensitive() {
        QuestionNormalizer.NormalizedItem first = QuestionNormalizer.buildNormalizedItem(
                "What is Java?", Arrays.asList("Alpha", "Byte"), "A", "基础");
        QuestionNormalizer.NormalizedItem second = QuestionNormalizer.buildNormalizedItem(
                "Earth is round", Collections.emptyList(), true, "基础");

        String fingerprint = QuestionNormalizer.computeFingerprint(Arrays.asList(first, second));
        assertEquals(64, fingerprint.length());
        assertEquals(fingerprint, QuestionNormalizer.computeFingerprint(Arrays.asList(second, first)));
        assertNotEquals(fingerprint, QuestionNormalizer.computeFingerprint(
                Collections.singletonList(first)));
    }

    @Test
    public void stableId_acceptsEightMixedAlphanumericAndRejectsOthers() {
        assertEquals("Ab12Cd34", QuestionNormalizer.normalizeStableId("  Ab12Cd34 "));
        assertEquals("0123456a", QuestionNormalizer.normalizeStableId("0123456a"));
        assertNull(QuestionNormalizer.normalizeStableId(null));
        assertNull(QuestionNormalizer.normalizeStableId(""));
        assertNull(QuestionNormalizer.normalizeStableId("abc"));
        assertNull(QuestionNormalizer.normalizeStableId("q-1_A.bc"));
        assertNull(QuestionNormalizer.normalizeStableId("a/bcdefg"));
        assertNull(QuestionNormalizer.normalizeStableId("题目一题目一题目一题目"));
        assertNull(QuestionNormalizer.normalizeStableId(repeat('a', 9)));
        // 旧 12 位 ID 不再接受
        assertNull(QuestionNormalizer.normalizeStableId("Ab12Cd34Ef56"));
        assertNull(QuestionNormalizer.normalizeStableId("0123456789ab"));
        // 8 位字母数字即可，纯字母或纯数字同样合法
        assertEquals("AbCdEfGh", QuestionNormalizer.normalizeStableId("AbCdEfGh"));
        assertEquals("01234567", QuestionNormalizer.normalizeStableId("01234567"));
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static String idOfItem(String category) {
        QuestionNormalizer.NormalizedItem item = QuestionNormalizer.buildNormalizedItem(
                "What is Java?", Arrays.asList("Alpha", "Byte"), "A", category);
        return idOf(item.content, item.type, item.options, item.answer);
    }

    private static String idOf(String content, String type, List<String> options, Object answer) {
        QuestionNormalizer.NormalizedForId normalized = QuestionNormalizer.normalizeForId(
                content, type, options, answer);
        return QuestionNormalizer.generateContentHash(
                normalized.questionText, normalized.options, normalized.type, normalized.answer);
    }
}
