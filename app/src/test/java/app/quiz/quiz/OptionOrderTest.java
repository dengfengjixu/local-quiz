package app.quiz.quiz;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;

/** 选项乱序与展示↔原始坐标映射。 */
public class OptionOrderTest {

    @Test
    public void shuffled_renumbersDisplayLettersAndKeepsText() {
        OptionOrder order = OptionOrder.shuffled(
                Arrays.asList("A. 甲", "B. 乙", "C. 丙"), new Random(7));

        assertEquals(3, order.size());
        assertEquals("A", order.items().get(0).label);
        assertEquals("B", order.items().get(1).label);
        assertEquals("C", order.items().get(2).label);
        // 选项正文去掉序号前缀
        assertTrue(order.items().get(0).text.equals("甲")
                || order.items().get(0).text.equals("乙")
                || order.items().get(0).text.equals("丙"));
    }

    @Test
    public void shuffled_mapsDisplayAnswerBackToOriginalCoordinates() {
        OptionOrder order = OptionOrder.shuffled(
                Arrays.asList("A. 甲", "B. 乙", "C. 丙"), new Random(11));

        String original = order.toOriginalAnswer("single", "A");
        assertTrue(Arrays.asList("A", "B", "C").contains(original));
        assertTrue(order.isCorrectOption("single", original, "A"));
        assertFalse(order.isCorrectOption("single", original, "B"));
    }

    @Test
    public void multipleAnswer_isMappedAndSorted() {
        OptionOrder order = OptionOrder.shuffled(
                Arrays.asList("A. 甲", "B. 乙", "C. 丙", "D. 丁"), new Random(3));

        String original = order.toOriginalAnswer("multiple", "C,A");
        assertEquals(2, original.split(",").length);
        assertEquals(original, sortedJoin(original.split(",")));
        assertTrue(order.isCorrectOption("multiple", original, "A"));
        assertTrue(order.isCorrectOption("multiple", original, "C"));
        assertFalse(order.isCorrectOption("multiple", original, "B"));
    }

    @Test
    public void judgeQuestion_usesFixedLabels() {
        OptionOrder order = OptionOrder.judge("正确", "错误");
        assertEquals("正确", order.formatAnswer("judge", "true"));
        assertEquals("错误", order.formatAnswer("judge", "false"));
        assertTrue(order.isCorrectOption("judge", "true", "A"));
        assertTrue(order.isCorrectOption("judge", "false", "B"));
        assertFalse(order.isCorrectOption("judge", "true", "B"));
    }

    @Test
    public void sameSeed_producesSameOrder() {
        OptionOrder a = OptionOrder.shuffled(Arrays.asList("1", "2", "3", "4"), new Random(42));
        OptionOrder b = OptionOrder.shuffled(Arrays.asList("1", "2", "3", "4"), new Random(42));
        for (int i = 0; i < a.size(); i++) {
            assertEquals(a.items().get(i).text, b.items().get(i).text);
        }
    }

    private static String sortedJoin(String[] values) {
        Arrays.sort(values);
        return String.join(",", values);
    }
}
