package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.quiz.data.entity.QuestionEntity;

import org.junit.Test;

import java.util.Arrays;

/** 判答纯函数：三种题型的归一化与比较。 */
public class AnswerJudgeTest {

    private static QuestionEntity question(String type, String answer) {
        QuestionEntity q = new QuestionEntity();
        q.type = type;
        q.answer = answer;
        return q;
    }

    @Test
    public void singleChoice_matchesNormalizedLetter() {
        QuestionEntity q = question("single", " a ");
        assertTrue(AnswerJudge.judge(q, "A"));
        assertTrue(AnswerJudge.judge(q, " a "));
        assertFalse(AnswerJudge.judge(q, "B"));
        assertFalse(AnswerJudge.judge(q, ""));
    }

    @Test
    public void multipleChoice_acceptsCommaAndListAndIgnoresOrder() {
        QuestionEntity q = question("multiple", "[\"A\",\"C\"]");
        assertTrue(AnswerJudge.judge(q, "C,A"));
        assertTrue(AnswerJudge.judge(q, "A,C"));
        assertTrue(AnswerJudge.judge(q, Arrays.asList("C", "A")));
        assertFalse(AnswerJudge.judge(q, "A"));
        assertFalse(AnswerJudge.judge(q, "A,B"));
    }

    @Test
    public void judgeQuestion_acceptsBooleanAndPayloadString() {
        QuestionEntity q = question("judge", "true");
        assertTrue(AnswerJudge.judge(q, Boolean.TRUE));
        assertTrue(AnswerJudge.judge(q, "true"));
        assertFalse(AnswerJudge.judge(q, Boolean.FALSE));
        assertFalse(AnswerJudge.judge(q, "false"));
    }

    @Test
    public void deserializeAnswer_supportsLegacyCommaFallback() {
        assertEquals(Arrays.asList("B", "C", "D"),
                AnswerJudge.deserializeAnswer("B,C,D", "multiple"));
        assertEquals(Boolean.FALSE, AnswerJudge.deserializeAnswer("0", "judge"));
        assertEquals("A", AnswerJudge.deserializeAnswer("A", "single"));
    }

    @Test
    public void parseOptions_returnsEmptyForBrokenJson() {
        assertTrue(AnswerJudge.parseOptions(null).isEmpty());
        assertTrue(AnswerJudge.parseOptions("not-json").isEmpty());
        assertEquals(Arrays.asList("甲", "乙"),
                AnswerJudge.parseOptions("[\"甲\",\"乙\"]"));
    }
}
