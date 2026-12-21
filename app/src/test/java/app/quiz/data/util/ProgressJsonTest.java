package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;

import org.junit.Test;

/** 进度 JSON 容错解析与 stats 结构版本。 */
public class ProgressJsonTest {

    @Test
    public void parseObject_returnsEmptyForBrokenInput() {
        assertTrue(ProgressJson.parseObject(null).size() == 0);
        assertTrue(ProgressJson.parseObject("[1,2]").size() == 0);
        assertTrue(ProgressJson.parseArray("{\"a\":1}").size() == 0);
    }

    @Test
    public void ensureStatsVersion_addsMissingAndKeepsExisting() {
        JsonObject stats = new JsonObject();
        ProgressJson.ensureStatsVersion(stats);
        assertEquals(ProgressJson.STATS_VERSION,
                stats.get(ProgressJson.KEY_STATS_VERSION).getAsInt());

        stats.addProperty(ProgressJson.KEY_STATS_VERSION, 99);
        ProgressJson.ensureStatsVersion(stats);
        assertEquals(99, stats.get(ProgressJson.KEY_STATS_VERSION).getAsInt());

        stats.addProperty(ProgressJson.KEY_STATS_VERSION, "bad");
        ProgressJson.ensureStatsVersion(stats);
        assertEquals(ProgressJson.STATS_VERSION,
                stats.get(ProgressJson.KEY_STATS_VERSION).getAsInt());
    }
}
