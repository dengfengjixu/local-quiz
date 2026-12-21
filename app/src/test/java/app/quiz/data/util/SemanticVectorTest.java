package app.quiz.data.util;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class SemanticVectorTest {
    @Test
    public void vectorize_isDeterministicAndNormalized() {
        float[] first = TextVectorizer.vectorize("数学 函数 导数 计算");
        float[] second = TextVectorizer.vectorize("数学 函数 导数 计算");

        assertArrayEquals(first, second, 0f);
        assertEquals(TextVectorizer.DIMENSIONS, first.length);
        double normSquared = 0.0;
        for (float value : first) {
            normSquared += value * value;
        }
        assertEquals(1.0, Math.sqrt(normSquared), 0.000001);
    }

    @Test
    public void vectorCodec_roundTripsExactly() {
        float[] vector = TextVectorizer.vectorize("photosynthesis and cell energy");
        assertArrayEquals(vector, TextVectorizer.decode(TextVectorizer.encode(vector)), 0f);
    }

    @Test
    public void similarText_hasHigherCosineThanUnrelatedText() {
        float[] mathA = TextVectorizer.vectorize("数学 函数 导数 计算");
        float[] mathB = TextVectorizer.vectorize("数学 函数 导数 公式");
        float[] history = TextVectorizer.vectorize("法国 大革命 历史 事件");

        float similar = TextVectorizer.cosineSimilarity(mathA, mathB);
        float unrelated = TextVectorizer.cosineSimilarity(mathA, history);
        assertTrue("similar=" + similar + ", unrelated=" + unrelated,
                similar > unrelated + 0.2f);
    }

    @Test
    public void clusterer_groupsSimilarVectorsDeterministically() {
        List<float[]> vectors = Arrays.asList(
                TextVectorizer.vectorize("数学 函数 导数 计算"),
                TextVectorizer.vectorize("数学 函数 导数 公式"),
                TextVectorizer.vectorize("法国 大革命 历史 事件"),
                TextVectorizer.vectorize("法国 大革命 历史 里程碑"));

        int[] first = QuestionClusterer.cluster(vectors);
        int[] second = QuestionClusterer.cluster(vectors);

        assertArrayEquals(first, second);
        assertEquals(first[0], first[1]);
        assertEquals(first[2], first[3]);
        assertNotEquals(first[0], first[2]);
    }

    @Test
    public void clusterer_identicalVectorsUseOneCluster() {
        float[] same = TextVectorizer.vectorize("完全相同的内容");
        int[] assignments = QuestionClusterer.cluster(Arrays.asList(same, same, same, same));
        assertArrayEquals(new int[] { 0, 0, 0, 0 }, assignments);
    }
}
