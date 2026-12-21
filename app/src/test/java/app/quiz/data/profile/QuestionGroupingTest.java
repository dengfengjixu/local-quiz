package app.quiz.data.profile;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 题目分组口径单元测试：语义簇 → 分类 → 章节 → 未分组。 */
public class QuestionGroupingTest {

    @Test
    public void clusterIdWinsOverCategoryAndChapter() {
        assertEquals("c:7", QuestionGrouping.keyOf(7, "数学", "第一章"));
    }

    @Test
    public void unclusteredFallsBackToCategory() {
        assertEquals("k:数学", QuestionGrouping.keyOf(-1, "数学", "第一章"));
    }

    @Test
    public void blankCategoryFallsBackToChapter() {
        assertEquals("h:第一章", QuestionGrouping.keyOf(-1, "  ", " 第一章 "));
        assertEquals("h:第一章", QuestionGrouping.keyOf(-1, null, "第一章"));
    }

    @Test
    public void fullyBlankFallsBackToUngrouped() {
        assertEquals("k:未分组", QuestionGrouping.keyOf(-1, null, null));
        assertEquals("k:未分组", QuestionGrouping.keyOf(-1, "", ""));
    }
}
