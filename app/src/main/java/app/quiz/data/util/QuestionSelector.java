package app.quiz.data.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 选题器：Fisher-Yates 洗牌 + Fenwick Tree 加权抽样。
 * 权重由调用方传入，越高越优先；本类不参与权重计算。
 */
public final class QuestionSelector {
    private static final Random RNG = new Random();

    private QuestionSelector() {
    }

    public static List<String> shuffle(List<String> ids) {
        List<String> out = new ArrayList<>(ids);
        Collections.shuffle(out, RNG);
        return out;
    }

    /** 按调用方权重不放回抽样；权重缺失或非法按 1.0 兜底。 */
    public static List<String> selectByWeights(List<String> ids, List<Double> precomputedWeights,
            int count) {
        int n = ids == null ? 0 : ids.size();
        if (n == 0 || count <= 0)
            return new ArrayList<>();
        double[] weights = new double[n];
        for (int i = 0; i < n; i++) {
            Double value = precomputedWeights != null && i < precomputedWeights.size()
                    ? precomputedWeights.get(i) : null;
            double w = value != null ? value : 1.0;
            if (!Double.isFinite(w) || w < 0.0)
                w = 1.0;
            weights[i] = Math.max(w, 1e-6);
        }
        return sample(ids, weights, count);
    }

    private static List<String> sample(List<String> ids, double[] weights, int count) {
        int n = ids.size();
        List<String> out = new ArrayList<>();
        double total = 0;
        for (double weight : weights)
            total += weight;

        double[] tree = new double[n + 1];
        for (int i = 0; i < n; i++)
            update(tree, i + 1, weights[i]);

        int m = Math.min(count, n);
        double remaining = total;
        for (int k = 0; k < m; k++) {
            if (remaining <= 0)
                break;
            double r = RNG.nextDouble() * remaining;
            int idx = findPrefix(tree, r); // 1-based
            if (idx < 1 || idx > n)
                idx = n;
            out.add(ids.get(idx - 1));
            update(tree, idx, -weights[idx - 1]);
            remaining -= weights[idx - 1];
            weights[idx - 1] = 0;
        }
        return out;
    }

    private static void update(double[] tree, int i, double delta) {
        for (; i < tree.length; i += i & (-i))
            tree[i] += delta;
    }

    /** 树上二分：返回最小的 1-based 前缀和索引使 prefix > r */
    private static int findPrefix(double[] tree, double r) {
        int pos = 0;
        double cur = 0;
        int bit = Integer.highestOneBit(tree.length - 1);
        for (; bit > 0; bit >>= 1) {
            int next = pos + bit;
            if (next < tree.length && cur + tree[next] <= r) {
                pos = next;
                cur += tree[next];
            }
        }
        return pos + 1;
    }
}
