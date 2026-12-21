package app.quiz.data.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 单文件进度备份 version=1：小写下划线字段、连错与错题本拆分、默认值省略、版本校验。 */
public class ProgressBackupTest {

    private static ProgressBackup.Question question(String id, boolean seq, boolean weighted,
            int wrongStreak, boolean inWrongBook, String statsJson) {
        ProgressBackup.Question question = new ProgressBackup.Question();
        question.questionId = id;
        question.sequentialDone = seq;
        question.weightedDone = weighted;
        question.wrongStreak = wrongStreak;
        question.inWrongBook = inWrongBook;
        if (statsJson != null) {
            question.statsJson = JsonParser.parseString(statsJson).getAsJsonObject();
        }
        return question;
    }

    @Test
    public void build_mergesMetadataAndOmitsDefaultFields() {
        List<ProgressBackup.Question> questions = new ArrayList<>();
        questions.add(question("q1", true, false, 2, true, "{\"weight\":0.8}"));
        questions.add(question("q2", false, true, 0, false, null));

        String raw = ProgressBackup.build("uuid-1", "bank-1", "题库A", 1730000000000L,
                "1.0.0", 1.25, -0.5, 42, questions);

        JsonObject json = JsonParser.parseString(raw).getAsJsonObject();
        assertEquals(ProgressBackup.VERSION, json.get("version").getAsInt());
        assertEquals(1, json.get("version").getAsInt());
        assertEquals(1730000000000L, json.get("exported_at").getAsLong());
        assertEquals("1.0.0", json.get("app_version").getAsString());
        assertFalse(json.has("exportedAt"));
        assertFalse(json.has("appVersion"));
        assertFalse(json.has("questionCount"));
        assertFalse(json.has("manifest_version"));

        JsonObject bank = json.getAsJsonObject("bank");
        assertEquals("uuid-1", bank.get("uuid").getAsString());
        assertEquals("bank-1", bank.get("bank_id").getAsString());
        assertEquals("题库A", bank.get("name").getAsString());

        JsonObject ai = json.getAsJsonObject("ai");
        assertEquals(1.25, ai.get("a").getAsDouble(), 0.0001);
        assertEquals(-0.5, ai.get("b").getAsDouble(), 0.0001);
        assertEquals(42, ai.get("samples").getAsInt());

        JsonObject first = json.getAsJsonArray("questions").get(0).getAsJsonObject();
        assertEquals("q1", first.get("question_id").getAsString());
        assertEquals(0.8, first.getAsJsonObject("stats_json").get("weight").getAsDouble(), 0.0001);
        assertTrue(first.get("sequential_done").getAsBoolean());
        assertEquals(2, first.get("wrong_streak").getAsInt());
        assertTrue(first.get("in_wrong_book").getAsBoolean());
        // 默认值不输出
        assertFalse(first.has("weighted_done"));
        assertFalse(first.has("id"));
        assertFalse(first.has("stats"));

        JsonObject second = json.getAsJsonArray("questions").get(1).getAsJsonObject();
        assertTrue(second.get("weighted_done").getAsBoolean());
        assertFalse(second.has("sequential_done"));
        assertFalse(second.has("wrong_streak"));
        assertFalse(second.has("in_wrong_book"));
        assertFalse(second.has("stats_json"));
    }

    @Test
    public void parse_roundTripsSingleFileBackup() {
        String raw = "{\"version\":1,\"exported_at\":1730000000000,\"app_version\":\"1.0.0\","
                + "\"bank\":{\"uuid\":\"u1\",\"bank_id\":\"b1\",\"name\":\"题库\"},"
                + "\"ai\":{\"a\":1.0,\"b\":0.0,\"samples\":7},"
                + "\"questions\":[{\"question_id\":\"q1\",\"sequential_done\":true,"
                + "\"wrong_streak\":1,\"in_wrong_book\":true,"
                + "\"stats_json\":{\"weight\":0.5}},{\"question_id\":\"q2\"}]}";

        ProgressBackup.Backup backup = ProgressBackup.parse(raw);

        assertEquals("u1", backup.uuid);
        assertEquals("b1", backup.bankId);
        assertEquals("题库", backup.name);
        assertEquals(1730000000000L, backup.exportedAt);
        assertEquals("1.0.0", backup.appVersion);
        assertEquals(7, backup.ai.samples);
        assertEquals(2, backup.questions.size());
        ProgressBackup.Question first = backup.questions.get(0);
        assertEquals("q1", first.questionId);
        assertTrue(first.sequentialDone);
        assertEquals(1, first.wrongStreak);
        assertTrue(first.inWrongBook);
        assertEquals(0.5, first.statsJson.get("weight").getAsDouble(), 0.0001);
        assertNull(backup.questions.get(1).statsJson);
        assertFalse(backup.questions.get(1).inWrongBook);
    }

    @Test
    public void wrongStreakAndWrongBookAreIndependent() {
        // 正常模式答对后连错清零，但仍留在错题本中。
        List<ProgressBackup.Question> questions = new ArrayList<>();
        questions.add(question("q1", true, false, 0, true, null));
        String raw = ProgressBackup.build("uuid-1", "bank-1", "题库A", 1L,
                "1.0.0", null, null, null, questions);
        JsonObject item = JsonParser.parseString(raw).getAsJsonObject()
                .getAsJsonArray("questions").get(0).getAsJsonObject();
        assertFalse(item.has("wrong_streak"));
        assertTrue(item.get("in_wrong_book").getAsBoolean());

        ProgressBackup.Backup parsed = ProgressBackup.parse(raw);
        assertEquals(0, parsed.questions.get(0).wrongStreak);
        assertTrue(parsed.questions.get(0).inWrongBook);

        // 连错大于 0 时即便缺少 in_wrong_book 也按错题本成员兜底。
        ProgressBackup.Backup fallback = ProgressBackup.parse(
                "{\"version\":1,\"bank\":{\"uuid\":\"u1\"},"
                        + "\"questions\":[{\"question_id\":\"q1\",\"wrong_streak\":2}]}");
        assertEquals(2, fallback.questions.get(0).wrongStreak);
        assertTrue(fallback.questions.get(0).inWrongBook);
    }

    @Test
    public void parse_toleratesUnknownFieldsAndBadAiBlock() {
        String raw = "{\"version\":1,\"fu\":\"bar\",\"bank\":{\"uuid\":\"u1\"},"
                + "\"ai\":{\"a\":\"x\"},\"questions\":[{\"question_id\":\"q1\",\"unknown\":1}]}";

        ProgressBackup.Backup backup = ProgressBackup.parse(raw);

        assertNull(backup.ai);
        assertNull(backup.bankId);
        assertEquals(1, backup.questions.size());
    }

    @Test
    public void parse_rejectsInvalidBackups() {
        // 缺少 version 或非当前版本均拒绝
        assertRejected("{\"bank\":{\"uuid\":\"u1\"},\"questions\":[{\"question_id\":\"q1\"}]}");
        assertRejected("{\"version\":2,\"bank\":{\"uuid\":\"u1\"},\"questions\":[{\"question_id\":\"q1\"}]}");
        // 缺题库 uuid：uuid 已成为必备身份
        assertRejected("{\"version\":1,\"bank\":{\"bank_id\":\"b1\"},\"questions\":[{\"question_id\":\"q1\"}]}");
        assertRejected("{\"version\":1,\"bank\":{},\"questions\":[{\"question_id\":\"q1\"}]}");
        // 缺逐题进度 / 全部条目无效（旧 id 字段不再识别）
        assertRejected("{\"version\":1,\"bank\":{\"uuid\":\"u1\"}}");
        assertRejected("{\"version\":1,\"bank\":{\"uuid\":\"u1\"},\"questions\":[]}");
        assertRejected("{\"version\":1,\"bank\":{\"uuid\":\"u1\"},\"questions\":[{}]}");
        assertRejected("{\"version\":1,\"bank\":{\"uuid\":\"u1\"},\"questions\":[{\"id\":\"q1\"}]}");
        // 非 JSON / 空
        assertRejected("[]");
        assertRejected("not-json");
        assertRejected(null);
        assertRejected("   ");
    }

    @Test
    public void build_and_parse_roundTripsPersonalization() {
        List<ProgressBackup.Question> questions = new ArrayList<>();
        questions.add(question("q1", true, false, 1, true, null));
        double[] weights = {0.1, -0.2, 0.3, 0.4, 0.5, -0.6, 0.7, 0.8, 0.9};
        Map<String, Double> groups = new LinkedHashMap<>();
        groups.put("k:第一章", 0.25);
        String raw = ProgressBackup.build("uuid-1", "bank-1", "题库A", 1730000000000L,
                "1.0.0", 1.1, -0.2, 88, weights, groups, questions);

        ProgressBackup.Backup backup = ProgressBackup.parse(raw);
        assertTrue(backup.ai != null);
        assertEquals(88, backup.ai.samples);
        assertEquals(9, backup.ai.weights.length);
        assertEquals(0.3, backup.ai.weights[2], 1e-9);
        assertEquals(0.25, backup.ai.groups.get("k:第一章"), 1e-9);
    }

    @Test
    public void build_rejectsMissingUuid() {
        List<ProgressBackup.Question> questions = new ArrayList<>();
        questions.add(question("q1", true, false, 0, false, null));
        try {
            ProgressBackup.build("  ", "bank-1", "题库", 0L, null, null, null, null, questions);
            fail("没有 uuid 的题库不应允许备份");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void assertRejected(String raw) {
        try {
            ProgressBackup.parse(raw);
            fail("应拒绝无效备份: " + raw);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
