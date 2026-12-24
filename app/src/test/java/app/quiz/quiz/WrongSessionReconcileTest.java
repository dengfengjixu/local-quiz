package app.quiz.quiz;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** 错题练习恢复旧会话前的集合对账规则：快照必须与当前错题集合一致才恢复。 */
public class WrongSessionReconcileTest {
    @Test
    public void sameSetDifferentOrder_canResume() {
        assertTrue(QuizViewModel.sameIdSet(
                Arrays.asList("A", "B", "C"), Arrays.asList("C", "A", "B")));
    }

    @Test
    public void addedWrongQuestion_mismatchAndRestart() {
        assertFalse(QuizViewModel.sameIdSet(
                Arrays.asList("A", "B", "C", "D"), Arrays.asList("A", "B", "C")));
    }

    @Test
    public void removedWrongQuestion_mismatchAndRestart() {
        assertFalse(QuizViewModel.sameIdSet(
                Arrays.asList("A", "B"), Arrays.asList("A", "B", "C")));
    }

    @Test
    public void emptySets_comparedByValue() {
        assertTrue(QuizViewModel.sameIdSet(
                Collections.emptyList(), Collections.emptyList()));
        assertFalse(QuizViewModel.sameIdSet(
                Collections.emptyList(), Collections.singletonList("A")));
    }
}
