package app.quiz.data.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 题库 manifest.json 轻量解析（纯 JVM）。
 * 仅识别 manifest_version=1 的清单；旧 path / images 字段出现时由 ZipQuestionPackage 整包拒绝；
 * 是否必填由 ZIP 导入流程校验。
 */
public final class BankManifest {
    private static final Logger LOG = Logger.getLogger("BankManifest");

    /** 题库包清单版本。 */
    public static final int MANIFEST_VERSION = 1;

    /** manifest_version；null 表示未提供或值非法。 */
    public final Integer manifestVersion;
    /** 题库稳定标识，用于跨版本自动识别并合并同一题库。 */
    public final String uuid;
    /** 题库默认名称；null 表示未提供有效 name。 */
    public final String name;
    /** 是否包含已废弃的 path / images 字段。 */
    public final boolean hasLegacyPathFields;

    private BankManifest(Integer manifestVersion, String uuid, String name,
            boolean hasLegacyPathFields) {
        this.manifestVersion = manifestVersion;
        this.uuid = uuid;
        this.name = name;
        this.hasLegacyPathFields = hasLegacyPathFields;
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
                    readString(obj, "uuid"), readString(obj, "name"),
                    obj.has("path") || obj.has("images"));
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "解析题库清单失败，按缺省清单继续", e);
            return empty();
        }
    }

    private static BankManifest empty() {
        return new BankManifest(null, null, null, false);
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
