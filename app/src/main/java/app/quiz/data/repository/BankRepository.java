package app.quiz.data.repository;

import androidx.room3.RoomDatabase;

import app.quiz.data.AppDatabase;

import java.io.IOException;
import java.util.List;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.ProgressEntity;
import app.quiz.data.util.BankUuids;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.util.PinyinSearchIndex;
import app.quiz.data.util.QuestionNormalizer;

/**
 * 题库 Repository：题库 CRUD + 内容指纹查重。
 */
public final class BankRepository {

    private static final String PROGRESS_USER_ID = "current_user";

    private final BankDao bankDao;
    private final ProgressDao progressDao;
    private final JsonImporter jsonImporter;
    private final QuestionImageStore imageStore;
    private final RoomDatabase database;

    public BankRepository(BankDao bankDao, ProgressDao progressDao,
            JsonImporter jsonImporter, RoomDatabase database,
            QuestionImageStore imageStore) {
        this.bankDao = bankDao;
        this.progressDao = progressDao;
        this.jsonImporter = jsonImporter;
        this.imageStore = imageStore;
        this.database = database;
    }

    public List<BankEntity> getBanks() {
        return bankDao.getAll();
    }

    public BankEntity getBankById(String bankId) {
        return bankDao.getById(bankId);
    }

    public BankEntity getBankByUuid(String uuid) {
        String normalized = BankUuids.normalize(uuid);
        return normalized == null ? null : bankDao.getByUuid(normalized);
    }

    /** 按归一化题目内容查找题库；未命中返回 null。 */
    public BankEntity findBankByContent(String questionsJson) throws IOException {
        List<QuestionNormalizer.NormalizedItem> normalized = jsonImporter.parseNormalized(questionsJson);
        return bankDao.getById(QuestionNormalizer.computeFingerprint(normalized));
    }

    /**
     * 按归一化题目内容创建题库。相同原始题库跨设备导入会得到相同 bankId，
     * 题目顺序、选项顺序及大小写/空白差异不影响内容指纹。
     */
    public BankEntity createBankFromContent(String name, String category, String questionsJson,
            String uuid) throws IOException {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("题库名称不能为空");
        }
        List<QuestionNormalizer.NormalizedItem> normalized = jsonImporter.parseNormalized(questionsJson);
        String bankId = QuestionNormalizer.computeFingerprint(normalized);
        if (bankDao.getById(bankId) != null) {
            throw new IllegalArgumentException("相同内容的题库已存在");
        }
        String normalizedUuid = BankUuids.normalize(uuid);
        if (normalizedUuid == null) {
            throw new IllegalArgumentException("题库必须包含 uuid");
        }
        if (bankDao.getByUuid(normalizedUuid) != null) {
            throw new IllegalArgumentException("相同 uuid 的题库已存在");
        }

        long now = System.currentTimeMillis();
        BankEntity bank = new BankEntity(bankId, normalizedUuid, trimmed, 0, now, now,
                category == null ? "" : category.trim());

        AppDatabase.runInTransaction(database, () -> {
            bankDao.upsert(bank);

            ProgressEntity progress = progressDao.getById(PROGRESS_USER_ID);
            if (progress == null) {
                progress = new ProgressEntity(PROGRESS_USER_ID, bankId);
            } else if (progress.activeBankId == null || progress.activeBankId.isEmpty()) {
                progress.activeBankId = bankId;
            }
            progressDao.upsert(progress);
        });
        return bank;
    }

    public void deleteBank(String bankId) {
        AppDatabase.runInTransaction(database, () -> {
            // 题库 → 题目 / 进度 / 会话 / 会话结果 / 向量均由外键 ON DELETE CASCADE 自动清理；
            // user_progress.active_bank_id 由外键 ON DELETE SET NULL 置空。
            bankDao.deleteById(bankId);

            ProgressEntity progress = progressDao.getById(PROGRESS_USER_ID);
            if (progress != null && (progress.activeBankId == null
                    || progress.activeBankId.isEmpty())) {
                List<BankEntity> remaining = bankDao.getAll();
                progress.activeBankId = remaining.isEmpty() ? null : remaining.get(0).bankId;
                progressDao.upsert(progress);
            }
        });
        PinyinSearchIndex.invalidate(bankId);
        imageStore.deleteBankImages(bankId);
    }
}
