package app.quiz.data.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * 校验 Java 端 WordPiece 分词与 HuggingFace BertTokenizer 完全一致。
 *
 * 词表、模型配置与对齐用例由 scripts/convert_embedding_model.py 生成；
 * 资源缺失时跳过（未执行模型转换的开发环境下不阻塞单测）。
 */
public class BertTokenizerTest {

    @Test
    public void tokenizer_matchesHuggingFaceFixtures() throws IOException {
        File assetDir = new File("src/main/assets/ai");
        File vocabFile = new File(assetDir, "embedding_vocab.vocab");
        File configFile = new File(assetDir, "embedding_config.json");
        File casesFile = new File("src/test/resources/embedding_tokenizer_cases.json");
        assertTrue("缺少语义模型资产，请先执行模型转换", vocabFile.exists()
                && configFile.exists() && casesFile.exists());

        JsonObject config = JsonParser.parseString(
                new String(Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject tokens = config.getAsJsonObject("tokens");
        int maxLength = config.get("maxLength").getAsInt();
        BertTokenizer tokenizer = new BertTokenizer(
                Files.readAllLines(vocabFile.toPath(), StandardCharsets.UTF_8),
                tokens.get("pad").getAsInt(),
                tokens.get("unk").getAsInt(),
                tokens.get("cls").getAsInt(),
                tokens.get("sep").getAsInt(),
                maxLength);

        JsonArray cases = JsonParser.parseString(
                new String(Files.readAllBytes(casesFile.toPath()), StandardCharsets.UTF_8))
                .getAsJsonArray();
        List<String> failures = new ArrayList<>();
        for (JsonElement element : cases) {
            JsonObject testCase = element.getAsJsonObject();
            String text = testCase.get("text").getAsString();
            JsonArray expectedIds = testCase.getAsJsonArray("ids");
            int[] expected = new int[expectedIds.size()];
            for (int i = 0; i < expectedIds.size(); i++) {
                expected[i] = expectedIds.get(i).getAsInt();
            }
            int[] actual = new int[maxLength];
            tokenizer.encode(text, actual);
            if (!java.util.Arrays.equals(expected, actual)) {
                failures.add("文本=" + text + "\n 期望=" + java.util.Arrays.toString(expected)
                        + "\n 实际=" + java.util.Arrays.toString(actual));
            }
        }
        Assume.assumeTrue("分词对有用例为空", cases.size() > 0);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }
}
