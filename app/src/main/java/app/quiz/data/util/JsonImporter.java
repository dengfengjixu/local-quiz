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
 * 题库 JSON 流式解析与导入。
 *
 * 与 TS src/db/questions.ts importQuestionsToBank 等价：
 * - Gson JsonReader 流式读取大数组，避免一次性加载到内存
 * - 归一化每条题目，无效条目跳过并计数
 * - 题目 ID 与内容指纹分离：优先使用题库源文件的 id（稳定标识，改题不变），
 *   缺省回退 QuestionNormalizer 计算的内容哈希，兼容旧题库包
 * - 同题库内按内容指纹去重：重复导入不会产生重复数据（幂等）
 * - 覆盖式导入：单事务删旧 + bulkAdd；合并式导入（mergeQuestions）：保留旧题，仅追加新题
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

    /**
     * 解析 JSON 数组并覆盖式导入到指定题库（先删旧再写入）。
     *
     * @return 导入结果；调用方需在数据库事务提交后调用 {@link ImportResult#commitImages()}
     */
    public ImportResult importQuestions(String bankId, String jsonStr) throws IOException {
        return importQuestions(bankId, jsonStr, null);
    }

    /** 覆盖式导入；imagePackage 为 null 时表示纯文本题目。 */
    public ImportResult importQuestions(String bankId, String jsonStr,
            ZipQuestionPackage imagePackage) throws IOException {
        return runImport(bankId, jsonStr, true, imagePackage);
    }

    /**
     * 追加合并导入：不删旧题，同题库内内容哈希相同的题目自动跳过。
     * 用于把外来题库并入用户已有的题库。
     */
    public ImportResult mergeQuestions(String bankId, String jsonStr) throws IOException {
        return mergeQuestions(bankId, jsonStr, null);
    }

    /** 合并导入；重复题保持本地题目与图片不变，仅保存新增题图片。 */
    public ImportResult mergeQuestions(String bankId, String jsonStr, ZipQuestionPackage imagePackage)
            throws IOException {
        return runImport(bankId, jsonStr, false, imagePackage);
    }

    /**
     * 统一导入核心：归一化 → 内容哈希 ID → 同库去重 → 分批写入。
     *
     * @param replacing true=覆盖式（先清空该题库）；false=合并式（保留旧题，跳过同 ID）
     */
    private ImportResult runImport(String bankId, String jsonStr, boolean replacing,
            ZipQuestionPackage imagePackage) throws IOException {
        int imported = 0;
        int invalid = 0;
        int duplicated = 0;

        // 第一遍：流式读取 + 归一化 + 生成 ID；图片引用暂存，解析成功后再统一落盘。
        List<QuestionEntity> toInsert = new ArrayList<>();
        Map<String, String> imageRefs = new HashMap<>();
        Map<String, List<String>> imageKeys = new HashMap<>();
        // 合并模式下重复题的图片引用：仅在包里带图时覆盖本地图片，题目与进度保持不动。
        Map<String, String> duplicateImageRefs = new HashMap<>();
        Map<String, List<String>> duplicateImageKeys = new HashMap<>();
        // 去重按内容指纹而不是 ID：同一内容重复导入天然幂等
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

                // 内容指纹（用于去重）与稳定 ID（用于引用）分离
                QuestionNormalizer.NormalizedForId nid = QuestionNormalizer.normalizeForId(
                        item.content, item.type, item.options, item.answer);
                String contentHash = QuestionNormalizer.generateContentHash(
                        nid.questionText, nid.options, nid.type.isEmpty() ? item.type : nid.type, nid.answer);
                String sourceId = getAsString(obj, "id");
                String id = QuestionNormalizer.normalizeStableId(sourceId);
                if (id == null) {
                    if (sourceId != null && !sourceId.trim().isEmpty()) {
                        Log.w(TAG, "题目 id 不合法，已回退内容哈希：" + sourceId);
                    }
                    id = contentHash;
                }

                // 同题库重复（文件内重复 或 合并时库中已存在相同内容）→ 跳过
                if (seenContentHashes.contains(contentHash)) {
                    duplicated++;
                    String existingId = idByContentHash.get(contentHash);
                    if (!replacing && imagePackage != null && existingId != null) {
                        String dupRef = getImageReference(obj);
                        if (dupRef == null || dupRef.isEmpty()) {
                            // 无 image 字段时按候选 id 自动配对：库内旧 id 与包内新 id 都可能命名图片
                            dupRef = resolveAutoImageRef(imagePackage, Arrays.asList(existingId, id));
                        }
                        if (dupRef != null && !dupRef.isEmpty()) {
                            duplicateImageRefs.put(existingId, dupRef);
                            // 包内图片按固定题目 id 命名：库内旧 id 与包内新 id 都是候选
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
                String imageRef = getImageReference(obj);
                if (imageRef == null || imageRef.isEmpty()) {
                    // 题目未显式声明 image 字段时，按题目 id 自动配对包内图片（图片名 = <id>.<ext>）
                    imageRef = resolveAutoImageRef(imagePackage, Arrays.asList(id));
                }
                if (imagePackage != null && imageRef != null && !imageRef.isEmpty()) {
                    imageRefs.put(id, imageRef);
                    // 图片文件名跟随固定题目 id；无 id 的旧包固定 id 即内容哈希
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

        // 覆盖式先删旧题；合并式保留旧题（内容已在上面预载判重）。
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
        // 题目内容已变化，题库拼音索引失效，等下次拼音检索时按需重建
        PinyinSearchIndex.invalidate(bankId);
        return new ImportResult(imported, duplicated, invalid, staging, replacing);
    }

    /**
     * 导入结果统计：imported=新增；duplicated=内容重复跳过；invalid=无效条目跳过。
     *
     * 图片写入分两段：事务内只写暂存目录，事务提交后由调用方 commitImages() 切换，
     * 回滚时调用 discardImages() 丢弃暂存，已有图片不受影响。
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

        /** 数据库事务提交后切图；未携带图片时为空操作。 */
        public void commitImages() {
            if (staging != null) {
                staging.commit(replaceImages);
            }
        }

        /** 数据库事务回滚时丢弃暂存图片，正式图片目录保持不变。 */
        public void discardImages() {
            if (staging != null) {
                staging.discard();
            }
        }
    }

    /**
     * 解析题目数组的归一化结果（不写入 DB），用于指纹查重。
     */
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

    // ===== 内部工具 =====

    /** 仅 JSON 字符串可以成为图片引用；其他类型按无图降级，不拼接或访问其内容。 */
    private static String getImageReference(JsonObject obj) {
        JsonElement element = obj.get("image");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return element.getAsString();
        }
        Log.w(TAG, "图片引用不是 JSON 字符串，已忽略");
        return null;
    }

    /**
     * 按候选题目 id 依次在包内自动配对图片，返回首个命中的包内相对路径；无命中返回 null。
     * 仅在题目未显式声明 image 字段时使用——图片名只与题目 id 配对，id 唯一即可定位。
     */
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

    /** 同时校验规范路径、题目 ID、同 ID 唯一性以及扩展名与真实内容的一致性。 */
    private static byte[] getValidImageBytes(ZipQuestionPackage imagePackage,
            List<String> questionIds, String imageRef) {
        byte[] bytes = imagePackage.getImageForQuestion(questionIds, imageRef);
        if (bytes == null || bytes.length == 0) {
            Log.w(TAG, "图片缺失、路径不规范或同 ID 多图冲突，questionIds=" + questionIds);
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

    /**
     * 将 JsonElement 转为 buildNormalizedItem 期望的 Object 类型（Boolean / List / String）
     */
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

    /** 序列化 answer 为存储格式（与 TS 端读取兼容） */
    private static String serializeAnswer(Object answer, String type) {
        if ("judge".equals(type)) {
            return Boolean.TRUE.equals(answer) ? "true" : "false";
        }
        // multiple / single 已在归一化时为 String
        return String.valueOf(answer);
    }
}
