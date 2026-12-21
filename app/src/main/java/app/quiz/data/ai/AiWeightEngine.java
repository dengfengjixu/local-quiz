package app.quiz.data.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import app.quiz.data.util.WeightCalculator;

import org.tensorflow.lite.Interpreter;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.inject.Inject;
import javax.inject.Singleton;

import dagger.hilt.android.qualifiers.ApplicationContext;

/**
 * 端侧 AI 权重引擎。
 *
 * 内置 TFLite 小模型输出答对概率 logit，再叠加本地在线学习得到的校准参数 a / b：
 *   p = sigmoid(a * logit + b)
 *   AI 权重 = 1 - p
 *
 * 最终权重由 {@link AiWeightMath#blend(double, double, int)} 与 FSRS 权重加权融合：
 * 冷启动阶段完全使用 FSRS，随着题库样本增加，AI 权重占比最高升至 35%。
 *
 * 所有个性化状态（a / b / 样本数 / 9 维特征权重 / 分组偏置）均按题库独立保存，
 * 新题库不会继承其它题库的 α 或校准参数，恢复某个题库的备份也不会影响其它题库。
 *
 * 模型缺失、加载失败或输入输出异常时自动回退 FSRS，不阻断答题流程。
 */
@Singleton
public final class AiWeightEngine {

    private static final String TAG = "AiWeightEngine";
    private static final String MODEL_ASSET = "ai/weight_model.tflite";
    private static final String PREFS_NAME = "ai_weight";
    /** 题库维度完整校准状态：bankId -> {a,b,samples,w[],groups{}} */
    private static final String KEY_CALIBRATION_BY_BANK = "calibration_by_bank";

    private static final int MAX_SAMPLES = 1_000_000;
    /** 每个题库的分组偏置最多保留的组数，超出时淘汰绝对值最小的组。 */
    private static final int MAX_GROUPS = 64;

    private final Context context;
    private final SharedPreferences prefs;
    private final Object lock = new Object();

    private Interpreter interpreter;
    private ByteBuffer modelBuffer;
    private ByteBuffer inputBuffer;
    private ByteBuffer outputBuffer;
    private boolean loadAttempted;

    /** 每个题库独立的校准状态。 */
    private final Map<String, BankCalibration> bankStates = new HashMap<>();

    @Inject
    public AiWeightEngine(@ApplicationContext Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        synchronized (lock) {
            loadPersonalization();
        }
    }

    private static final class BankCalibration {
        double a = 1.0;
        double b = 0.0;
        int samples;
        final double[] featureWeights = new double[AiWeightMath.FEATURE_COUNT];
        final Map<String, Double> groupBiases = new HashMap<>();
    }

    private static String normalizeBankId(String bankId) {
        return bankId == null ? "" : bankId.trim();
    }

    // ===== 持久化 =====

    private void loadPersonalization() {
        String raw = prefs.getString(KEY_CALIBRATION_BY_BANK, null);
        if (raw != null && !raw.isEmpty()) {
            loadBankStates(raw);
        }
    }

    private void loadBankStates(String raw) {
        try {
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            for (String rawBankId : root.keySet()) {
                String bankId = normalizeBankId(rawBankId);
                if (bankId.isEmpty() || !root.get(rawBankId).isJsonObject()) {
                    continue;
                }
                JsonObject obj = root.getAsJsonObject(rawBankId);
                BankCalibration state = new BankCalibration();
                state.a = AiWeightMath.clamp(safeDouble(obj, "a", 1.0),
                        AiWeightMath.CAL_A_MIN, AiWeightMath.CAL_A_MAX);
                state.b = AiWeightMath.clamp(safeDouble(obj, "b", 0.0),
                        AiWeightMath.CAL_B_MIN, AiWeightMath.CAL_B_MAX);
                state.samples = Math.max(0, Math.min(MAX_SAMPLES, safeInt(obj, "samples", 0)));
                if (obj.has("w") && obj.get("w").isJsonArray()) {
                    JsonArray weights = obj.getAsJsonArray("w");
                    for (int i = 0; i < Math.min(weights.size(), state.featureWeights.length); i++) {
                        double value;
                        try {
                            value = weights.get(i).getAsDouble();
                        } catch (RuntimeException e) {
                            value = 0.0;
                        }
                        state.featureWeights[i] = Double.isFinite(value)
                                ? AiWeightMath.clamp(value, AiWeightMath.FEATURE_WEIGHT_MIN,
                                        AiWeightMath.FEATURE_WEIGHT_MAX)
                                : 0.0;
                    }
                }
                if (obj.has("groups") && obj.get("groups").isJsonObject()) {
                    JsonObject groups = obj.getAsJsonObject("groups");
                    for (String groupKey : groups.keySet()) {
                        if (state.groupBiases.size() >= MAX_GROUPS) {
                            break;
                        }
                        double value = safeDouble(groups, groupKey, Double.NaN);
                        if (Double.isFinite(value)) {
                            state.groupBiases.put(groupKey, AiWeightMath.clamp(value,
                                    AiWeightMath.GROUP_BIAS_MIN, AiWeightMath.GROUP_BIAS_MAX));
                        }
                    }
                }
                bankStates.put(bankId, state);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "题库校准状态读取失败，按冷启动处理", e);
            bankStates.clear();
        }
    }

    /** 落盘全部题库的个性化参数；只在判答后调用，频率很低。 */
    private void persistPersonalization() {
        JsonObject root = new JsonObject();
        for (Map.Entry<String, BankCalibration> entry : bankStates.entrySet()) {
            BankCalibration state = entry.getValue();
            JsonObject obj = new JsonObject();
            obj.addProperty("a", state.a);
            obj.addProperty("b", state.b);
            obj.addProperty("samples", state.samples);
            JsonArray weights = new JsonArray();
            for (double value : state.featureWeights) {
                weights.add(value);
            }
            obj.add("w", weights);
            JsonObject groups = new JsonObject();
            for (Map.Entry<String, Double> item : state.groupBiases.entrySet()) {
                groups.addProperty(item.getKey(), item.getValue());
            }
            obj.add("groups", groups);
            root.add(entry.getKey(), obj);
        }
        prefs.edit()
                .putString(KEY_CALIBRATION_BY_BANK, root.toString())
                .apply();
    }

    private static double safeDouble(JsonObject obj, String key, double fallback) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull()
                    ? obj.get(key).getAsDouble() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static int safeInt(JsonObject obj, String key, int fallback) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull()
                    ? obj.get(key).getAsInt() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    // ===== 分组偏置 =====

    private static double groupBiasOf(BankCalibration state, String groupKey) {
        if (state == null || groupKey == null || groupKey.trim().isEmpty()) {
            return 0.0;
        }
        Double value = state.groupBiases.get(groupKey.trim());
        return value == null ? 0.0 : value;
    }

    private static void putGroupBias(BankCalibration state, String groupKey, double bias) {
        if (state == null || groupKey == null || groupKey.trim().isEmpty()) {
            return;
        }
        String key = groupKey.trim();
        if (!state.groupBiases.containsKey(key) && state.groupBiases.size() >= MAX_GROUPS) {
            String weakest = null;
            double weakestAbs = Double.MAX_VALUE;
            for (Map.Entry<String, Double> entry : state.groupBiases.entrySet()) {
                double abs = Math.abs(entry.getValue());
                if (abs < weakestAbs) {
                    weakestAbs = abs;
                    weakest = entry.getKey();
                }
            }
            if (weakest != null) {
                state.groupBiases.remove(weakest);
            }
        }
        state.groupBiases.put(key, bias);
    }

    // ===== 融合与在线学习 =====

    /**
     * 融合权重（按题库计算 α 与使用该题库自己的 a/b/w/groups）：
     * 新题库没有样本时直接返回 FSRS 权重，不触发模型推理。
     */
    public double blendWeight(JsonObject stats, long now, double fsrsWeight, String groupKey,
            String bankId) {
        double base = Double.isFinite(fsrsWeight)
                ? AiWeightMath.clamp(fsrsWeight, AiWeightMath.MIN_WEIGHT, AiWeightMath.MAX_WEIGHT)
                : AiWeightMath.MAX_WEIGHT;
        String key = normalizeBankId(bankId);
        if (key.isEmpty()) {
            return base;
        }
        int samplesSnapshot;
        synchronized (lock) {
            BankCalibration state = bankStates.get(key);
            samplesSnapshot = state == null ? 0 : state.samples;
        }
        if (samplesSnapshot <= 0) {
            return base;
        }

        float[] features = WeightCalculator.aiFeatures(stats, now);
        double logit = modelLogit(features);
        if (!Double.isFinite(logit)) {
            return base;
        }

        double a;
        double b;
        double bias;
        double[] weights;
        int count;
        synchronized (lock) {
            BankCalibration state = bankStates.get(key);
            if (state == null) {
                return base;
            }
            a = state.a;
            b = state.b;
            bias = groupBiasOf(state, groupKey);
            weights = Arrays.copyOf(state.featureWeights, state.featureWeights.length);
            count = state.samples;
        }

        double probability = AiWeightMath.sigmoid(
                AiWeightMath.score(a, b, bias, weights, features, logit));
        double aiWeight = AiWeightMath.clamp(1.0 - probability,
                AiWeightMath.MIN_WEIGHT, AiWeightMath.MAX_WEIGHT);
        return AiWeightMath.blend(base, aiWeight, count);
    }

    /**
     * 用答题前状态与真实结果更新指定题库的个性化参数（a / b / 组偏置 / 9 维特征权重）。
     * 必须在答题结果确定后调用；模型不可用时静默跳过。
     */
    public void learn(JsonObject preAnswerStats, long now, boolean correct, String groupKey,
            String bankId) {
        String key = normalizeBankId(bankId);
        if (key.isEmpty() || preAnswerStats == null) {
            return;
        }
        float[] features = WeightCalculator.aiFeatures(preAnswerStats, now);
        double logit = modelLogit(features);
        if (!Double.isFinite(logit)) {
            return;
        }

        synchronized (lock) {
            BankCalibration state = bankStates.get(key);
            if (state == null) {
                state = new BankCalibration();
                bankStates.put(key, state);
            }
            AiWeightMath.Calibration next = AiWeightMath.updatePersonalization(
                    state.a, state.b, groupBiasOf(state, groupKey), state.featureWeights,
                    logit, features, correct, state.samples);
            state.a = next.a;
            state.b = next.b;
            System.arraycopy(next.featureWeights, 0, state.featureWeights, 0,
                    state.featureWeights.length);
            putGroupBias(state, groupKey, next.groupBias);
            state.samples = Math.min(MAX_SAMPLES, state.samples + 1);
            persistPersonalization();
        }
    }

    // ===== 备份与恢复 =====

    /** 指定题库的校准系数 a；未知题库返回默认值 1.0。 */
    public double calibrationA(String bankId) {
        synchronized (lock) {
            BankCalibration state = bankStates.get(normalizeBankId(bankId));
            return state == null ? 1.0 : state.a;
        }
    }

    /** 指定题库的校准系数 b；未知题库返回默认值 0.0。 */
    public double calibrationB(String bankId) {
        synchronized (lock) {
            BankCalibration state = bankStates.get(normalizeBankId(bankId));
            return state == null ? 0.0 : state.b;
        }
    }

    /** 指定题库的累计校准样本数；用于随该题库进度备份一并导出。 */
    public int sampleCount(String bankId) {
        synchronized (lock) {
            BankCalibration state = bankStates.get(normalizeBankId(bankId));
            return state == null ? 0 : state.samples;
        }
    }

    /** 指定题库的 9 维个性化特征权重副本。 */
    public double[] featureWeights(String bankId) {
        synchronized (lock) {
            BankCalibration state = bankStates.get(normalizeBankId(bankId));
            return state == null ? new double[AiWeightMath.FEATURE_COUNT]
                    : Arrays.copyOf(state.featureWeights, state.featureWeights.length);
        }
    }

    /** 指定题库的一类题分组偏置副本。 */
    public Map<String, Double> groupBiases(String bankId) {
        synchronized (lock) {
            BankCalibration state = bankStates.get(normalizeBankId(bankId));
            return state == null ? new HashMap<>() : new HashMap<>(state.groupBiases);
        }
    }

    /**
     * 从备份恢复指定题库的个性化参数：仅当备份样本数多于本地该题库样本数时才覆盖。
     * 只替换目标题库状态，不影响其它题库的参数与样本计数。
     *
     * @return 是否实际写入
     */
    public boolean restoreCalibration(String bankId, double a, double b, double[] weights,
            Map<String, Double> groups, int sampleCount) {
        String key = normalizeBankId(bankId);
        if (key.isEmpty() || !Double.isFinite(a) || !Double.isFinite(b) || sampleCount < 0) {
            return false;
        }
        synchronized (lock) {
            BankCalibration existing = bankStates.get(key);
            int localSamples = existing == null ? 0 : existing.samples;
            if (sampleCount <= localSamples) {
                return false;
            }
            BankCalibration state = new BankCalibration();
            state.a = AiWeightMath.clamp(a, AiWeightMath.CAL_A_MIN, AiWeightMath.CAL_A_MAX);
            state.b = AiWeightMath.clamp(b, AiWeightMath.CAL_B_MIN, AiWeightMath.CAL_B_MAX);
            if (weights != null) {
                for (int i = 0; i < Math.min(weights.length, state.featureWeights.length); i++) {
                    double value = weights[i];
                    state.featureWeights[i] = Double.isFinite(value)
                            ? AiWeightMath.clamp(value, AiWeightMath.FEATURE_WEIGHT_MIN,
                                    AiWeightMath.FEATURE_WEIGHT_MAX)
                            : 0.0;
                }
            }
            if (groups != null) {
                for (Map.Entry<String, Double> entry : groups.entrySet()) {
                    if (state.groupBiases.size() >= MAX_GROUPS) {
                        break;
                    }
                    if (entry.getKey() == null || entry.getValue() == null
                            || entry.getKey().trim().isEmpty()) {
                        continue;
                    }
                    double value = entry.getValue();
                    if (Double.isFinite(value)) {
                        state.groupBiases.put(entry.getKey().trim(), AiWeightMath.clamp(value,
                                AiWeightMath.GROUP_BIAS_MIN, AiWeightMath.GROUP_BIAS_MAX));
                    }
                }
            }
            state.samples = Math.min(MAX_SAMPLES, sampleCount);
            bankStates.put(key, state);
            persistPersonalization();
            return true;
        }
    }

    // ===== TFLite 模型 =====

    private double modelLogit(float[] features) {
        if (!ensureLoaded())
            return Double.NaN;
        if (features == null || features.length != WeightCalculator.AI_FEATURE_COUNT)
            return Double.NaN;

        synchronized (lock) {
            if (interpreter == null || inputBuffer == null || outputBuffer == null)
                return Double.NaN;
            inputBuffer.rewind();
            for (float value : features) {
                inputBuffer.putFloat(Float.isFinite(value) ? value : 0f);
            }
            inputBuffer.rewind();
            outputBuffer.rewind();
            try {
                interpreter.run(inputBuffer, outputBuffer);
            } catch (Throwable t) {
                // 推理层异常时直接停用 AI，避免后续每题重复失败与刷日志。
                Log.w(TAG, "TFLite inference failed, disable AI weight and fallback to FSRS", t);
                interpreter = null;
                inputBuffer = null;
                outputBuffer = null;
                modelBuffer = null;
                return Double.NaN;
            }
            outputBuffer.rewind();
            float logit = outputBuffer.getFloat();
            if (!Float.isFinite(logit))
                return Double.NaN;
            return Math.max(-8.0, Math.min(8.0, logit));
        }
    }

    private boolean ensureLoaded() {
        synchronized (lock) {
            if (loadAttempted)
                return interpreter != null;
            loadAttempted = true;
            try (InputStream is = context.getAssets().open(MODEL_ASSET)) {
                byte[] bytes = readAllBytes(is);
                if (bytes.length == 0)
                    throw new IllegalStateException("empty model asset");
                modelBuffer = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
                modelBuffer.put(bytes);
                modelBuffer.rewind();

                Interpreter.Options options = new Interpreter.Options();
                options.setNumThreads(1);
                options.setUseXNNPACK(false);
                Interpreter loaded = new Interpreter(modelBuffer, options);
                int[] inputShape = loaded.getInputTensor(0).shape();
                int[] outputShape = loaded.getOutputTensor(0).shape();
                if (inputShape.length != 2 || inputShape[0] != 1
                        || inputShape[1] != WeightCalculator.AI_FEATURE_COUNT
                        || outputShape.length != 2 || outputShape[0] != 1
                        || outputShape[1] != 1) {
                    loaded.close();
                    throw new IllegalStateException("unexpected model shape input="
                            + Arrays.toString(inputShape) + " output=" + Arrays.toString(outputShape));
                }

                interpreter = loaded;
                inputBuffer = ByteBuffer.allocateDirect(
                        WeightCalculator.AI_FEATURE_COUNT * 4).order(ByteOrder.nativeOrder());
                outputBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
                Log.i(TAG, "TFLite weight model loaded");
            } catch (Throwable t) {
                Log.w(TAG, "TFLite weight model unavailable, fallback to FSRS", t);
                interpreter = null;
                inputBuffer = null;
                outputBuffer = null;
                modelBuffer = null;
            }
            return interpreter != null;
        }
    }

    private static byte[] readAllBytes(InputStream input) throws java.io.IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = input.read(chunk)) > 0) {
            output.write(chunk, 0, read);
        }
        return output.toByteArray();
    }
}
