package app.quiz.data.util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 零模型依赖的本地文本向量：英文词/字符 bigram 与 CJK 单字/bigram 经特征哈希后 L2 归一化。
 * 计算只应由入库后的后台任务调用，不得在复习或搜索时实时执行。
 */
public final class TextVectorizer {
    public static final int DIMENSIONS = 128;

    private TextVectorizer() {
    }

    public static float[] vectorize(String... values) {
        float[] vector = new float[DIMENSIONS];
        if (values == null) {
            return vector;
        }
        List<WeightedFeature> features = new ArrayList<>();
        for (String value : values) {
            if (value != null) {
                appendFeatures(value, features);
            }
        }
        double normSquared = 0.0;
        for (WeightedFeature feature : features) {
            int hash = feature.text.hashCode();
            int index = (hash & Integer.MAX_VALUE) % DIMENSIONS;
            float sign = (hash & Integer.MIN_VALUE) == 0 ? 1f : -1f;
            vector[index] += sign * feature.weight;
        }
        for (float value : vector) {
            normSquared += value * value;
        }
        if (normSquared > 0.0) {
            float norm = (float) Math.sqrt(normSquared);
            for (int i = 0; i < vector.length; i++) {
                vector[i] /= norm;
            }
        }
        return vector;
    }

    public static float cosineSimilarity(float[] left, float[] right) {
        double dot = 0.0;
        double leftNorm = 0.0;
        double rightNorm = 0.0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0.0 || rightNorm == 0.0) {
            return 0f;
        }
        return (float) (dot / Math.sqrt(leftNorm * rightNorm));
    }

    public static byte[] encode(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES)
                .order(ByteOrder.BIG_ENDIAN);
        buffer.asFloatBuffer().put(vector);
        return buffer.array();
    }

    public static float[] decode(byte[] bytes) {
        FloatBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).asFloatBuffer();
        float[] vector = new float[buffer.remaining()];
        buffer.get(vector);
        return vector;
    }

    private static void appendFeatures(String value, List<WeightedFeature> out) {
        StringBuilder word = new StringBuilder();
        String previousCjk = null;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                flushWord(word, out);
                String token = new String(Character.toChars(Character.toLowerCase(cp)));
                out.add(new WeightedFeature("c:" + token, 1f));
                if (previousCjk != null) {
                    out.add(new WeightedFeature("b:" + previousCjk + token, 0.75f));
                }
                previousCjk = token;
            } else if (Character.isLetterOrDigit(cp)) {
                word.appendCodePoint(Character.toLowerCase(cp));
                previousCjk = null;
            } else {
                flushWord(word, out);
                previousCjk = null;
            }
        }
        flushWord(word, out);
    }

    private static void flushWord(StringBuilder word, List<WeightedFeature> out) {
        if (word.length() == 0) {
            return;
        }
        String token = word.toString();
        out.add(new WeightedFeature("w:" + token, 1f));
        for (int i = 0; i + 1 < token.length(); i++) {
            out.add(new WeightedFeature("g:" + token.substring(i, i + 2), 0.35f));
        }
        word.setLength(0);
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x3040 && cp <= 0x30FF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0xAC00 && cp <= 0xD7AF)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x20000 && cp <= 0x2FA1F);
    }

    private static final class WeightedFeature {
        final String text;
        final float weight;

        WeightedFeature(String text, float weight) {
            this.text = text;
            this.weight = weight;
        }
    }
}
