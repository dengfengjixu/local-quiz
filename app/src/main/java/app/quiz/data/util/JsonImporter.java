package app.quiz.data.util;

import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.repository.QuestionImageStore;

/**
 * 题库 JSON 流式解析与导入：JsonReader 流式读取、归一化并跳过无效条目；
 * 题目 ID 必须为源文件 id（8 位字母数字）；按内容指纹去重（幂等）；
 * 覆盖式导入单事务删旧+bulkAdd，mergeQuestions 保留旧题仅追加新题。
 */
public final class JsonImporter {
    private static final String TAG = "JsonImporter";

    private final QuestionDao questionDao;
    private final QuestionImageStore imageStore;
    private final com.google.gson.Gson gson = new com.google.gson.Gson();

    public JsonImporter(QuestionDao questionDao, QuestionImageStore imageStore) {
        this.questionDao = questionDao;
        this.imageStore = imageStore;
    }

    /** 覆盖式导入；调用方需在事务提交后调用 {@link ImportResult#commitImages()}。 */
    public ImportResult importQuestions(String bankId, String jsonStr) throws IOException {
        return importQuestions(bankId, jsonStr, null);
    }

    /** 覆盖式导入；imagePackage 为 null 时表示纯文本题目。 */
    public ImportResult importQuestions(String bankId, String jsonStr,
            ZipQuestionPackage imagePackage) throws IOException {
        return runImport(bankId, jsonStr, true, imagePackage);
    }

    /** 合并导入：保留旧题，按内容哈希跳过重复题。 */
    public ImportResult mergeQuestions(String bankId, String jsonStr) throws IOException {
        return mergeQuestions(bankId, jsonStr, null);
    }

    /** 合并导入；重复题保持本地题目与图片不变，仅保存新增题图片。 */
    public ImportResult mergeQuestions(String bankId, String jsonStr, ZipQuestionPackage imagePackage)
            throws IOException {
        return runImport(bankId, jsonStr, false, imagePackage);
    }

    /** 导入核心：归一化 → 稳定 ID 校验 → 同库去重 → 分批写入；replacing=true 先清空该题库。 */
    private ImportResult runImport(String bankId, String jsonStr, boolean replacing,
            ZipQuestionPackage imagePackage) throws IOException {
        int imported = 0;
        int invalid = 0;
        int duplicated = 0;

        // 图片引用暂存，解析成功后再统一落盘。
        List<QuestionEntity> toInsert = new ArrayList<>();
        Map<String, String> imageRefs = new HashMap<>();
        Map<String, List<String>> imageKeys = new HashMap<>();
        // 合并模式下重复题的图片引用：仅在包里带图时覆盖本地图片，题目与进度保持不动。
        Map<String, String> duplicateImageRefs = new HashMap<>();
        Map<String, List<String>> duplicateImageKeys = new HashMap<>();
        // 去重按内容指纹而非 ID，重复导入幂等
        Set<String> seenContentHashes = new HashSet<>();
        // 文件内稳定 ID 唯一性：同 ID 不同内容视为无效条目，避免相互覆盖
        Set<String> seenStableIds = new HashSet<>();
        // 内容指纹 → 库内（或本文件已导入）题目 ID，用于重复题补图
        Map<String, String> idByContentHash = new HashMap<>();
        if (!replacing) {
            List<QuestionDao.ContentHashRow> existing = questionDao.getContentHashRows(bankId);
            if (existing != null) {
                for (QuestionDao.ContentHashRow row : existing) {
                    if (row == null || row.contentHash == null || row.contentHash.isEmpty()) {
                        continue;
                    }
                    seenContentHashes.add(row.contentHash);
                    idByContentHash.put(row.contentHash, row.id);
                }
            }
        }

        try (JsonReader reader = new JsonReader(new StringReader(jsonStr))) {
            reader.beginArray();
            while (reader.hasNext()) {
                JsonElement el = gson.fromJson(reader, JsonElement.class);
                if (el == null || el.isJsonNull() || !el.isJsonObject()) {
                    invalid++;
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();

                String content = getAsString(obj, "question");
                if (content == null || content.trim().isEmpty()) {
                    invalid++;
                    continue;
                }

                List<String> optionsRaw = getAsStringList(obj, "options");
                JsonElement answerEl = obj.get("answer");
                String category = getAsString(obj, "category");
                String chapter = getAsString(obj, "chapter");
                String explain = getAsString(obj, "explain");

                QuestionNormalizer.NormalizedItem item = QuestionNormalizer.buildNormalizedItem(content, optionsRaw,
                        toJsonAnswer(answerEl), category);
                if (item == null) {
                    invalid++;
                    continue;
                }

                QuestionNormalizer.NormalizedForId nid = QuestionNormalizer.normalizeForId(
                        item.content, item.type, item.options, item.answer);
                String contentHash = QuestionNormalizer.generateContentHash(
                        nid.questionText, nid.options, nid.type.isEmpty() ? item.type : nid.type, nid.answer);
                String sourceId = getAsString(obj, "id");
                String id = QuestionNormalizer.normalizeStableId(sourceId);
                if (id == null) {
                    Log.w(TAG, "题目 id 缺失或不合法：" + sourceId);
                    invalid++;
                    continue;
                }

                if (seenContentHashes.contains(contentHash)) {
                    duplicated++;
                    String existingId = idByContentHash.get(contentHash);
                    if (!replacing && imagePackage != null && existingId != null) {
                        // 按候选 id 自动配对：库内旧 id 与包内新 id 都可能命名图片
                        String dupRef = resolveAutoImageRef(imagePackage, Arrays.asList(existingId, id));
                        if (dupRef != null) {
                            duplicateImageRefs.put(existingId, dupRef);
                            duplicateImageKeys.put(existingId, Arrays.asList(existingId, id));
                        }
                    }
                    continue;
                }
                // 同一文件内同 ID 不同内容：相互覆盖会丢题，按无效条目跳过
                if (!seenStableIds.add(id)) {
                    invalid++;
                    continue;
                }
                seenContentHashes.add(contentHash);
                idByContentHash.put(contentHash, id);

                String answerStored = serializeAnswer(item.answer, item.type);
                String optionsJson = gson.toJson(item.options);
                String imageRef = resolveAutoImageRef(imagePackage, Arrays.asList(id));
                if (imageRef != null) {
                    imageRefs.put(id, imageRef);
                    imageKeys.put(id, Arrays.asList(id));
                }

                QuestionEntity entity = new QuestionEntity(
                        id, bankId, item.content, optionsJson, answerStored, item.type, item.category);
                entity.contentHash = contentHash;
                entity.chapter = chapter == null || chapter.trim().isEmpty() ? null : chapter.trim();
                entity.explain = explain == null ? null : explain.trim();
                toInsert.add(entity);
                imported++;
            }
            reader.endArray();
        }

        if (invalid > 0 || duplicated > 0) {
            Log.i(TAG, "runImport: imported=" + imported + " duplicated=" + duplicated
                    + " invalid=" + invalid + " replacing=" + replacing);
        }

        // 图片先写暂存区，数据库事务提交后再切换正式目录；事务回滚时旧图不受影响。
        QuestionImageStore.ImageStaging staging =
                imagePackage == null ? null : imageStore.beginStaging(bankId);

        // 覆盖式先删旧题；合并式保留旧题。
        if (replacing) {
            questionDao.deleteByBankId(bankId);
        }
        for (QuestionEntity question : toInsert) {
            String imageRef = imageRefs.get(question.id);
            if (imageRef == null || staging == null) {
                continue;
            }
            List<String> keys = imageKeys.get(question.id);
            byte[] bytes = getValidImageBytes(imagePackage, keys, imageRef);
            if (bytes == null) {
                continue;
            }
            question.imagePath = staging.stage(question.id, bytes);
        }
        for (Map.Entry<String, String> entry : duplicateImageRefs.entrySet()) {
            byte[] bytes = getValidImageBytes(imagePackage, duplicateImageKeys.get(entry.getKey()),
                    entry.getValue());
            if (bytes == null) {
                continue;
            }
            String path = staging.stage(entry.getKey(), bytes);
            if (path != null) {
                questionDao.updateImagePath(bankId, entry.getKey(), path);
            }
        }
        if (!toInsert.isEmpty()) {
            // Room bulkInsert 单次 SQL 参数过多会触发 SQLite 限制（999 个变量），
            // 分批每 200 条提交一次。
            int batch = 200;
            for (int i = 0; i < toInsert.size(); i += batch) {
                int end = Math.min(i + batch, toInsert.size());
                questionDao.insertAll(toInsert.subList(i, end));
            }
        }
        // 题目内容变化，拼音索引失效，下次检索按需重建
        PinyinSearchIndex.invalidate(bankId);
        return new ImportResult(imported, duplicated, invalid, staging, replacing);
    }

    /**
     * 导入结果统计：imported=新增，duplicated=内容重复跳过，invalid=无效条目跳过。
     * 图片事务内只写暂存区，提交后 commitImages() 切换，回滚时 discardImages() 丢弃。
     */
    public static final class ImportResult {
        public final int imported;
        public final int duplicated;
        public final int invalid;
        private final QuestionImageStore.ImageStaging staging;
        private final boolean replaceImages;

        ImportResult(int imported, int duplicated, int invalid,
                QuestionImageStore.ImageStaging staging, boolean replaceImages) {
            this.imported = imported;
            this.duplicated = duplicated;
            this.invalid = invalid;
            this.staging = staging;
            this.replaceImages = replaceImages;
        }

        /** 事务提交后切换图片；无图片时为空操作。 */
        public void commitImages() {
            if (staging != null) {
                staging.commit(replaceImages);
            }
        }

        /** 事务回滚时丢弃暂存图片，正式目录不变。 */
        public void discardImages() {
            if (staging != null) {
                staging.discard();
            }
        }
    }

    /** 仅解析题目数组（不写库），用于指纹查重。 */
    public List<QuestionNormalizer.NormalizedItem> parseNormalized(String jsonStr) throws IOException {
        List<QuestionNormalizer.NormalizedItem> out = new ArrayList<>();
        try (JsonReader reader = new JsonReader(new StringReader(jsonStr))) {
            reader.beginArray();
            while (reader.hasNext()) {
                JsonElement el = gson.fromJson(reader, JsonElement.class);
                if (el == null || el.isJsonNull() || !el.isJsonObject())
                    continue;
                JsonObject obj = el.getAsJsonObject();
                String content = getAsString(obj, "question");
                if (content == null || content.trim().isEmpty())
                    continue;
                List<String> options = getAsStringList(obj, "options");
                JsonElement answerEl = obj.get("answer");
                String category = getAsString(obj, "category");
                QuestionNormalizer.NormalizedItem item = QuestionNormalizer.buildNormalizedItem(content, options,
                        toJsonAnswer(answerEl), category);
                if (item != null)
                    out.add(item);
            }
            reader.endArray();
        }
        return out;
    }

    /** 按候选 ID 依次在包内配对图片，返回首个命中的相对路径，无命中返回 null。 */
    private static String resolveAutoImageRef(ZipQuestionPackage imagePackage, List<String> candidateIds) {
        if (imagePackage == null || candidateIds == null) {
            return null;
        }
        for (String cid : candidateIds) {
            String path = imagePackage.findImagePathByQuestionId(cid);
            if (path != null && !path.isEmpty()) {
                return path;
            }
        }
        return null;
    }

    /** 同时校验同 ID 唯一性以及扩展名与真实内容的一致性。 */
    private static byte[] getValidImageBytes(ZipQuestionPackage imagePackage,
            List<String> questionIds, String imageRef) {
        byte[] bytes = imagePackage.getImage(imageRef);
        if (bytes == null || bytes.length == 0) {
            Log.w(TAG, "图片缺失或同 ID 多图冲突，questionIds=" + questionIds);
            return null;
        }
        String declaredExt = ZipQuestionPackage.getImageExtension(imageRef);
        String detectedExt = QuestionImageStore.detectImageExt(bytes);
        if (detectedExt == null || !detectedExt.equals(declaredExt)) {
            Log.w(TAG, "图片损坏或扩展名与内容不符，questionIds=" + questionIds);
            return null;
        }
        return bytes;
    }

    private static String getAsString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull())
            return null;
        if (el.isJsonPrimitive())
            return el.getAsString();
        return el.toString();
    }

    private static List<String> getAsStringList(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonArray())
            return new ArrayList<>();
        JsonArray arr = el.getAsJsonArray();
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement e : arr) {
            if (e == null || e.isJsonNull())
                continue;
            out.add(e.isJsonPrimitive() ? e.getAsString() : e.toString());
        }
        return out;
    }

    /** 将 JsonElement 转为 buildNormalizedItem 期望的 Boolean / List / String。 */
    private static Object toJsonAnswer(JsonElement el) {
        if (el == null || el.isJsonNull())
            return null;
        if (el.isJsonPrimitive()) {
            JsonPrimitive p = el.getAsJsonPrimitive();
            if (p.isBoolean())
                return p.getAsBoolean();
            return p.getAsString();
        }
        if (el.isJsonArray()) {
            List<Object> out = new ArrayList<>(el.getAsJsonArray().size());
            for (JsonElement e : el.getAsJsonArray()) {
                if (e == null || e.isJsonNull())
                    continue;
                if (e.isJsonPrimitive()) {
                    JsonPrimitive p = e.getAsJsonPrimitive();
                    if (p.isBoolean())
                        out.add(p.getAsBoolean());
                    else
                        out.add(p.getAsString());
                } else {
                    out.add(e.toString());
                }
            }
            return out;
        }
        return el.toString();
    }

    private static String serializeAnswer(Object answer, String type) {
        if ("judge".equals(type)) {
            return Boolean.TRUE.equals(answer) ? "true" : "false";
        }
        // multiple / single 已在归一化时为 String
        return String.valueOf(answer);
    }
}
