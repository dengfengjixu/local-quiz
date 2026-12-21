package app.quiz.data.repository;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * 题干图片在应用内部存储的管理者。
 *
 * 目录结构：filesDir/banks/<bankId>/images/<questionId>.<ext>
 * 图片按 questionID 命名，便于与后台核对；不同题库可用同一 questionID 保存不同图片。
 * 图片扩展名以文件内容识别结果为准，不信任外部传入的名称。
 */
public final class QuestionImageStore {

    private static final String TAG = "QuestionImageStore";

    /**
     * 题目 ID 固定 12 位英文数字；不含路径分隔符，避免路径穿越。
     * 旧题库包无 id 时回退的内容哈希可能全为数字或字母，因此存储层不强制混合规则。
     */
    private static final String SAFE_ID_PATTERN = "[A-Za-z0-9]{12}";

    private final File rootDir;

    public QuestionImageStore(Context context) {
        this(new File(context.getFilesDir(), "banks"));
    }

    /** 测试友好：注入根目录，不依赖 Context。 */
    QuestionImageStore(File rootDir) {
        this.rootDir = rootDir;
    }

    private File imageDir(String bankId) {
        return new File(rootDir, safeSegment(bankId) + File.separator + "images");
    }

    /**
     * 保存图片，返回绝对路径；任何失败返回 null（不抛异常，避免阻断整包导入）。
     *
     * 扩展名由图片内容决定；questionId 非法（含路径分隔符等）或图片损坏时拒绝写入。
     */
    public String saveImage(String bankId, String questionId, byte[] bytes) {
        if (bankId == null || bankId.isEmpty() || !isSafeId(questionId)) {
            return null;
        }
        String ext = detectImageExt(bytes);
        if (ext == null) {
            return null;
        }
        try {
            File dir = imageDir(bankId);
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            File file = new File(dir, questionId + "." + ext);
            if (!isInside(dir, file)) {
                return null;
            }
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(bytes);
            }
            // 同题换图后删除其他扩展名的旧文件，避免残留；按文件名主干精确比较。
            deleteOtherExtensions(dir, questionId, file);
            return file.getAbsolutePath();
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /**
     * 创建图片暂存区：所有图片先写入 banks/&lt;bankId&gt;/.staging，
     * 由调用方在数据库事务提交后再 {@link ImageStaging#commit(boolean)} 切换，
     * 事务回滚时只丢弃暂存目录，已有图片不受影响。
     */
    public ImageStaging beginStaging(String bankId) {
        return new ImageStaging(bankId);
    }

    /** 图片暂存区：事务内只写这里，提交后才替换/合并正式目录。 */
    public final class ImageStaging {

        private static final String STAGING_DIR = ".staging";
        private static final String PREVIOUS_DIR = ".previous";

        private final File bankDir;
        private final File stagingDir;
        private final File imagesDir;
        private boolean staged;
        private boolean finished;

        private ImageStaging(String bankId) {
            this.bankDir = new File(rootDir, safeSegment(bankId));
            this.stagingDir = new File(bankDir, STAGING_DIR);
            this.imagesDir = new File(bankDir, "images");
            // 上次进程中断可能留下暂存目录，开新一批前先清掉
            deleteRecursively(stagingDir);
        }

        /** 写入暂存区并返回提交后的最终绝对路径；失败返回 null，不阻断导入。 */
        public String stage(String questionId, byte[] bytes) {
            if (finished || !isSafeId(questionId)) {
                return null;
            }
            String ext = detectImageExt(bytes);
            if (ext == null) {
                return null;
            }
            try {
                if (!stagingDir.exists() && !stagingDir.mkdirs()) {
                    return null;
                }
                File file = new File(stagingDir, questionId + "." + ext);
                if (!isInside(stagingDir, file)) {
                    return null;
                }
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(bytes);
                }
                deleteOtherExtensions(stagingDir, questionId, file);
                staged = true;
                return new File(imagesDir, file.getName()).getAbsolutePath();
            } catch (IOException | SecurityException e) {
                Log.w(TAG, "图片暂存失败: " + questionId, e);
                return null;
            }
        }

        /**
         * 数据库事务提交后调用。
         *
         * @param replaceExisting true 用暂存目录整体替换题库图片目录；false 逐文件合并
         */
        public void commit(boolean replaceExisting) {
            if (finished) {
                return;
            }
            finished = true;
            if (!staged) {
                deleteRecursively(stagingDir);
                return;
            }
            try {
                if (!replaceExisting) {
                    mergeIntoImages();
                    return;
                }
                File previous = new File(bankDir, PREVIOUS_DIR);
                deleteRecursively(previous);
                boolean oldMovedAway = !imagesDir.exists() || imagesDir.renameTo(previous);
                if (!oldMovedAway) {
                    // 目录改名失败时退回逐文件合并，宁可多留旧图也不能删掉它们
                    Log.w(TAG, "图片目录改名失败，回退逐文件合并: " + bankDir.getName());
                    mergeIntoImages();
                    return;
                }
                if (!stagingDir.renameTo(imagesDir)) {
                    Log.w(TAG, "暂存图片切换失败，恢复旧图片: " + bankDir.getName());
                    if (previous.exists()) {
                        // noinspection ResultOfMethodCallIgnored
                        previous.renameTo(imagesDir);
                    }
                    deleteRecursively(stagingDir);
                    return;
                }
                deleteRecursively(previous);
            } catch (SecurityException e) {
                Log.w(TAG, "图片提交失败: " + bankDir.getName(), e);
            }
        }

        /** 放弃暂存：数据库事务失败时调用，正式图片目录保持不变。 */
        public void discard() {
            if (finished) {
                return;
            }
            finished = true;
            deleteRecursively(stagingDir);
        }

        private void mergeIntoImages() {
            if (!imagesDir.exists() && !imagesDir.mkdirs()) {
                Log.w(TAG, "无法创建图片目录: " + imagesDir.getAbsolutePath());
                deleteRecursively(stagingDir);
                return;
            }
            File[] files = stagingDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    String stem = stemOf(file.getName());
                    File target = new File(imagesDir, file.getName());
                    deleteOtherExtensions(imagesDir, stem, target);
                    try {
                        Files.move(file.toPath(), target.toPath(),
                                StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        Log.w(TAG, "图片写入失败: " + file.getName(), e);
                    }
                }
            }
            deleteRecursively(stagingDir);
        }
    }

    /** 读取某题已保存的图片文件；不存在或路径非法返回 null。 */
    public File getImageFile(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        File f = new File(path);
        return f.isFile() ? f : null;
    }

    public boolean imageExists(String path) {
        return getImageFile(path) != null;
    }

    /** 清理某题库的全部图片（覆盖导入前调用）。 */
    public void deleteBankImages(String bankId) {
        deleteRecursively(imageDir(bankId));
    }

    /** 删除同目录下同一题目主干、其它扩展名的旧图；keep 为本次写入的文件。 */
    private static void deleteOtherExtensions(File dir, String questionId, File keep) {
        File[] siblings = dir.listFiles();
        if (siblings == null) {
            return;
        }
        for (File sibling : siblings) {
            if (!sibling.equals(keep) && stemOf(sibling.getName()).equals(questionId)) {
                // noinspection ResultOfMethodCallIgnored
                sibling.delete();
            }
        }
    }

    private static String stemOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursively(c);
                }
            }
        }
        // 删除失败不抛异常，避免影响主流程
        // noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static boolean isSafeId(String id) {
        return id != null && id.matches(SAFE_ID_PATTERN);
    }

    /** 目标文件必须位于该题库图片目录内，防止符号链接或异常名称越界。 */
    private static boolean isInside(File dir, File file) throws IOException {
        String dirPath = dir.getCanonicalPath();
        String filePath = file.getCanonicalPath();
        return filePath.startsWith(dirPath + File.separator);
    }

    /**
     * 识别图片格式并校验结构完整性；无法识别或明显被截断时返回 null。
     * 仅校验文件头不足以发现截断文件，这里额外检查结束标记。
     */
    public static String detectImageExt(byte[] b) {
        if (b == null || b.length < 12) {
            return null;
        }
        if (isCompletePng(b)) {
            return "png";
        }
        if (isCompleteJpeg(b)) {
            return "jpg";
        }
        if (isCompleteGif(b)) {
            return "gif";
        }
        if (isCompleteWebp(b)) {
            return "webp";
        }
        return null;
    }

    private static boolean isCompletePng(byte[] b) {
        if ((b[0] & 0xFF) != 0x89 || b[1] != 'P' || b[2] != 'N' || b[3] != 'G'
                || (b[4] & 0xFF) != 0x0D || (b[5] & 0xFF) != 0x0A
                || (b[6] & 0xFF) != 0x1A || (b[7] & 0xFF) != 0x0A) {
            return false;
        }
        int n = b.length;
        // IEND 分块位于文件末尾：4 字节长度 + "IEND" + 4 字节 CRC
        return n >= 20 && b[n - 8] == 'I' && b[n - 7] == 'E' && b[n - 6] == 'N' && b[n - 5] == 'D';
    }

    private static boolean isCompleteJpeg(byte[] b) {
        if ((b[0] & 0xFF) != 0xFF || (b[1] & 0xFF) != 0xD8 || (b[2] & 0xFF) != 0xFF) {
            return false;
        }
        // EOI 标记可能后跟少量填充，向前回溯一小段即可。
        for (int i = b.length - 2; i >= Math.max(2, b.length - 128); i--) {
            if ((b[i] & 0xFF) == 0xFF && (b[i + 1] & 0xFF) == 0xD9) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCompleteGif(byte[] b) {
        if (b.length < 14 || b[0] != 'G' || b[1] != 'I' || b[2] != 'F' || b[3] != '8') {
            return false;
        }
        return (b[b.length - 1] & 0xFF) == 0x3B;
    }

    private static boolean isCompleteWebp(byte[] b) {
        if (b.length < 16 || b[0] != 'R' || b[1] != 'I' || b[2] != 'F' || b[3] != 'F'
                || b[8] != 'W' || b[9] != 'E' || b[10] != 'B' || b[11] != 'P') {
            return false;
        }
        long riffSize = ((long) (b[4] & 0xFF)) | ((long) (b[5] & 0xFF) << 8)
                | ((long) (b[6] & 0xFF) << 16) | ((long) (b[7] & 0xFF) << 24);
        return riffSize + 8 <= b.length;
    }

    private static String safeSegment(String s) {
        if (s == null || s.isEmpty()) {
            return "_";
        }
        return s.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
