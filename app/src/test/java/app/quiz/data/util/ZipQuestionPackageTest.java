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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ZipQuestionPackageTest {

    private static final String VALID_MANIFEST =
            "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"u-1\",\"path\":\"questions.json\"}";
    private static final String VALID_MANIFEST_V1 =
            "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"u-1\",\"path\":\"questions.json\"}";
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
        assertEquals("u-1", p.manifest.uuid);
        assertEquals("questions.json", p.manifest.questionsPath);
        assertEquals("我的题库", p.manifest.name);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void acceptsDotSlashPrefixedEntryNamesAndPath() throws Exception {
        // 复现：部分打包工具写入 "./" 前缀，manifest path 也写成 "./questions.json"。
        // 端侧必须把条目名与 path 都归一化，否则会被判为“不支持的条目”。
        String manifest =
                "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"u-1\",\"path\":\"./questions.json\"}";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "./questions.json", QUESTION_JSON });
        entries.add(new String[] { "./images/", "" });
        entries.add(new String[] { "./images/q1.png", "img" });
        entries.add(new String[] { "./manifest.json", manifest });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNotNull(p.questionsJson);
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertEquals("./questions.json", p.manifest.questionsPath);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void acceptsAbsoluteAndParentPrefixes() throws Exception {
        // 不同打包工具可能写入 "/" 或 "../" 前缀，端侧需归一化后与 path 对齐。
        assertParsesWithPrefix("/", "/questions.json");
        assertParsesWithPrefix("../", "../questions.json");
    }

    private static void assertParsesWithPrefix(String prefix, String manifestPath) throws Exception {
        String manifest = "{\"manifest_version\":1,\"name\":\"我的题库\",\"uuid\":\"u-1\",\"path\":\""
                + manifestPath + "\"}";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { prefix + "questions.json", QUESTION_JSON });
        entries.add(new String[] { prefix + "images/", "" });
        entries.add(new String[] { prefix + "images/q1.png", "img" });
        entries.add(new String[] { prefix + "manifest.json", manifest });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNotNull(p.questionsJson);
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertEquals(manifestPath, p.manifest.questionsPath);
        assertEquals(1, p.images.size());
        assertTrue(p.images.containsKey("images/q1.png"));
    }

    @Test
    public void parsesManifestVersionOneWithUuid() throws Exception {
        ZipQuestionPackage p = ZipQuestionPackage.parse(
                buildQuestionZip(QUESTION_JSON, VALID_MANIFEST_V1));
        assertEquals(Integer.valueOf(1), p.manifest.manifestVersion);
        assertEquals("u-1", p.manifest.uuid);
        assertEquals("questions.json", p.manifest.questionsPath);
    }

    @Test
    public void rejectsWhenManifestVersionUnsupported() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":2,\"name\":\"题库A\",\"uuid\":\"u-1\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("manifest_version"));
        }
    }

    @Test
    public void rejectsWhenManifestPathMissesEntries() throws Exception {
        // 清单 path 指向的文件在包内不存在时整包拒绝
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"other.json\"}");
        try {
            ZipQuestionPackage.parse(zip);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("path"));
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
    public void rejectsWhenNameMissing() throws Exception {
        byte[] zip = buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"uuid\":\"u-1\"}");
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
                new String[] { "manifest.json", VALID_MANIFEST }), "不支持的条目");
    }

    @Test
    public void rejectsWhenQuestionsMissing() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "images/", "" },
                new String[] { "images/q1.png", "img" },
                new String[] { "manifest.json", VALID_MANIFEST }), "questions.json");
    }

    @Test
    public void rejectsWhenImagesDirMissing() throws Exception {
        assertRejected(Arrays.asList(
                new String[] { "questions.json", QUESTION_JSON },
                new String[] { "manifest.json", VALID_MANIFEST }), "images/");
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
        String qid = "0123456789ab";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".png", "a" });
        entries.add(new String[] { "images/" + qid + ".jpg", "b" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals(2, p.images.size());
        assertTrue(p.hasImageConflict(qid));
        assertNull(p.getImageForQuestion(qid, "images/" + qid + ".png"));
    }

    @Test
    public void acceptsStableQuestionIdAndCandidateList() throws Exception {
        // 图片文件名跟随题目固定 ID（12 位英文数字）；候选列表用于合并导入时兼容库内旧 ID 与包内新 ID
        String stableId = "Ab12Cd34Ef56";
        String contentHash = "0123456789ab";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "images/" + stableId + ".png", "stable" });
        entries.add(new String[] { "images/" + contentHash + ".png", "hash" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));

        assertArrayEquals("stable".getBytes(StandardCharsets.UTF_8),
                p.getImageForQuestion(stableId, stableId + ".png"));
        assertArrayEquals("hash".getBytes(StandardCharsets.UTF_8),
                p.getImageForQuestion(Arrays.asList("missing", contentHash), contentHash + ".png"));
        // 文件名主干必须与候选 ID 完全一致
        assertNull(p.getImageForQuestion(stableId, contentHash + ".png"));
    }

    @Test
    public void rejectsCaseConflictingEntries() throws Exception {
        // 大小写冲突的同名条目应被拒绝（避免条目覆盖攻击）
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/0123456789ab.png", "a" });
        entries.add(new String[] { "images/0123456789AB.png", "b" });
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
    public void acceptsManifestPathWithDotSlashPrefix() throws Exception {
        // 清单 path 允许 ./ 前缀，实际条目名为去掉前缀后的相对路径
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "驾考题库.json", QUESTION_JSON });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"./驾考题库.json\"}" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals(QUESTION_JSON, p.questionsJson);
        assertEquals("./驾考题库.json", p.manifest.questionsPath);
    }

    @Test
    public void acceptsManifestPathInSubDirectory() throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "data/", "" });
        entries.add(new String[] { "data/questions.json", QUESTION_JSON });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"data/questions.json\"}" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals(QUESTION_JSON, p.questionsJson);
    }

    @Test
    public void defaultsToQuestionsJsonWhenPathAbsent() throws Exception {
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildQuestionZip(QUESTION_JSON,
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\"}"));
        assertEquals(QUESTION_JSON, p.questionsJson);
    }

    @Test
    public void rejectsUnsafeManifestPath() throws Exception {
        // 开头的 "../"、"/" 前缀已合法（见 acceptsAbsoluteAndParentPrefixes）；
        // 这里只保留中段穿越与语义非法的 path，仍应被拒绝且报错含 "path"。
        for (String path : new String[] { "images/q1.png", "manifest.json",
                "a/./b.json", "a/../b.json" }) {
            byte[] zip = buildQuestionZip(QUESTION_JSON,
                    "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                            + "\"path\":\"" + path + "\"}");
            try {
                ZipQuestionPackage.parse(zip);
                fail("expected IOException for path " + path);
            } catch (IOException e) {
                assertTrue(path, e.getMessage().contains("path"));
            }
        }
    }

    @Test
    public void acceptsCustomImagesDirectoryAndBothReferenceForms() throws Exception {
        // 图片目录完全由 manifest 的 images 指定，引用支持文件名与完整路径两种写法
        String qid = "0123456789ab";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "题库.json", "[]" });
        entries.add(new String[] { "pics/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"./题库.json\",\"images\":\"./pics/\"}" });
        entries.add(new String[] { "pics/" + qid + ".png", "img" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));

        byte[] expected = "img".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(expected, p.getImageForQuestion(qid, qid + ".png"));
        assertArrayEquals(expected, p.getImageForQuestion(qid, "pics/" + qid + ".png"));
        assertNull(p.getImageForQuestion(qid, "images/" + qid + ".png"));
    }

    @Test
    public void acceptsNestedImagesDirectory() throws Exception {
        String qid = "0123456789ab";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "data/", "" });
        entries.add(new String[] { "data/questions.json", "[]" });
        entries.add(new String[] { "assets/", "" });
        entries.add(new String[] { "assets/pics/", "" });
        entries.add(new String[] { "assets/pics/" + qid + ".png", "img" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"data/questions.json\",\"images\":\"assets/pics\"}" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertArrayEquals("img".getBytes(StandardCharsets.UTF_8),
                p.getImageForQuestion(qid, qid + ".png"));
    }

    @Test
    public void acceptsBareImageReferenceInDefaultDirectory() throws Exception {
        String qid = "0123456789ab";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "images/" + qid + ".jpg", "img" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertArrayEquals("img".getBytes(StandardCharsets.UTF_8),
                p.getImageForQuestion(qid, qid + ".jpg"));
    }

    @Test
    public void rejectsImageDirectoryOutsideManifest() throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "pics/", "" });
        entries.add(new String[] { "other/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"questions.json\",\"images\":\"pics\"}" });
        assertRejected(entries, "不支持的目录");
    }

    @Test
    public void rejectsUnsafeImagesPath() throws Exception {
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"questions.json\",\"images\":\"../pics\"}" });
        assertRejected(entries, "images");
    }

    @Test
    public void findImagePathByQuestionId_matchesById() throws Exception {
        // 题目 JSON 未声明 image 字段时，按题目 id 自动配对：图片名主干 = 题目 id
        String qid = "Ab12Cd34Ef56";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".jpg", "img" });
        entries.add(new String[] { "images/zzzzzzzzzzzz.png", "x" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals("images/" + qid + ".jpg", p.findImagePathByQuestionId(qid));
    }

    @Test
    public void findImagePathByQuestionId_returnsNullWhenNoMatch() throws Exception {
        String qid = "Ab12Cd34Ef56";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/zzzzzzzzzzzz.png", "x" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertNull(p.findImagePathByQuestionId(qid));
        assertNull(p.findImagePathByQuestionId(null));
    }

    @Test
    public void findImagePathByQuestionId_returnsNullOnConflict() throws Exception {
        // 同 id 多张图已被标记冲突，自动配对按无图降级，避免取错
        String qid = "Ab12Cd34Ef56";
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
        String qid = "Ab12Cd34Ef56";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "questions.json", "[]" });
        entries.add(new String[] { "images/", "" });
        entries.add(new String[] { "manifest.json", VALID_MANIFEST });
        entries.add(new String[] { "images/" + qid + ".txt", "notimage" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        // 扩展名不受支持 → 不命中
        assertNull(p.findImagePathByQuestionId(qid));
        // id 不合法（长度不对或含非法字符）→ 不命中
        assertNull(p.findImagePathByQuestionId("short"));
        assertNull(p.findImagePathByQuestionId("Ab12Cd34Ef56!"));
    }

    @Test
    public void findImagePathByQuestionId_worksWithCustomImagesDir() throws Exception {
        String qid = "Ab12Cd34Ef56";
        List<String[]> entries = new ArrayList<>();
        entries.add(new String[] { "题库.json", "[]" });
        entries.add(new String[] { "pics/", "" });
        entries.add(new String[] { "manifest.json",
                "{\"manifest_version\":1,\"name\":\"题库A\",\"uuid\":\"u-1\","
                        + "\"path\":\"./题库.json\",\"images\":\"./pics/\"}" });
        entries.add(new String[] { "pics/" + qid + ".png", "img" });
        ZipQuestionPackage p = ZipQuestionPackage.parse(buildZip(entries));
        assertEquals("pics/" + qid + ".png", p.findImagePathByQuestionId(qid));
    }
}
