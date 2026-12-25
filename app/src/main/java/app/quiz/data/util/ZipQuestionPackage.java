package app.quiz.data.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 单题库 zip 包解析器（纯 JVM）。
 * 约定：questions.json（必填）、images/<题目ID>.<ext>（可选，ID 为 8 位字母数字）、
 * manifest.json（manifest_version=1、name、uuid 必填）。
 */
public final class ZipQuestionPackage {
    public static final String ENTRY_QUESTIONS = "questions.json";
    public static final String ENTRY_MANIFEST = "manifest.json";
    public static final String IMAGES_DIR = "images";
    private static final String IMAGES_ROOT = IMAGES_DIR + "/";

    /** 防御畸形压缩包导致内存耗尽：单条目 64MB、总量 256MB、条目数 4096。 */
    private static final long MAX_ENTRY_BYTES = 64L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 256L * 1024 * 1024;
    private static final int MAX_ENTRIES = 4096;
    /** 图片文件名主干为 8 位英文数字，与题目固定 ID 一致。 */
    private static final Pattern IMAGE_ID_PATTERN = Pattern.compile("[A-Za-z0-9]{8}");
    private static final Pattern IMAGE_FILE_NAME_PATTERN =
            Pattern.compile("^([A-Za-z0-9]{8})\\.[^/]+$");

    /** questions.json 的 UTF-8 明文内容。 */
    public final String questionsJson;
    /** manifest.json 解析结果；parse 已保证清单版本合法且 name 非空。 */
    public final BankManifest manifest;
    /** 图片目录下的直接文件：包内相对路径（images/xxx.png）→ 原始字节。 */
    public final Map<String, byte[]> images;
    private final Set<String> conflictedImageIds;

    private ZipQuestionPackage(String questionsJson, BankManifest manifest,
            Map<String, byte[]> images, Set<String> conflictedImageIds) {
        this.questionsJson = questionsJson;
        this.manifest = manifest;
        this.images = Collections.unmodifiableMap(images);
        this.conflictedImageIds = Collections.unmodifiableSet(conflictedImageIds);
    }

    public static boolean isZipHeader(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && (bytes[0] & 0xFF) == 0x50 && (bytes[1] & 0xFF) == 0x4B
                && (bytes[2] & 0xFF) == 0x03 && (bytes[3] & 0xFF) == 0x04;
    }

    /** 解析 zip；缺文件、清单非法、条目越界/不安全/重复时抛 IOException。 */
    public static ZipQuestionPackage parse(byte[] zipBytes) throws IOException {
        if (!isZipHeader(zipBytes)) {
            throw new IOException("不是有效的题库 zip 包");
        }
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
                // 兼容部分打包工具的 "./" 前缀与反斜杠分隔符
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
        if (!BankUuids.isValidUuidV4(manifest.uuid)) {
            throw new IOException("题库包 manifest.json 的 uuid 必须为标准 UUIDv4"
                    + "（xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx）");
        }
        if (manifest.hasLegacyPathFields) {
            throw new IOException("题库包 manifest.json 包含不支持的字段：path / images");
        }
        for (String name : directoryEntries) {
            if (!IMAGES_ROOT.equals(name)) {
                throw new IOException("题库包包含不支持的目录：" + name);
            }
        }

        byte[] questionsBytes = fileEntries.get(ENTRY_QUESTIONS);
        if (questionsBytes == null) {
            throw new IOException("题库包缺少 " + ENTRY_QUESTIONS);
        }

        Map<String, byte[]> images = new LinkedHashMap<>();
        Set<String> imageQuestionIds = new HashSet<>();
        Set<String> conflictedImageIds = new HashSet<>();
        for (Map.Entry<String, byte[]> file : fileEntries.entrySet()) {
            String name = file.getKey();
            if (ENTRY_MANIFEST.equals(name) || ENTRY_QUESTIONS.equals(name)) {
                continue;
            }
            String fileName = directChildName(name);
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
            throw new IOException("题库包题目文件不能为空：" + ENTRY_QUESTIONS);
        }
        return new ZipQuestionPackage(questionsJson, manifest, images, conflictedImageIds);
    }

    private static String directChildName(String entryName) {
        if (entryName.startsWith(IMAGES_ROOT) && entryName.length() > IMAGES_ROOT.length()
                && entryName.indexOf('/', IMAGES_ROOT.length()) < 0) {
            return entryName.substring(IMAGES_ROOT.length());
        }
        return null;
    }

    /** 按包内相对路径取图；路径不存在返回 null。 */
    public byte[] getImage(String entryPath) {
        return entryPath == null ? null : images.get(entryPath);
    }

    public boolean hasImageConflict(String questionId) {
        return questionId != null && conflictedImageIds.contains(questionId);
    }

    /**
     * 按题目 ID 配对 images/ 下受支持扩展名（jpg/png/webp/gif）的图片，返回包内相对路径；
     * ID 非法、无匹配或同 ID 多图冲突返回 null。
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
            String fileName = directChildName(key);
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
     * 归一化条目名：反斜杠转正斜杠并剥掉开头噪声前缀；
     * 中段 "."/".." 仍由 {@link #isSafeEntryName} 拒绝，避免路径穿越。
     */
    private static String normalizeEntryName(String name) {
        return stripLeadingPathNoise(name);
    }

    /** 剥掉开头连续的 "/"、"./"、"../" 前缀；中段 "."/".." 保留交由安全校验拒绝。 */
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
