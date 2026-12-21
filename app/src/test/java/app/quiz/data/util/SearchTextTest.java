package app.quiz.data.util;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 零依赖搜索增强的纯 Java 单测：FTS5 切分、同义词查询改写、拼音匹配层级。
 * 拼音转写本身依赖系统 ICU，不在 JVM 单测范围内，只覆盖可测试的纯逻辑。
 */
public class SearchTextTest {

    @Test
    public void searchText_splitsCjkAndNormalizesWords() {
        assertEquals("以 上 说 法 是 正 确 的 abs 制 动",
                SearchTokenizer.toSearchText("以上说法是正确的ABS制动"));
        assertEquals("数 学 基 础", SearchTokenizer.toSearchText("数学", "基础"));
        assertEquals("", SearchTokenizer.toSearchText(null, "  "));
    }

    @Test
    public void ftsQuery_supportsShortCjkAndLatinPrefix() {
        assertEquals("\"说\" AND \"法\"", SearchTokenizer.toFtsQuery("说法"));
        assertEquals("\"abs\"* AND \"制\" AND \"动\"", SearchTokenizer.toFtsQuery("ABS制动"));
        assertEquals("\"以\" AND \"上\" AND \"说\" AND \"法\" AND \"正\" AND \"确\"",
                SearchTokenizer.toFtsQuery("以上说法正确"));
    }

    @Test
    public void ftsQuery_escapesQuotesAndDropsPunctuation() {
        assertEquals("\"abs\"* AND \"制\" AND \"动\"",
                SearchTokenizer.toFtsQuery("ABS \"制动\""));
        assertEquals("", SearchTokenizer.toFtsQuery(" % _ * "));
    }

    @Test
    public void ftsQuery_capsVeryLongInput() {
        String input = String.join("", java.util.Collections.nCopies(40, "数"));
        assertEquals(32, SearchTokenizer.toFtsQuery(input).split(" AND ").length);
    }

    @Test
    public void rewriteQueries_keepsOriginalFirst() {
        List<String> variants = SearchSynonyms.rewriteQueries("以下说法正确");
        assertEquals("以下说法正确", variants.get(0));
        assertTrue(variants.contains("下列说法正确"));
        assertTrue(variants.contains("以下表述正确"));
    }

    @Test
    public void rewriteQueries_replacesHeteronym() {
        assertTrue(SearchSynonyms.rewriteQueries("其它选项").contains("其他选项"));
        assertTrue(SearchSynonyms.rewriteQueries("图表图象").contains("图表图像"));
    }

    @Test
    public void rewriteQueries_respectsVariantCap() {
        List<String> variants = SearchSynonyms.rewriteQueries("以下说法正确的是");
        assertTrue(variants.size() <= 6);
    }

    @Test
    public void rewriteQueries_unknownQueryReturnsSingleton() {
        List<String> variants = SearchSynonyms.rewriteQueries("完全不存在于词典的句子");
        assertEquals(1, variants.size());
        assertEquals("完全不存在于词典的句子", variants.get(0));
        assertTrue(SearchSynonyms.rewriteQueries("  ").isEmpty());
    }

    @Test
    public void pinyinQuery_recognizesPureLetters() {
        assertTrue(SearchTokenizer.isPinyinCandidate("shu xue"));
        assertTrue(SearchTokenizer.isPinyinCandidate("sx"));
        assertFalse(SearchTokenizer.isPinyinCandidate("s"));
        assertFalse(SearchTokenizer.isPinyinCandidate("数学"));
        assertFalse(SearchTokenizer.isPinyinCandidate("shu2xue"));
        assertNull(SearchTokenizer.normalizePinyinQuery("数学"));
        assertEquals("shuxue", SearchTokenizer.normalizePinyinQuery("Shu Xue"));
    }

    @Test
    public void matchTier_ordersFullPinyinBeforeInitials() {
        assertEquals(0, PinyinSearchIndex.matchTier("shuxuejichu", "sxjc", "shuxue"));
        assertEquals(1, PinyinSearchIndex.matchTier("gaodengshuxue", "gdssx", "shuxue"));
        assertEquals(2, PinyinSearchIndex.matchTier("shuxuejichu", "sxjc", "sx"));
        assertEquals(3, PinyinSearchIndex.matchTier("gaodengshuxue", "gdssx", "ssx"));
    }

    @Test
    public void matchTier_rejectsShortInitialsContains() {
        assertEquals(-1, PinyinSearchIndex.matchTier("gaodengshuxue", "gdsx", "ss"));
        assertEquals(-1, PinyinSearchIndex.matchTier("shuxuejichu", "sxjc", "jichu2"));
    }
}
