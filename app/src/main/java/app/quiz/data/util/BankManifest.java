package app.quiz.data.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 题库 ZIP 的 manifest.json 轻量解析（纯 JVM，可单元测试）。
 *
 * 清单使用 manifest_version + name + uuid，可选 path / images 指定题目文件与图片目录。
 * 仅识别 manifest_version=1 的清单：缺 manifest_version 的包在 ZipQuestionPackage 阶段整包拒绝。
 * 解析只负责提取字段，是否必须提供由 ZIP 导入流程校验。
 */
public final class BankManifest {

    private static final Logger LOG = Logger.getLogger("BankManifest");

    /** 题库包清单版本。 */
    public static final int MANIFEST_VERSION = 1;

    /** manifest_version；null 表示未提供或值非法。 */
    public final Integer manifestVersion;
    /** 题库稳定标识，用于跨版本自动识别并合并同一题库。 */
    public final String uuid;
    /** 题目数据文件相对路径，由清单 path 字段指定，默认 questions.json。 */
    public final String questionsPath;
    /** 图片目录相对路径，由清单 images 字段指定，默认 images。 */
    public final String imagesPath;
    /** 题库默认名称；null 表示未提供有效 name。 */
    public final String name;

    private BankManifest(Integer manifestVersion, String uuid, String questionsPath,
            String imagesPath, String name) {
        this.manifestVersion = manifestVersion;
        this.uuid = uuid;
        this.questionsPath = questionsPath;
        this.imagesPath = imagesPath;
        this.name = name;
    }

    /** 从 manifest.json 原始文本解析；缺失或非法 JSON 时字段为 null。 */
    public static BankManifest fromJson(String raw) {
        if (raw == null) {
            return empty();
        }
        try {
            JsonElement el = JsonParser.parseString(raw);
            if (el == null || !el.isJsonObject()) {
                return empty();
            }
            JsonObject obj = el.getAsJsonObject();
            return new BankManifest(readInt(obj, "manifest_version"),
                    readString(obj, "uuid"), readString(obj, "path"),
                    readString(obj, "images"), readString(obj, "name"));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "解析题库清单失败，按缺省清单继续", e);
            return empty();
        }
    }

    private static BankManifest empty() {
        return new BankManifest(null, null, null, null, null);
    }

    private static Integer readInt(JsonObject obj, String key) {
        try {
            JsonElement value = obj.get(key);
            return value != null && value.isJsonPrimitive() ? value.getAsInt() : null;
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "题库清单字段类型错误: " + key, e);
            return null;
        }
    }

    private static String readString(JsonObject obj, String key) {
        try {
            JsonElement value = obj.get(key);
            if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
                return null;
            }
            String text = value.getAsString();
            if (text == null) {
                return null;
            }
            text = text.trim();
            return text.isEmpty() ? null : text;
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "题库清单字段读取失败: " + key, e);
            return null;
        }
    }
}
