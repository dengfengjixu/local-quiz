package app.quiz.data.util;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * SQL / FTS5 查询表达式注入防护单测。
 * 用户输入只能作为带引号的 FTS5 字面量出现在查询表达式中，且整体通过参数绑定执行。
 */
public class SqlInjectionGuardTest {

    private static final String[] PAYLOADS = {
            "' OR 1=1 --",
            "\" OR 1=1 --",
            "') ; DROP TABLE questions; --",
            "\"; DROP TABLE questions; --",
            "1' UNION SELECT * FROM questions --",
            "x%' OR '1'='1",
            "* OR NEAR(",
            "title:(a OR b)",
            "\" OR \"\"=\"\"",
            "'; DELETE FROM questions; --",
            "a\"b",
            "search_text:foo NOT bar",
            "^ - ( ) { } [ ] :",
            "abc\u0000def\u0007' OR 1=1 --",
            "% _ * ? [a-z]"
    };

    /** 校验表达式只由「引号包裹的短语 + 可选前缀通配符」与 AND 连接符组成。 */
    private static void assertSafeFtsExpression(String expression) {
        if (expression.isEmpty())
            return;
        String[] terms = expression.split(" AND ", -1);
        assertTrue("词元数量超限: " + terms.length, terms.length <= 32);
        for (String term : terms) {
            assertTrue("存在未加引号的 FTS5 语法片段: " + term,
                    term.matches("\"(?:[^\"]|\"\")+\"\\*?"));
            assertFalse("词元中包含未转义的连续控制字符: " + term,
                    term.indexOf('\0') >= 0 || term.indexOf('\u0007') >= 0);
        }
    }

    @Test
    public void ftsQuery_wrapsAllMaliciousInputAsQuotedLiterals() {
        for (String payload : PAYLOADS) {
            String expression = SearchTokenizer.toFtsQuery(payload);
            assertSafeFtsExpression(expression);
        }
    }

    @Test
    public void ftsQuery_doublesEmbeddedDoubleQuotes() {
        assertEquals("\"a\"\"b\"*", SearchTokenizer.toFtsQuery("a\"b"));
        assertEquals("\"x\"\"\"*", SearchTokenizer.toFtsQuery("x\""));
        assertSafeFtsExpression(SearchTokenizer.toFtsQuery("a\" OR 1=1 --"));
    }

    @Test
    public void ftsQuery_dropsControlCharactersAndPunctuationOnlyInput() {
        String expression = SearchTokenizer.toFtsQuery("abc\u0000def\u0007' OR 1=1 --");
        assertFalse(expression.contains("\u0000"));
        assertFalse(expression.contains("\u0007"));
        assertSafeFtsExpression(expression);
        assertEquals("", SearchTokenizer.toFtsQuery("% _ * ? [ ] ' ; --"));
    }

    @Test
    public void ftsQuery_limitsQueryAndTokenLength() {
        String singleLongToken = String.join("", Collections.nCopies(1000, "a"));
        String longTokenExpression = SearchTokenizer.toFtsQuery(singleLongToken);
        assertSafeFtsExpression(longTokenExpression);
        assertTrue(longTokenExpression.length() <= 64 + 3);

        String manyTerms = String.join("", Collections.nCopies(100, "数"));
        assertEquals(32, SearchTokenizer.toFtsQuery(manyTerms).split(" AND ").length);

        String longQuery = String.join(" ", Collections.nCopies(1000, "term"));
        assertSafeFtsExpression(SearchTokenizer.toFtsQuery(longQuery));
    }

    @Test
    public void ftsQuery_keepsNormalSearchBehavior() {
        assertEquals("\"说\" AND \"法\"", SearchTokenizer.toFtsQuery("说法"));
        assertEquals("\"abs\"* AND \"制\" AND \"动\"", SearchTokenizer.toFtsQuery("ABS制动"));
        assertEquals("\"or\"* AND \"1=1\"*", SearchTokenizer.toFtsQuery("' OR 1=1 --"));
    }
}
