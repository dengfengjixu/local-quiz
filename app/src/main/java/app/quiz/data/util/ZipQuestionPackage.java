package app.quiz.data.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 3.0+ 单题库 zip 包解析器（纯 JVM，可单元测试）。
 *
 * zip 内的文件与目录由 manifest.json 声明，多一个或少一个都会整包拒绝：
 * - 题目 JSON 文件：UTF-8 题目 JSON 数组（必填，明文），路径由 manifest 的 path 指定，
 *   缺省为 questions.json；支持 ./xxx.json 与子目录
 * - 图片目录：路径由 manifest 的 images 指定，缺省为 images；条目名形如
 *   <题目ID>.<ext>（必填，可为空目录）；题目 ID 为固定 12 位英文字母与数字混合
 *   （题库源文件自带固定 ID，缺省时为内容哈希）
 * - manifest.json：明文清单，使用 manifest_version + name + uuid + path + images
 *   （manifest_version 必须为 1，uuid 必填）
 */
public final class ZipQuestionPackage {

    public static final String ENTRY_QUESTIONS = "questions.json";
    public static final String ENTRY_MANIFEST = "manifest.json";
    public static final String DEFAULT_IMAGES_DIR = "images";

    /** 防御畸形压缩包导致内存耗尽：单条目 64MB、总量 256MB、条目数 4096。 */
    private static final long MAX_ENTRY_BYTES = 64L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 256L * 1024 * 1024;
    private static final int MAX_ENTRIES = 4096;
    /**
     * 图片文件名主干：12 位英文数字。源文件未提供 id 时图片名为内容哈希，
     * 可能全为数字或字母，因此这里不强制混合规则。
     */
    private static final Pattern IMAGE_ID_PATTERN = Pattern.compile("[A-Za-z0-9]{12}");
    private static final Pattern IMAGE_FILE_NAME_PATTERN =
            Pattern.compile("^([A-Za-z0-9]{12})\\.[^/]+$");

    /** 题目 JSON 文件的 UTF-8 明文内容。 */
    public final String questionsJson;
    /** manifest.json 解析结果；parse 已保证清单版本合法且 name 非空。 */
    public final BankManifest manifest;
    /** 图片目录下的直接文件：包内相对路径（<图片目录>/xxx.png）→ 原始字节。 */
    public final Map<String, byte[]> images;
    /** 归一化后的图片目录前缀，形如 images/ 或 pics/。 */
    private final String imagesRoot;
    private final Set<String> conflictedImageIds;

    private ZipQuestionPackage(String questionsJson, BankManifest manifest,
            Map<String, byte[]> images, String imagesRoot, Set<String> conflictedImageIds) {
        this.questionsJson = questionsJson;
        this.manifest = manifest;
        this.images = Collections.unmodifiableMap(images);
        this.imagesRoot = imagesRoot;
        this.conflictedImageIds = Collections.unmodifiableSet(conflictedImageIds);
    }

    /** 判断字节是否以 zip 魔数（PK\x03\x04）开头。 */
    public static boolean isZipHeader(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && (bytes[0] & 0xFF) == 0x50 && (bytes[1] & 0xFF) == 0x4B
                && (bytes[2] & 0xFF) == 0x03 && (bytes[3] & 0xFF) == 0x04;
    }

    /**
     * 解析整个 zip 字节数组。
     * 清单声明的题目文件、图片目录、manifest.json 任一缺失、清单字段非法、出现白名单外的
     * 条目、条目不安全或重复时抛 IOException；仅接受当前格式的题库包。
     */
    public static ZipQuestionPackage parse(byte[] zipBytes) throws IOException {
        if (!isZipHeader(zipBytes)) {
            throw new IOException("不是有效的题库 zip 包");
        }
        // 清单里声明了题目文件与图片目录的路径，需先读完清单才能分类条目，故统一缓存
        Map<String, byte[]> fileEntries = new LinkedHashMap<>();
        Set<String> directoryEntries = new HashSet<>();
        Set<String> seenEntries = new HashSet<>();
        Set<String> seenCaseInsensitive = new HashSet<>();

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes),
                StandardCharsets.UTF_8)) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            int entryCount = 0;
            long totalBytes = 0;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ENTRIES) {
                    throw new IOException("题库包条目过多");
                }
                // 归一化条目名：部分打包工具（命令行 zip ./x、部分 Windows 工具）会写入 "./" 前缀
                // 或反斜杠分隔符，剥掉后再校验，避免与 manifest path 对不上被判为不支持的条目。
                String name = normalizeEntryName(entry.getName());
                if (!isSafeEntryName(name)) {
                    throw new IOException("题库包包含不安全或不符合规范的路径");
                }
                if (entry.getMethod() != ZipEntry.STORED && entry.getMethod() != ZipEntry.DEFLATED) {
                    throw new IOException("题库包使用了不支持的压缩方式");
                }
                if (!seenEntries.add(name)
                        || !seenCaseInsensitive.add(name.toLowerCase(Locale.ROOT))) {
                    throw new IOException("题库包包含重复或大小写冲突的条目");
                }

                if (entry.isDirectory()) {
                    directoryEntries.add(name);
                    drainEntry(zis, buffer);
                    zis.closeEntry();
                    continue;
                }

                byte[] data = readAllBytes(zis, buffer, MAX_ENTRY_BYTES);
                totalBytes += data.length;
                if (totalBytes > MAX_TOTAL_BYTES) {
                    throw new IOException("题库包解压后内容过大");
                }
                fileEntries.put(name, data);
                zis.closeEntry();
            }
        }

        if (!fileEntries.containsKey(ENTRY_MANIFEST)) {
            throw new IOException("题库包缺少 manifest.json");
        }
        String manifestRaw = new String(fileEntries.get(ENTRY_MANIFEST), StandardCharsets.UTF_8);
        if (manifestRaw.isEmpty()) {
            throw new IOException("题库包 manifest.json 不能为空");
        }
        BankManifest manifest = BankManifest.fromJson(manifestRaw);
        if (manifest.manifestVersion == null
                || manifest.manifestVersion != BankManifest.MANIFEST_VERSION) {
            throw new IOException("题库包 manifest.json 的 manifest_version 必须为 "
                    + BankManifest.MANIFEST_VERSION);
        }
        if (manifest.name == null) {
            throw new IOException("题库包 manifest.json 缺少 name");
        }
        if (manifest.uuid == null) {
            throw new IOException("题库包 manifest.json 缺少 uuid");
        }
        String questionsPath = normalizeDeclaredPath(manifest.questionsPath, "path",
                ENTRY_QUESTIONS);
        String imagesDir = normalizeDeclaredPath(manifest.imagesPath, "images",
                DEFAULT_IMAGES_DIR);
        if (imagesDir.equals(questionsPath) || questionsPath.startsWith(imagesDir + "/")) {
            throw new IOException("题库包 manifest.json 的 images 与 path 冲突");
        }
        String imagesRoot = imagesDir + "/";

        for (String name : directoryEntries) {
            boolean allowed = imagesRoot.equals(name)
                    || isAncestorDirectoryOf(name, imagesDir)
                    || isAncestorDirectoryOf(name, questionsPath);
            if (!allowed) {
                throw new IOException("题库包包含不支持的目录：" + name);
            }
        }

        byte[] questionsBytes = fileEntries.get(questionsPath);
        if (questionsBytes == null) {
            List<String> undeclared = undeclaredFiles(fileEntries.keySet(), questionsPath,
                    imagesRoot);
            if (!undeclared.isEmpty()) {
                throw new IOException("题库包包含不支持的条目：" + String.join("、", undeclared)
                        + "（manifest.json 的 path 期望「" + questionsPath
                        + "」但包内未找到，请核对题目文件名或删除多余文件）");
            }
            throw new IOException("题库包 manifest.json 的 path 指向的文件不存在：" + questionsPath);
        }

        Map<String, byte[]> images = new LinkedHashMap<>();
        Set<String> imageQuestionIds = new HashSet<>();
        Set<String> conflictedImageIds = new HashSet<>();
        for (Map.Entry<String, byte[]> file : fileEntries.entrySet()) {
            String name = file.getKey();
            if (ENTRY_MANIFEST.equals(name) || questionsPath.equals(name)) {
                continue;
            }
            String fileName = directChildName(name, imagesRoot);
            if (fileName == null) {
                throw new IOException("题库包包含不支持的条目：" + name);
            }
            images.put(name, file.getValue());
            String questionId = extractImageQuestionId(fileName);
            if (questionId != null && !imageQuestionIds.add(questionId)) {
                conflictedImageIds.add(questionId);
            }
        }

        String questionsJson = new String(questionsBytes, StandardCharsets.UTF_8);
        if (questionsJson.isEmpty()) {
            throw new IOException("题库包题目文件不能为空：" + questionsPath);
        }
        if (!directoryEntries.contains(imagesRoot) && images.isEmpty()) {
            throw new IOException("题库包缺少 " + imagesRoot + " 目录");
        }
        return new ZipQuestionPackage(questionsJson, manifest, images, imagesRoot,
                conflictedImageIds);
    }

    private static List<String> undeclaredFiles(Set<String> entryNames, String questionsPath,
            String imagesRoot) {
        List<String> out = new java.util.ArrayList<>();
        for (String name : entryNames) {
            if (!ENTRY_MANIFEST.equals(name) && !questionsPath.equals(name)
                    && directChildName(name, imagesRoot) == null) {
                out.add(name);
                if (out.size() >= 5) {
                    break;
                }
            }
        }
        return out;
    }

    private static String directChildName(String entryName, String directoryRoot) {
        if (entryName.startsWith(directoryRoot) && entryName.length() > directoryRoot.length()
                && entryName.indexOf('/', directoryRoot.length()) < 0) {
            return entryName.substring(directoryRoot.length());
        }
        return null;
    }

    /**
     * 归一化清单声明的路径：去掉 ./ 前缀与末尾 /、兼容反斜杠，拒绝绝对路径、
     * 空段以及 "." / ".." 段，并禁止指向 manifest.json。
     */
    private static String normalizeDeclaredPath(String raw, String fieldName, String fallback)
            throws IOException {
        if (raw == null) {
            return fallback;
        }
        String path = stripLeadingPathNoise(raw.trim());
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isEmpty() || path.startsWith("/") || path.indexOf(':') >= 0) {
            throw illegalPath(fieldName, raw);
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw illegalPath(fieldName, raw);
            }
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw illegalPath(fieldName, raw);
            }
        }
        if (ENTRY_MANIFEST.equals(path)) {
            throw illegalPath(fieldName, raw);
        }
        return path;
    }

    private static IOException illegalPath(String fieldName, String raw) {
        return new IOException("题库包 manifest.json 的 " + fieldName + " 路径非法：" + raw);
    }

    private static boolean isAncestorDirectoryOf(String directoryEntry, String filePath) {
        return directoryEntry.endsWith("/")
                && filePath.startsWith(directoryEntry)
                && filePath.length() > directoryEntry.length();
    }

    /** 按题目 ID、引用路径和同 ID 唯一性取图；不满足条件返回 null。 */
    public byte[] getImageForQuestion(String questionId, String relativePath) {
        return getImageForQuestion(Collections.singletonList(questionId), relativePath);
    }

    /**
     * 多候选题目 ID 取图：图片文件名跟随题目固定 ID 命名，候选按顺序匹配。
     * 合并导入同一内容题时，库内旧 ID 与包内新 ID 都可能出现在文件名中。
     */
    public byte[] getImageForQuestion(List<String> questionIds, String relativePath) {
        if (questionIds == null || relativePath == null) {
            return null;
        }
        String ref = normalizeImageReference(relativePath);
        if (ref == null) {
            return null;
        }
        for (String questionId : questionIds) {
            if (questionId == null || !IMAGE_ID_PATTERN.matcher(questionId).matches()) {
                continue;
            }
            String prefix = questionId + ".";
            if (!ref.startsWith(prefix) || !isSupportedImageExtension(ref.substring(prefix.length()))) {
                continue;
            }
            if (hasImageConflict(questionId)) {
                return null;
            }
            return images.get(imagesRoot + ref);
        }
        return null;
    }

    public boolean hasImageConflict(String questionId) {
        return questionId != null && conflictedImageIds.contains(questionId);
    }

    /**
     * 按题目 ID 自动配对图片：在图片目录中查找文件名主干等于 questionId
     * 且扩展名受支持（jpg/png/webp/gif）的图片，返回其包内相对路径
     * （如 images/abc1234567890.jpg）。题目 ID 不合法、无匹配或同 ID
     * 多图冲突时返回 null。
     * 用于题目 JSON 未显式声明 image 字段时按题目 id 自动配图——图片名
     * 只与题目 id 配对，id 唯一即可定位。
     */
    public String findImagePathByQuestionId(String questionId) {
        if (questionId == null || !IMAGE_ID_PATTERN.matcher(questionId).matches()) {
            return null;
        }
        if (hasImageConflict(questionId)) {
            return null;
        }
        String prefix = questionId + ".";
        for (String key : images.keySet()) {
            String fileName = directChildName(key, imagesRoot);
            if (fileName == null || !fileName.startsWith(prefix)) {
                continue;
            }
            String ext = fileName.substring(prefix.length());
            if (isSupportedImageExtension(ext)) {
                return key;
            }
        }
        return null;
    }

    /**
     * 图片引用同时兼容两种写法：相对图片目录的 <题目ID>.<ext> 与包内完整路径
     * <图片目录>/<题目ID>.<ext>；返回去掉图片目录前缀的文件名，非法时返回 null。
     */
    private String normalizeImageReference(String relativePath) {
        String ref = relativePath.trim().replace('\\', '/');
        while (ref.startsWith("./")) {
            ref = ref.substring(2);
        }
        if (ref.startsWith(imagesRoot)) {
            ref = ref.substring(imagesRoot.length());
        }
        if (ref.isEmpty() || ref.indexOf('/') >= 0) {
            return null;
        }
        return ref;
    }

    public static String getImageExtension(String relativePath) {
        if (relativePath == null) {
            return null;
        }
        int dot = relativePath.lastIndexOf('.');
        if (dot < 0 || dot == relativePath.length() - 1) {
            return null;
        }
        return relativePath.substring(dot + 1);
    }

    private static boolean isSupportedImageExtension(String extension) {
        return "jpg".equals(extension) || "png".equals(extension)
                || "webp".equals(extension) || "gif".equals(extension);
    }

    private static String extractImageQuestionId(String fileName) {
        java.util.regex.Matcher matcher = IMAGE_FILE_NAME_PATTERN.matcher(fileName);
        return matcher.matches() ? matcher.group(1) : null;
    }

    private static byte[] readAllBytes(InputStream in, byte[] buffer, long limit)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > limit) {
                throw new IOException("题库包内单个文件过大");
            }
            bos.write(buffer, 0, n);
        }
        return bos.toByteArray();
    }

    /** 对不保留内容的条目也执行实际解压上限检查，避免通过未知条目绕过限制。 */
    private static void drainEntry(InputStream in, byte[] buffer) throws IOException {
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > MAX_ENTRY_BYTES) {
                throw new IOException("题库包内单个文件过大");
            }
        }
    }

    /**
     * 归一化 zip 条目名：统一反斜杠为正斜杠，并剥掉开头的噪声前缀。
     * 这样 "./x"、"/x"、"../x" 与 "x" 视为同一文件，与 manifest path 归一化规则对齐。
     * 中段出现的 "."/".." 段仍由 {@link #isSafeEntryName} 拒绝，避免路径穿越。
     */
    private static String normalizeEntryName(String name) {
        return stripLeadingPathNoise(name);
    }

    /**
     * 剥掉路径开头连续的噪声前缀："/"、"./"、"../"（统一反斜杠为正斜杠后处理）。
     * 仅去除前缀，中段的 "."/".." 原样保留，交由后续安全校验拒绝。
     */
    private static String stripLeadingPathNoise(String name) {
        if (name == null) {
            return null;
        }
        String n = name.replace('\\', '/');
        while (n.startsWith("/") || n.startsWith("./") || n.startsWith("../")) {
            if (n.startsWith("/")) {
                n = n.substring(1);
            } else if (n.startsWith("./")) {
                n = n.substring(2);
            } else {
                n = n.substring(3);
            }
        }
        return n;
    }

    /** 拒绝绝对路径、反斜杠、控制字符、空段以及 "." / ".." 段。 */
    private static boolean isSafeEntryName(String name) {
        if (name == null || name.isEmpty() || name.startsWith("/")
                || name.contains("\\") || name.contains(":")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        String path = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        if (path.isEmpty()) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                return false;
            }
        }
        return true;
    }
}
