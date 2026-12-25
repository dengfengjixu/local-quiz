package app.quiz.data.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ZipQuestionPackageTest {
    private static final String VALID_UUID = "3f8a1c2e-6b4d-4f7a-9e21-7c5d0a9b3e64";
    private static final String VALID_MANIFEST =
            "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"" + VALID_UUID + "\"}";
    private static final String QUESTION_JSON =
            "[{\"id\":\"q1\",\"type\":\"single\",\"stem\":\"s\",\"options\":[\"a\"],\"answer\":[\"a\"]}]";

    private static byte[] buildZip(List<String[]> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (String[] e : entries) {
            ZipEntry entry = new ZipEntry(e[0]);
            zos.putNextEntry(entry);
            zos.write(e[1].getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    private static byte[] buildQuestionZip(String questionsJson, String manifestJson) throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", questionsJson });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "images/q1.png", "img" });
        if (manifestJson != null) {
            entries.add(new String[] { "manifest.json", manifestJson });
        }
        return buildZip(entries);
    }

    private static void assertRejected(List<String[]> entries, String messagePart) throws Exception {
        try {
            ZipQuestionPackage.parse(buildZip(entries));
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(messagePart));
        }
    }

    @Test
    public void parsesQuestionAndManifest() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON, VALID_MANIFEST);
        ZipQuestionPackage p = ZipQuestionPackage.parse(zip);
        assertNotNull(p.questionsJson);
        assertNotNull(p.manifest);
        assertEquals(Integer.valueOf(1), p.manifest.manifestVersion);
        assertEquals(VALID_UUID, p.manifest.uuid);
        assertEquals("我的题库", p.manifest.name);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void acceptsDotSlashPrefixedEntryNames() throws Exception {
        // 部分打包工具会写入 "./" 前缀，端侧需归一化后按约定分类
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "./questions.json", QUESTION_JSON });
        entries.add(new String[] { "./images/", "" });
        entries.add(new String[] { "./images/q1.png", "img" });
        entries.add(new String[] { "./manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNotNull(p.questionsJson);
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void acceptsAbsoluteAndParentPrefixes() throws Exception {
        // 不同打包工具可能写入 "/" 或 "../" 前缀，端侧需归一化
        assertParsesWithPrefix("/");
        assertParsesWithPrefix("../");
    }

    private static void assertParsesWithPrefix(String prefix) throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { prefix + "questions.json", QUESTION_JSON });
        entries.add(new String[] { prefix + "images/", "" });
        entries.add(new String[] { prefix + "images/q1.png", "img" });
        entries.add(new String[] { prefix + "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNotNull(p.questionsJson);
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void rejectsManifestWithLegacyPathAndImagesFields() throws Exception {
        // 旧规范 path / images 字段已不再支持，出现即整包拒绝
        String manifest = "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"" + VALID_UUID + "\","
                + "\"path\":\"other.json\",\"images\":\"pics\"}";
        try {
            ZipQuestionPackage.parse(buildQuestionZip(QUESTION_JSON, manifest));
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("path"));
        }
    }

    @Test
    public void rejectsWhenManifestVersionUnsupported() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":2,\"name\":\"题库A\",\"uuid\":\"" + VALID_UUID + "\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("manifest_version"));
        }
    }

    @Test
    public void rejectsWhenManifestMissing() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON, null);
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("manifest.json"));
        }
    }

    @Test
    public void rejectsWhenManifestMalformed() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON, "this-is-not-json");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("manifest_version"));
        }
    }

    @Test
    public void rejectsLegacyManifestWithoutUuid() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"schemaVersion\":2,\"name\":\"题库A\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("manifest_version"));
        }
    }

    @Test
    public void rejectsWhenUuidMissing() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"name\":\"题库A\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("uuid"));
        }
    }

    @Test
    public void rejectsWhenUuidNotV4() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("UUIDv4"));
        }
    }

    @Test
    public void acceptsUppercaseUuidV4() throws Exception {
        String upper = VALID_UUID.toUpperCase(Locale.ROOT);
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"" + upper + "\"}");
        ZipQuestionPackage parsed = ZipQuestionPackage.parse(zip);
        assertEquals(upper, parsed.manifest.uuid);
    }

    @Test
    public void rejectsWhenNameMissing() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"uuid\":\"" + VALID_UUID + "\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("name"));
        }
    }

    @Test
    public void rejectsLegacyProgressQzEntry() throws Exception {
        // 旧格式题库包携带 progress.qz，已不再兼容，整包拒绝
        assertRejected(Arrays.asList(
                new String[] { "questions.json", QUESTION_JSON },
                new String[] { "images/", "" },
                new String[] { "manifest.json", VALID_MANIFEST },
                new String[] { "progress.qz", "{}" }), "不支持的条目");
    }

    @Test
    public void rejectsLegacyQuestionsQzEntry() throws Exception {
        // 非当前格式的 questions.qz 条目名不被接受
        assertRejected(Arrays.asList(
                new String[] { "questions.qz", QUESTION_JSON },
                new String[] { "images/", "" },
                new String[] { "manifest.json", VALID_MANIFEST }), "questions.json");
    }

    @Test
    public void rejectsWhenQuestionsMissing() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "images/", "" },
                new String[] { "images/q1.png", "img" },
                new String[] { "manifest.json", VALID_MANIFEST }), "questions.json");
    }

    @Test
    public void acceptsWhenImagesDirMissing() throws Exception {
        // images 目录不再强制要求
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", QUESTION_JSON });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertTrue(p.images.isEmpty());
    }

    @Test
    public void acceptsEmptyImagesDir() throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", QUESTION_JSON });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertTrue(p.images.isEmpty());
    }

    @Test
    public void rejectsSubDirectoryQuestions() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "data/", "" },
                new String[] { "data/questions.json", QUESTION_JSON },
                new String[] { "manifest.json", VALID_MANIFEST }), "不支持的目录");
    }

    @Test
    public void rejectsCustomImagesDirectory() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "questions.json", QUESTION_JSON },
                new String[] { "pics/", "" },
                new String[] { "pics/q1.png", "img" },
                new String[] { "manifest.json", VALID_MANIFEST }), "不支持的目录");
    }

    @Test
    public void rejectsUnsafePath() throws Exception {
        // 中段 ".." 属于真正的路径穿越，仍应拒绝；开头的 "../" 前缀已在解析时归一化放行。
        assertRejected(Arrays.asList(
                new String[] { "questions.json", "[]" },
                new String[] { "images/", "" },
                new String[] { "manifest.json", VALID_MANIFEST },
                new String[] { "sub/../escape.png", "img" }), "不安全");
    }

    @Test
    public void rejectsNestedImages() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "questions.json", "[]" },
                new String[] { "images/", "" },
                new String[] { "manifest.json", VALID_MANIFEST },
                new String[] { "images/quiz/q1.png", "img" }), "不支持的条目");
    }

    @Test
    public void rejectsMacOsxEntries() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "questions.json", "[]" },
                new String[] { "images/", "" },
                new String[] { "manifest.json", VALID_MANIFEST },
                new String[] { "__MACOSX/", "" },
                new String[] { "__MACOSX/._q1.png", "x" }), "不支持的目录");
    }

    @Test
    public void conflictedImageIdsDegradeGracefully() throws Exception {
        // 同一题 ID 多张图：解析不阻断，仅标记冲突并按无图降级
        String qid = "01234567";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".png", "a" });
        entries.add(new String[] { "images/" + qid + ".jpg", "b" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals(2, p.images.size());
        assertTrue(p.hasImageConflict(qid));
        assertNull(p.findImagePathByQuestionId(qid));
    }

    @Test
    public void findsImageByStableQuestionId() throws Exception {
        // 图片文件名跟随题目固定 ID（8 位英文数字）
        String stableId = "Ab12Cd34";
        String contentHash = "01234567";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "images/" + stableId + ".png", "stable" });
        entries.add(new String[] { "images/" + contentHash + ".png", "hash" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));

        String stablePath = p.findImagePathByQuestionId(stableId);
        assertEquals("images/" + stableId + ".png", stablePath);
        assertArrayEquals("stable".getBytes(StandardCharsets.UTF_8), p.getImage(stablePath));
        String hashPath = p.findImagePathByQuestionId(contentHash);
        assertEquals("images/" + contentHash + ".png", hashPath);
        assertArrayEquals("hash".getBytes(StandardCharsets.UTF_8), p.getImage(hashPath));
        assertNull(p.getImage("images/missing.png"));
        assertNull(p.getImage(null));
    }

    @Test
    public void rejectsCaseConflictingEntries() throws Exception {
        // 大小写冲突的同名条目应被拒绝（避免条目覆盖攻击）
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/0123456a.png", "a" });
        entries.add(new String[] { "images/0123456A.png", "b" });
        try {
            ZipQuestionPackage.parse(buildZip(entries));
            fail("expected IOException for case-conflicting entry");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("冲突"));
        }
    }

    @Test
    public void keepsQuestionsJsonVerbatim() throws Exception {
        String json = "[{\"id\":\"q1\",\"type\":\"single\",\"stem\":\"hello\",\"options\":[\"a\",\"b\"],\"answer\":[\"a\"]}]";
        byte[] zip = buildQuestionZip(json, VALID_MANIFEST);
        ZipQuestionPackage p = ZipQuestionPackage.parse(zip);
        assertEquals(json, p.questionsJson);
    }

    @Test
    public void findImagePathByQuestionId_matchesById() throws Exception {
        // 图片按题目 id 自动配对：图片名主干 = 题目 id
        String qid = "Ab12Cd34";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".jpg", "img" });
        entries.add(new String[] { "images/zzzzzzzz.png", "x" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals("images/" + qid + ".jpg", p.findImagePathByQuestionId(qid));
    }

    @Test
    public void findImagePathByQuestionId_returnsNullWhenNoMatch() throws Exception {
        String qid = "Ab12Cd34";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/zzzzzzzz.png", "x" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNull(p.findImagePathByQuestionId(qid));
        assertNull(p.findImagePathByQuestionId(null));
    }

    @Test
    public void findImagePathByQuestionId_returnsNullOnConflict() throws Exception {
        // 同 id 多张图已被标记冲突，自动配对按无图降级，避免取错
        String qid = "Ab12Cd34";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".jpg", "a" });
        entries.add(new String[] { "images/" + qid + ".png", "b" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertTrue(p.hasImageConflict(qid));
        assertNull(p.findImagePathByQuestionId(qid));
    }

    @Test
    public void findImagePathByQuestionId_skipsIllegalIdAndUnsupportedExt() throws Exception {
        String qid = "Ab12Cd34";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".txt", "notimage" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        // 扩展名不受支持 → 不命中
        assertNull(p.findImagePathByQuestionId(qid));
        // id 不合法（长度不对、含非法字符或旧 12 位 ID）→ 不命中
        assertNull(p.findImagePathByQuestionId("short"));
        assertNull(p.findImagePathByQuestionId("Ab12Cd34!"));
        assertNull(p.findImagePathByQuestionId("Ab12Cd34Ef56"));
    }
}
