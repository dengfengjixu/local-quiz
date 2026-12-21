package app.quiz.data.util;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.tensorflow.lite.Interpreter;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 端侧语义向量：LiteRT 运行 bge 中文小模型，输入题干 + 选项，输出 CLS 向量并 L2 归一化。
 *
 * 模型 / 词表 / 配置均来自 assets/ai/，缺失或推理异常时 {@link #embed} 返回 null，
 * 由调用方决定回退策略；本类只应由入库后的向量生成任务调用，复习链路不得实时调用。
 */
public final class TextEmbedder {
    private static final String TAG = "TextEmbedder";
    private static final String CONFIG_ASSET = "ai/embedding_config.json";
    private static final String VOCAB_ASSET = "ai/embedding_vocab.vocab";
    private static final String MODEL_ASSET = "ai/embedding_model.tflite";
    private static final int MAX_THREADS = 4;

    private final Object lock = new Object();
    private final BertTokenizer tokenizer;
    private final int dimensions;
    private final int maxLength;
    private final int[][][] modelInputs;
    private final int idsIndex;
    private final int maskIndex;
    private final int typesIndex;
    private final Object[] runInputs;
    private final float[][] output;
    private final boolean modelAvailable;

    private Interpreter interpreter;
    private ByteBuffer modelBuffer;
    private boolean inferenceFailed;

    private TextEmbedder(BertTokenizer tokenizer, Interpreter interpreter, ByteBuffer modelBuffer,
            int dimensions, int maxLength, int[] inputOrder) {
        this.tokenizer = tokenizer;
        this.interpreter = interpreter;
        this.modelBuffer = modelBuffer;
        this.dimensions = dimensions;
        this.maxLength = maxLength;
        this.modelAvailable = interpreter != null;
        this.modelInputs = new int[inputOrder.length][1][maxLength];
        this.idsIndex = inputOrder[0];
        this.maskIndex = inputOrder[1];
        this.typesIndex = remainingIndex(inputOrder, idsIndex, maskIndex);
        this.runInputs = new Object[inputOrder.length];
        for (int i = 0; i < inputOrder.length; i++) {
            runInputs[i] = modelInputs[i];
        }
        this.output = new float[1][Math.max(1, dimensions)];
    }

    /**
     * 创建实例：模型不可用时返回仅带哈希兜底能力的实例，不抛异常。
     */
    public static TextEmbedder create(Context context) {
        if (context == null) {
            return new TextEmbedder(null, null, null, 0, 0, new int[] { 0, 1, 2 });
        }
        AssetManager assets = context.getAssets();
        try {
            JsonObject config = JsonParser.parseString(
                    readText(assets.open(CONFIG_ASSET))).getAsJsonObject();
            int dimensions = config.get("dimensions").getAsInt();
            int maxLength = config.get("maxLength").getAsInt();
            JsonObject tokens = config.getAsJsonObject("tokens");

            BertTokenizer tokenizer = new BertTokenizer(
                    readLines(assets.open(VOCAB_ASSET)),
                    tokens.get("pad").getAsInt(),
                    tokens.get("unk").getAsInt(),
                    tokens.get("cls").getAsInt(),
                    tokens.get("sep").getAsInt(),
                    maxLength);

            ByteBuffer modelBuffer = openModel(assets);
            if (modelBuffer == null || modelBuffer.capacity() == 0) {
                throw new IllegalStateException("模型文件为空");
            }

            Interpreter.Options options = new Interpreter.Options();
            int cores = Runtime.getRuntime().availableProcessors();
            options.setNumThreads(Math.max(1, Math.min(MAX_THREADS, cores - 1)));
            options.setUseXNNPACK(true);
            Interpreter interpreter = new Interpreter(modelBuffer, options);

            if (interpreter.getInputTensorCount() != 3 || interpreter.getOutputTensorCount() < 1) {
                interpreter.close();
                throw new IllegalStateException("输入输出张量数量不符");
            }
            int[] inputOrder = new int[3];
            String[] names = { "input_ids", "attention_mask", "token_type_ids" };
            for (int k = 0; k < names.length; k++) {
                inputOrder[k] = indexOfInput(interpreter, names[k], k);
            }
            int[] idsShape = interpreter.getInputTensor(inputOrder[0]).shape();
            int[] maskShape = interpreter.getInputTensor(inputOrder[1]).shape();
            int[] typesShape = interpreter.getInputTensor(inputOrder[2]).shape();
            int[] outputShape = interpreter.getOutputTensor(0).shape();
            if (idsShape.length != 2 || idsShape[0] != 1 || idsShape[1] != maxLength
                    || maskShape.length != 2 || maskShape[1] != maxLength
                    || typesShape.length != 2 || typesShape[0] != 1 || typesShape[1] != maxLength
                    || outputShape.length != 2 || outputShape[0] != 1
                    || outputShape[1] != dimensions) {
                interpreter.close();
                throw new IllegalStateException("模型形状不符 ids=" + java.util.Arrays.toString(idsShape)
                        + " mask=" + java.util.Arrays.toString(maskShape)
                        + " types=" + java.util.Arrays.toString(typesShape)
                        + " output=" + java.util.Arrays.toString(outputShape));
            }

            Log.i(TAG, "语义向量模型已加载：dim=" + dimensions + " maxLen=" + maxLength
                    + " threads=" + options.getNumThreads());
            return new TextEmbedder(tokenizer, interpreter, modelBuffer, dimensions, maxLength,
                    inputOrder);
        } catch (Throwable t) {
            Log.w(TAG, "语义向量模型不可用，回退哈希向量", t);
            return new TextEmbedder(null, null, null, 0, 0, new int[] { 0, 1, 2 });
        }
    }

    /** 模型是否在初始化阶段加载成功（运行期推理失败会使 {@link #embed} 返回 null）。 */
    public boolean isModelAvailable() {
        return modelAvailable;
    }

    /** 向量维度：模型可用时为其输出维度，否则为哈希向量维度。 */
    public int dimensions() {
        return modelAvailable ? dimensions : TextVectorizer.DIMENSIONS;
    }

    /**
     * 生成题干语义向量（题干 + 选项合并入模型，输出 L2 归一化）。
     *
     * @return 单位向量；模型不可用或推理失败时返回 null
     */
    public float[] embed(String content, String options) {
        if (!modelAvailable || inferenceFailed) {
            return null;
        }
        String text = composeText(content, options);
        int valid;
        synchronized (lock) {
            if (interpreter == null) {
                return null;
            }
            try {
                valid = tokenizer.encode(text, modelInputs[idsIndex][0]);
                int[] mask = modelInputs[maskIndex][0];
                int[] types = modelInputs[typesIndex][0];
                for (int i = 0; i < maxLength; i++) {
                    mask[i] = i < valid ? 1 : 0;
                    types[i] = 0;
                }
                interpreter.runForMultipleInputsOutputs(runInputs, java.util.Collections.singletonMap(0, output));
            } catch (Throwable t) {
                // 推理层异常时彻底停用模型，避免每题重复失败；调用方按无向量处理。
                Log.w(TAG, "语义向量推理失败，停用模型", t);
                inferenceFailed = true;
                release();
                return null;
            }
            float[] vector = new float[dimensions];
            System.arraycopy(output[0], 0, vector, 0, dimensions);
            return l2Normalize(vector);
        }
    }

    private static int remainingIndex(int[] inputOrder, int first, int second) {
        for (int i = 0; i < inputOrder.length; i++) {
            if (i != first && i != second) {
                return i;
            }
        }
        return 2;
    }

    private static float[] l2Normalize(float[] vector) {
        double normSquared = 0.0;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                return null;
            }
            normSquared += (double) value * value;
        }
        if (normSquared <= 0.0) {
            return null;
        }
        float norm = (float) Math.sqrt(normSquared);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
        return vector;
    }

    /** 题干为主，选项拼接补充语义；选项 JSON 解析失败时退化为原始字符串。 */
    private static String composeText(String content, String options) {
        StringBuilder builder = new StringBuilder();
        if (content != null) {
            builder.append(content.trim());
        }
        String optionText = joinOptions(options);
        if (!optionText.isEmpty()) {
            builder.append('\n').append(optionText);
        }
        return builder.toString();
    }

    private static String joinOptions(String options) {
        if (options == null || options.trim().isEmpty()) {
            return "";
        }
        String raw = options.trim();
        if (raw.charAt(0) != '[') {
            return raw;
        }
        try {
            JsonArray array = JsonParser.parseString(raw).getAsJsonArray();
            StringBuilder builder = new StringBuilder();
            for (JsonElement element : array) {
                if (element == null || element.isJsonNull()) {
                    continue;
                }
                String text = element.isJsonPrimitive() ? element.getAsString() : element.toString();
                if (text == null || text.trim().isEmpty()) {
                    continue;
                }
                if (builder.length() > 0) {
                    builder.append(' ');
                }
                builder.append(text.trim());
            }
            return builder.toString();
        } catch (RuntimeException e) {
            return raw;
        }
    }

    private static int indexOfInput(Interpreter interpreter, String name, int fallback) {
        for (int i = 0; i < interpreter.getInputTensorCount(); i++) {
            String tensorName = interpreter.getInputTensor(i).name();
            if (tensorName != null && tensorName.contains(name)) {
                return i;
            }
        }
        return fallback;
    }

    private void release() {
        if (interpreter != null) {
            try {
                interpreter.close();
            } catch (Throwable ignored) {
                // 关闭失败无需处理
            }
        }
        interpreter = null;
        modelBuffer = null;
    }

    private static String readText(InputStream input) throws java.io.IOException {
        try (InputStream stream = input) {
            return new String(readBytes(stream), StandardCharsets.UTF_8);
        }
    }

    private static List<String> readLines(InputStream input) throws java.io.IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static byte[] readBytes(InputStream input) throws java.io.IOException {
        try (InputStream stream = input) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(1024 * 1024);
            byte[] chunk = new byte[64 * 1024];
            int read;
            while ((read = stream.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    /** 优先 mmap 未压缩资产，避免整包读入 Java 堆；资产被压缩时回退流式读取。 */
    private static ByteBuffer openModel(AssetManager assets) throws java.io.IOException {
        try (android.content.res.AssetFileDescriptor descriptor = assets.openFd(MODEL_ASSET)) {
            if (descriptor.getDeclaredLength() > 0) {
                try (java.io.FileInputStream stream =
                        new java.io.FileInputStream(descriptor.getFileDescriptor())) {
                    return stream.getChannel()
                            .map(java.nio.channels.FileChannel.MapMode.READ_ONLY,
                                    descriptor.getStartOffset(), descriptor.getDeclaredLength())
                            .order(ByteOrder.nativeOrder());
                }
            }
        } catch (java.io.IOException e) {
            Log.w(TAG, "模型资产未压缩映射不可用，回退流式读取");
        }
        return readModelBuffer(assets.open(MODEL_ASSET));
    }

    /** 直接读入 native 直接缓冲区，避免模型文件在堆上再留一份副本。 */
    private static ByteBuffer readModelBuffer(InputStream input) throws java.io.IOException {
        try (InputStream stream = input) {
            byte[] chunk = new byte[64 * 1024];
            ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 1024)
                    .order(ByteOrder.nativeOrder());
            int read;
            while ((read = stream.read(chunk)) > 0) {
                if (buffer.remaining() < read) {
                    ByteBuffer grown = ByteBuffer.allocateDirect(buffer.capacity() * 2)
                            .order(ByteOrder.nativeOrder());
                    buffer.flip();
                    grown.put(buffer);
                    buffer = grown;
                }
                buffer.put(chunk, 0, read);
            }
            buffer.flip();
            return buffer;
        }
    }
}
