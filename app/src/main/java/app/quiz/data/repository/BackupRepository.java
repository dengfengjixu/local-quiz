package app.quiz.data.repository;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import app.quiz.data.BackupManager;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.util.BankUuids;
import app.quiz.data.util.ZipQuestionPackage;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 备份 Repository：单题库进度备份导入导出（单文件 JSON）与原始题库 zip 包导入。
 * 依赖 BankRepository / QuestionRepository 完成建库与导题；进度恢复由 BackupManager 优先按 uuid、回退 bankId 合并。
 */
public final class BackupRepository {

    private final BackupManager backupManager;
    private final BankRepository bankRepository;
    private final QuestionRepository questionRepository;

    public BackupRepository(BackupManager backupManager, BankRepository bankRepository,
            QuestionRepository questionRepository) {
        this.backupManager = backupManager;
        this.bankRepository = bankRepository;
        this.questionRepository = questionRepository;
    }

    // ===== 单题库进度备份 =====

    public byte[] exportBackup() throws Exception {
        return backupManager.exportBackup();
    }

    /** 仅解析进度备份 JSON，不写 DB；同时校验数据并解析本地目标题库。 */
    public BackupManager.DecodedBackup decodeBackupOnly(byte[] data) throws Exception {
        return backupManager.decodeBackupOnly(data);
    }

    public BackupManager.RestoreResult importBackup(byte[] data) throws Exception {
        return backupManager.importBackup(data);
    }

    // ===== 单题库 zip 包 =====

    /** 解码后的单题库包；questions 为明文 JSON，图片与 manifest 仍保留在包对象中。 */
    public static final class BankPackageData {
        public final String questionsJson;
        public final ZipQuestionPackage imagePackage;

        private BankPackageData(String questionsJson, ZipQuestionPackage imagePackage) {
            this.questionsJson = questionsJson;
            this.imagePackage = imagePackage;
        }
    }

    public BankPackageData decodeBankPackage(byte[] bytes) throws Exception {
        ZipQuestionPackage imagePackage = ZipQuestionPackage.parse(bytes);

        // 核心题目数据必须完整有效；任何题目解析或根节点错误都拒绝整包。
        String questionsJson = imagePackage.questionsJson;
        try {
            JsonElement questions = JsonParser.parseString(questionsJson);
            if (!questions.isJsonArray()) {
                throw new IllegalArgumentException("题目数据不是题目数组");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("题目数据 JSON 已损坏", e);
        }
        return new BankPackageData(questionsJson, imagePackage);
    }

    /** 导入结果：created=true 表示新建，否则为合并到已有题库。 */
    public static final class ImportResult {
        public final BankEntity bank;
        public final QuestionRepository.MergeResult merge;
        public final boolean created;

        private ImportResult(BankEntity bank, QuestionRepository.MergeResult merge, boolean created) {
            this.bank = bank;
            this.merge = merge;
            this.created = created;
        }
    }

    /**
     * 按 manifest uuid 自动导入：命中已有题库则合并，未命中则新建。
     * 题库必须有 uuid：manifest 缺失或为空时直接拒绝；
     * 同内容题库已存在但 uuid 不一致时拒绝导入。
     */
    public ImportResult importOrMergeBankPackage(BankPackageData data, String overrideName)
            throws Exception {
        String uuid = BankUuids.normalize(data.imagePackage.manifest.uuid);
        if (uuid == null) {
            throw new IllegalArgumentException("题库包 manifest.json 缺少有效 uuid");
        }
        BankEntity target = bankRepository.getBankByUuid(uuid);
        if (target == null) {
            BankEntity sameContent = bankRepository.findBankByContent(data.questionsJson);
            if (sameContent != null) {
                throw new IllegalArgumentException("题库内容与已有题库相同，但 uuid 不一致");
            }
        }
        if (target == null) {
            BankEntity created = importBankFromPackage(data, overrideName, uuid);
            return new ImportResult(created, null, true);
        }
        QuestionRepository.MergeResult merge = mergePackageIntoBank(data, target.bankId);
        return new ImportResult(target, merge, false);
    }

    /** 新建题库并导入题目与图片；bankId 由归一化题目内容派生，保证跨设备一致。 */
    public BankEntity importBankFromPackage(BankPackageData data, String overrideName, String uuid)
            throws Exception {
        String name = overrideName == null || overrideName.trim().isEmpty()
                ? "未命名题库"
                : overrideName.trim();
        BankEntity newBank = bankRepository.createBankFromContent(
                uniqueBankName(name), "", data.questionsJson, uuid);
        try {
            int count = questionRepository.importQuestions(
                    newBank.bankId, data.questionsJson, data.imagePackage);
            newBank.questionCount = count;
            return newBank;
        } catch (Exception e) {
            // 避免半包导入留下空题库或仅写入一部分题目。
            bankRepository.deleteBank(newBank.bankId);
            throw e;
        }
    }

    /** 合并题目和图片；为保护本地学习记录，合并不覆盖目标题库现有进度。 */
    public QuestionRepository.MergeResult mergePackageIntoBank(BankPackageData data,
            String targetBankId) throws Exception {
        BankEntity target = bankRepository.getBankById(targetBankId);
        if (target == null)
            throw new IllegalArgumentException("目标题库不存在");
        return questionRepository.mergeQuestions(
                targetBankId, data.questionsJson, data.imagePackage);
    }

    private String uniqueBankName(String name) {
        Set<String> existingNames = new HashSet<>();
        List<BankEntity> existing = bankRepository.getBanks();
        if (existing != null) {
            for (BankEntity bank : existing) {
                if (bank.name != null)
                    existingNames.add(bank.name);
            }
        }
        if (!existingNames.contains(name))
            return name;
        int i = 2;
        while (existingNames.contains(name + " (" + i + ")"))
            i++;
        return name + " (" + i + ")";
    }

}
