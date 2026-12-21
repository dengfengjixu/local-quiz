package app.quiz.data.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 进度 JSON 字段解析工具（纯 JVM）。
 *
 * statsJson 与会话题目序列保持半结构化 JSON 存储，统一经本类做容错解析；
 * 旧的 bank_progress_meta 迁移解析逻辑已随破坏性重构移除。
 */
public final class ProgressJson {

    /** statsJson 当前结构版本，字段语义变化时递增。 */
    public static final int STATS_VERSION = 1;
    public static final String KEY_STATS_VERSION = "v";

    private static final Logger LOG = Logger.getLogger("ProgressJson");

    private ProgressJson() {
    }

    /** 为 statsJson 补齐结构版本字段；已有版本原样保留，避免覆盖未来版本数据。 */
    public static JsonObject ensureStatsVersion(JsonObject stats) {
        if (stats == null) {
            return new JsonObject();
        }
        if (!stats.has(KEY_STATS_VERSION) || stats.get(KEY_STATS_VERSION).isJsonNull()) {
            stats.addProperty(KEY_STATS_VERSION, STATS_VERSION);
        } else {
            try {
                stats.get(KEY_STATS_VERSION).getAsInt();
            } catch (RuntimeException e) {
                stats.addProperty(KEY_STATS_VERSION, STATS_VERSION);
            }
        }
        return stats;
    }

    public static JsonObject parseObject(String json) {
        if (json == null || json.isEmpty()) {
            return new JsonObject();
        }
        try {
            JsonElement el = JsonParser.parseString(json);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "解析进度 JSON 对象失败", e);
            return new JsonObject();
        }
    }

    public static JsonArray parseArray(String json) {
        if (json == null || json.isEmpty()) {
            return new JsonArray();
        }
        try {
            JsonElement el = JsonParser.parseString(json);
            return el != null && el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "解析进度 JSON 数组失败", e);
            return new JsonArray();
        }
    }
}
