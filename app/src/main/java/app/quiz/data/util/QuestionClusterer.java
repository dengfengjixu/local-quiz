package app.quiz.data.util;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * 确定性的余弦距离 K-means（k-means++ 初始化）；由导入后 / 启动补算的语义向量任务调用。
 */
public final class QuestionClusterer {
    private static final int MAX_ITERATIONS = 24;
    /** 固定随机种子：k-means++ 抽样必须可复现，保证同一批向量每次聚类结果一致。 */
    private static final long SEED = 20240531L;
    private static final float CONVERGED = 1e-6f;

    private QuestionClusterer() {
    }

    public static int[] cluster(List<float[]> vectors) {
        int count = vectors.size();
        int[] assignments = new int[count];
        if (count == 0 || allZero(vectors)) {
            return assignments;
        }

        int dimensions = vectors.get(0).length;
        int clusterCount = Math.min(count,
                Math.max(1, (int) Math.round(Math.sqrt(count))));
        float[][] centroids = initCentroids(vectors, clusterCount, dimensions);
        int effectiveCount = centroids.length;

        float[] nearestDistances = new float[count];
        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            boolean changed = false;
            float[][] sums = new float[effectiveCount][dimensions];
            int[] sizes = new int[effectiveCount];
            for (int i = 0; i < count; i++) {
                int nearest = 0;
                float nearestDistance = Float.MAX_VALUE;
                for (int c = 0; c < effectiveCount; c++) {
                    float currentDistance = distance(vectors.get(i), centroids[c]);
                    if (currentDistance < nearestDistance) {
                        nearestDistance = currentDistance;
                        nearest = c;
                    }
                }
                nearestDistances[i] = nearestDistance;
                if (assignments[i] != nearest) {
                    assignments[i] = nearest;
                    changed = true;
                }
                sizes[nearest]++;
                for (int d = 0; d < dimensions; d++) {
                    sums[nearest][d] += vectors.get(i)[d];
                }
            }
            for (int c = 0; c < effectiveCount; c++) {
                if (sizes[c] == 0) {
                    // 空簇：重新锚定到距离自身质心最远的样本，避免质心退化后白占配额。
                    int farthest = farthestIndex(vectors, centroids, assignments, nearestDistances);
                    if (farthest >= 0) {
                        centroids[c] = Arrays.copyOf(vectors.get(farthest), dimensions);
                        assignments[farthest] = c;
                    }
                    continue;
                }
                double normSquared = 0.0;
                for (int d = 0; d < dimensions; d++) {
                    centroids[c][d] = sums[c][d] / sizes[c];
                    normSquared += centroids[c][d] * centroids[c][d];
                }
                if (normSquared > 0.0) {
                    float norm = (float) Math.sqrt(normSquared);
                    for (int d = 0; d < dimensions; d++) {
                        centroids[c][d] /= norm;
                    }
                }
            }
            if (!changed && iteration > 0) {
                break;
            }
        }
        return assignments;
    }

    /** k-means++：首个质心固定，其余按到最近质心的距离平方概率抽样（固定种子可复现）。 */
    private static float[][] initCentroids(List<float[]> vectors, int clusterCount, int dimensions) {
        int count = vectors.size();
        float[][] centroids = new float[clusterCount][dimensions];
        centroids[0] = Arrays.copyOf(vectors.get(0), dimensions);

        double[] nearestSquared = new double[count];
        Arrays.fill(nearestSquared, Double.MAX_VALUE);
        Random random = new Random(SEED);
        int chosen = 1;
        for (int c = 1; c < clusterCount; c++) {
            double total = 0.0;
            for (int i = 0; i < count; i++) {
                double squared = squaredEuclidean(vectors.get(i), centroids[c - 1]);
                if (squared < nearestSquared[i]) {
                    nearestSquared[i] = squared;
                }
                total += nearestSquared[i];
            }
            if (total <= CONVERGED) {
                // 剩余样本与已有质心重合，减少簇数即可。
                break;
            }
            double target = random.nextDouble() * total;
            int next = -1;
            for (int i = 0; i < count; i++) {
                target -= nearestSquared[i];
                if (target <= 0.0) {
                    next = i;
                    break;
                }
            }
            if (next < 0) {
                next = count - 1;
            }
            centroids[chosen] = Arrays.copyOf(vectors.get(next), dimensions);
            chosen++;
        }
        return chosen == clusterCount ? centroids : Arrays.copyOf(centroids, chosen);
    }

    private static int farthestIndex(List<float[]> vectors, float[][] centroids,
            int[] assignments, float[] nearestDistances) {
        int farthest = -1;
        float farthestDistance = -1f;
        for (int i = 0; i < vectors.size(); i++) {
            float current = Math.max(nearestDistances[i],
                    distance(vectors.get(i), centroids[assignments[i]]));
            if (current > farthestDistance) {
                farthestDistance = current;
                farthest = i;
            }
        }
        return farthestDistance <= CONVERGED ? -1 : farthest;
    }

    private static float distance(float[] left, float[] right) {
        return 1f - TextVectorizer.cosineSimilarity(left, right);
    }

    /** 单位向量上的平方欧氏距离，等价于 2 - 2cos。 */
    private static double squaredEuclidean(float[] left, float[] right) {
        double sum = 0.0;
        for (int i = 0; i < left.length; i++) {
            double diff = left[i] - right[i];
            sum += diff * diff;
        }
        return sum;
    }

    private static boolean allZero(List<float[]> vectors) {
        for (float[] vector : vectors) {
            for (float value : vector) {
                if (value != 0f) {
                    return false;
                }
            }
        }
        return true;
    }
}
