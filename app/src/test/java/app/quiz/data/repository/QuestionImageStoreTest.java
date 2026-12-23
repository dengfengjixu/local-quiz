package app.quiz.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;

public class QuestionImageStoreTest {
    private File root;
    private QuestionImageStore store;

    @Before
    public void setUp() throws Exception {
        root = Files.createTempDirectory("question-image-store").toFile();
        store = new QuestionImageStore(root);
    }

    @After
    public void tearDown() {
        deleteRecursively(root);
    }

    @Test
    public void saveImage_writesBytesAndOverwritesSameQuestion() throws Exception {
        byte[] first = png(1);
        String path = store.saveImage("bank-a", "Abcdef01", first);
        assertNotNull(path);
        assertTrue(path.endsWith("Abcdef01.png"));
        assertArrayEquals(first, Files.readAllBytes(new File(path).toPath()));

        byte[] replacement = png(2);
        String replacedPath = store.saveImage("bank-a", "Abcdef01", replacement);
        assertNotNull(replacedPath);
        assertArrayEquals(replacement, Files.readAllBytes(new File(replacedPath).toPath()));
        assertTrue(store.imageExists(replacedPath));
    }

    @Test
    public void deleteBankImages_doesNotAffectOtherBanks() {
        String bankA = store.saveImage("bank-a", "Abcdef01", png(1));
        String bankB = store.saveImage("bank-b", "Abcdef01", png(2));
        assertNotNull(bankA);
        assertNotNull(bankB);

        store.deleteBankImages("bank-a");
        assertFalse(store.imageExists(bankA));
        assertTrue(store.imageExists(bankB));
    }

    @Test
    public void saveImage_rejectsMissingOrCorruptBytes() {
        assertNull(store.saveImage("bank-a", "Abcdef01", null));
        assertNull(store.saveImage("bank-a", "Abcdef01", new byte[0]));
        assertNull(store.saveImage("bank-a", "Abcdef01", new byte[] { 1, 2, 3, 4 }));

        // 只有正确文件头、缺少 IEND 的截断 PNG 同样视为损坏。
        byte[] truncated = java.util.Arrays.copyOf(png(1), 20);
        assertNull(store.saveImage("bank-a", "Abcdef01", truncated));
    }

    @Test
    public void saveImage_rejectsUnsafeQuestionId() {
        assertNull(store.saveImage("bank-a", "../evil", png(1)));
        assertNull(store.saveImage("bank-a", "a/b", png(1)));
        assertNull(store.saveImage("bank-a", "", png(1)));
        assertNull(store.saveImage("bank-a", "q1", png(1)));
        // 旧 12 位 ID 不再接受
        assertNull(store.saveImage("bank-a", "Abcdef000001", png(1)));
    }

    @Test
    public void staging_discard_keepsExistingImages() throws Exception {
        String oldPath = store.saveImage("bank-a", "Abcdef01", png(1));
        assertNotNull(oldPath);

        QuestionImageStore.ImageStaging staging = store.beginStaging("bank-a");
        String stagedPath = staging.stage("Abcdef01", png(2));
        assertNotNull(stagedPath);
        // 暂存阶段正式目录保持不变
        assertArrayEquals(png(1), Files.readAllBytes(new File(oldPath).toPath()));

        staging.discard();
        assertArrayEquals(png(1), Files.readAllBytes(new File(oldPath).toPath()));
        assertTrue(store.imageExists(oldPath));
    }

    @Test
    public void staging_commitReplacing_swapsWholeBankImages() throws Exception {
        String oldPath = store.saveImage("bank-a", "Abcdef01", png(1));
        String otherBank = store.saveImage("bank-b", "Abcdef01", png(3));
        assertNotNull(oldPath);
        assertNotNull(otherBank);

        QuestionImageStore.ImageStaging staging = store.beginStaging("bank-a");
        String newPath = staging.stage("Abcdef01", png(2));
        assertNotNull(newPath);
        // 提交前正式目录仍是旧图：事务回滚只会丢弃暂存，不会破坏现有图片
        assertArrayEquals(png(1), Files.readAllBytes(new File(newPath).toPath()));

        staging.commit(true);
        assertTrue(store.imageExists(newPath));
        assertArrayEquals(png(2), Files.readAllBytes(new File(newPath).toPath()));
        // 其它题库图片不受影响
        assertTrue(store.imageExists(otherBank));
    }

    @Test
    public void staging_commitMerging_keepsUntouchedQuestions() throws Exception {
        String keep = store.saveImage("bank-a", "Abcdef01", png(1));
        assertNotNull(keep);

        QuestionImageStore.ImageStaging staging = store.beginStaging("bank-a");
        String added = staging.stage("Abcdef02", png(2));
        assertNotNull(added);
        staging.commit(false);

        assertTrue(store.imageExists(keep));
        assertArrayEquals(png(1), Files.readAllBytes(new File(keep).toPath()));
        assertArrayEquals(png(2), Files.readAllBytes(new File(added).toPath()));
    }

    private static byte[] png(int suffix) {
        return new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 1, 'I', 'D', 'A', 'T', (byte) suffix, 0, 0, 0, 0,
                0, 0, 0, 0, 'I', 'E', 'N', 'D', (byte) 0xAE, 0x42, 0x60, (byte) 0x82
        };
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists())
            return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children)
                deleteRecursively(child);
        }
        // noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
