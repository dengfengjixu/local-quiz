package app.quiz.selftest;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import app.quiz.data.BackupManager;
import app.quiz.data.dao.BankDao;
import app.quiz.data.dao.ProgressDao;
import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.dao.QuizSessionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.entity.QuestionProgressEntity;
import app.quiz.data.repository.BackupRepository;
import app.quiz.data.repository.BankRepository;
import app.quiz.data.repository.ProgressRepository;
import app.quiz.data.repository.QuestionRepository;
import app.quiz.data.util.BankUuids;
import app.quiz.data.util.JsonImporter;
import app.quiz.data.util.QuestionNormalizer;

/**
 * 端到端自测服务：数据完整性、备份导出/导入正确性、搜索质量。
 */
public final class SelfTestService {
    private final BankRepository bankRepository;
    private final QuestionRepository questionRepository;
    private final ProgressRepository progressRepository;
    private final BackupRepository backupRepository;
    private final BankDao bankDao;
    private final QuestionDao questionDao;
    private final ProgressDao progressDao;
    private final QuestionProgressDao questionProgressDao;
    private final QuizSessionDao quizSessionDao;
    private final JsonImporter jsonImporter;

    public SelfTestService(BankRepository bankRepository, QuestionRepository questionRepository,
            ProgressRepository progressRepository, BackupRepository backupRepository,
            BankDao bankDao, QuestionDao questionDao, ProgressDao progressDao,
            QuestionProgressDao questionProgressDao,
            QuizSessionDao quizSessionDao, JsonImporter jsonImporter) {
        this.bankRepository = bankRepository;
        this.questionRepository = questionRepository;
        this.progressRepository = progressRepository;
        this.backupRepository = backupRepository;
        this.bankDao = bankDao;
        this.questionDao = questionDao;
        this.progressDao = progressDao;
        this.questionProgressDao = questionProgressDao;
        this.quizSessionDao = quizSessionDao;
        this.jsonImporter = jsonImporter;
    }

    /**
     * 端到端自测，返回 JSON 字符串报告。
     */
    public String runSelfSmokeTest() throws Exception {
        com.google.gson.JsonObject report = new com.google.gson.JsonObject();
        com.google.gson.JsonArray assertions = new com.google.gson.JsonArray();
        int assertionFailures = 0;

        // Phase 0: 确保从干净状态（外键级联会随题库清理题目/进度/会话，仍显式兜底）
        questionRepository.clearAllQuestions();
        bankDao.deleteAll();
        progressDao.deleteAll();
        questionProgressDao.deleteAll();
        quizSessionDao.deleteAllResults();
        quizSessionDao.deleteAllSessions();

        // Phase 1: 生成 2 个内容派生固定 bankId 的题库
        int bankASize = 120;
        int bankBSize = 50;
        String jsonA = buildSelfTestJson("CONTENT_A", "SELF_A_", bankASize);
        String jsonB = buildSelfTestJson("CONTENT_B", "SELF_B_", bankBSize);
        BankEntity bankA = bankRepository.createBankFromContent("SELF_TEST_BANK_A", "QA_CATEGORY",
                jsonA, BankUuids.newUuid());
        BankEntity bankB = bankRepository.createBankFromContent("SELF_TEST_BANK_B", "QA_CATEGORY",
                jsonB, BankUuids.newUuid());
        int importedA = jsonImporter.importQuestions(bankA.bankId, jsonA).imported;
        int importedB = jsonImporter.importQuestions(bankB.bankId, jsonB).imported;
        bankDao.updateQuestionCount(bankA.bankId, importedA, System.currentTimeMillis());
        bankDao.updateQuestionCount(bankB.bankId, importedB, System.currentTimeMillis());

        String expectedBankAId = QuestionNormalizer.computeFingerprint(jsonImporter.parseNormalized(jsonA));
        String expectedBankBId = QuestionNormalizer.computeFingerprint(jsonImporter.parseNormalized(jsonB));
        assertionFailures += assertEquals(assertions, "setup.bankA.stableBankId", expectedBankAId, bankA.bankId);
        assertionFailures += assertEquals(assertions, "setup.bankB.stableBankId", expectedBankBId, bankB.bankId);
        boolean duplicateRejected = false;
        try {
            bankRepository.createBankFromContent("DUPLICATE_BANK", "QA_CATEGORY", jsonA,
                    BankUuids.newUuid());
        } catch (IllegalArgumentException expected) {
            duplicateRejected = true;
        }
        addAssertion(assertions, "setup.duplicateContentNewBankRejected", duplicateRejected,
                "same content must reuse the existing bank through merge");
        if (!duplicateRejected) {
            assertionFailures++;
        }

        assertionFailures += assertEquals(assertions, "setup.bankA.importedCount", bankASize, importedA);
        assertionFailures += assertEquals(assertions, "setup.bankB.importedCount", bankBSize, importedB);

        Map<String, String> hashBefore = hashAllQuestions();
        int banksBefore = bankDao.getAll().size();
        int questionsBefore = questionDao.countAll();
        assertionFailures += assertEquals(assertions, "setup.banksCount", 2, banksBefore);
        assertionFailures += assertEquals(assertions, "setup.questionsCount",
                bankASize + bankBSize, questionsBefore);

        // 标记若干题作 done（两个题库都写入进度，但备份只应包含当前 bankA）
        List<String> idsForDone = new ArrayList<>();
        for (QuestionEntity q : questionDao.getByBankId(bankA.bankId)) {
            if (idsForDone.size() < 3)
                idsForDone.add(q.id);
            else
                break;
        }
        List<String> idsForDoneB = new ArrayList<>();
        for (QuestionEntity q : questionDao.getByBankId(bankB.bankId)) {
            if (idsForDoneB.size() < 2)
                idsForDoneB.add(q.id);
            else
                break;
        }
        List<QuestionProgressEntity> doneRows = new ArrayList<>();
        for (String id : idsForDone) {
            QuestionProgressEntity row = new QuestionProgressEntity();
            row.bankId = bankA.bankId;
            row.questionId = id;
            row.doneOnce = true;
            doneRows.add(row);
        }
        for (String id : idsForDoneB) {
            QuestionProgressEntity row = new QuestionProgressEntity();
            row.bankId = bankB.bankId;
            row.questionId = id;
            row.doneOnce = true;
            doneRows.add(row);
        }
        questionProgressDao.upsertAll(doneRows);
        progressRepository.refreshBankProgressCounts(bankA.bankId);
        progressRepository.refreshBankProgressCounts(bankB.bankId);
        progressRepository.setActiveBankId(bankA.bankId);

        // Phase 2: 导出当前 bankA，并验证明文清单
        byte[] backup = backupRepository.exportBackup();
        int exportSizeBytes = backup.length;
        assertGreaterThan(assertions, "exportBackup.size", 100, exportSizeBytes);
        if (exportSizeBytes < 100)
            assertionFailures++;
        BackupManager.DecodedBackup decoded = backupRepository.decodeBackupOnly(backup);
        assertionFailures += assertEquals(assertions, "exportBackup.bank.uuid",
                bankA.uuid, decoded.backup.uuid);
        assertionFailures += assertEquals(assertions, "exportBackup.bank.bankId",
                bankA.bankId, decoded.backup.bankId);
        assertionFailures += assertEquals(assertions, "exportBackup.bank.name",
                bankA.name, decoded.backup.name);
        assertionFailures += assertEquals(assertions, "exportBackup.targetBank",
                bankA.bankId, decoded.targetBank == null ? null : decoded.targetBank.bankId);

        // Phase 3: 仅清空进度（保留题库与题目），再按 bankId 合并恢复进度
        progressDao.deleteAll();
        questionProgressDao.deleteAll();
        quizSessionDao.deleteAllResults();
        quizSessionDao.deleteAllSessions();
        progressRepository.refreshBankProgressCounts(bankA.bankId);
        progressRepository.refreshBankProgressCounts(bankB.bankId);
        BackupManager.RestoreResult rr = backupRepository.importBackup(backup);
        assertionFailures += assertEquals(assertions, "importBackup.restored", 1, rr.restoredBankCount);
        assertionFailures += assertEquals(assertions, "importBackup.skipped", 0, rr.skippedBankCount);

        // Phase 4: 验证完整性
        int banksAfter = bankDao.getAll().size();
        int questionsAfter = questionDao.countAll();
        assertionFailures += assertEquals(assertions, "verify.banksCount", 2, banksAfter);
        assertionFailures += assertEquals(assertions, "verify.questionsCount",
                bankASize + bankBSize, questionsAfter);

        Map<String, String> hashAfter = hashAllQuestions();
        assertionFailures += assertEquals(assertions, "verify.questionMapSize",
                hashBefore.size(), hashAfter.size());
        int mismatch = 0;
        for (Map.Entry<String, String> e : hashBefore.entrySet()) {
            String a = e.getValue();
            String b = hashAfter.get(e.getKey());
            if (!a.equals(b))
                mismatch++;
        }
        assertionFailures += assertEquals(assertions, "verify.questionPerHash.mismatches", 0, mismatch);

        app.quiz.data.entity.ProgressEntity pr = progressDao.getById("current_user");
        boolean progressOk = pr != null && bankA.bankId.equals(pr.activeBankId)
                && !questionProgressDao.getByBankId(bankA.bankId).isEmpty()
                && questionProgressDao.getByBankId(bankB.bankId).isEmpty();
        addAssertion(assertions, "verify.progress.onlyActiveBankRestored", progressOk,
                "activeBankId=" + (pr != null ? pr.activeBankId : null));
        if (!progressOk) {
            assertionFailures++;
        }
        BankEntity bankAAfter = bankDao.getById(bankA.bankId);
        BankEntity bankBAfter = bankDao.getById(bankB.bankId);
        boolean countsOk = bankAAfter != null && bankAAfter.doneCount == idsForDone.size()
                && bankBAfter != null && bankBAfter.doneCount == 0;
        assertionFailures += assertEquals(assertions, "verify.bankProgressCounts", true, countsOk);

        // 搜索压力
        int searchTrials = 20;
        int searchFailures = 0;
        int hitsTotal = 0;
        for (int i = 0; i < searchTrials; i++) {
            try {
                String kw = "SELF_A question content #" + (i % 10);
                List<QuestionEntity> r = questionRepository.searchQuestions(bankA.bankId, kw);
                hitsTotal += r.size();
            } catch (Throwable t) {
                searchFailures++;
            }
        }
        assertGreaterThan(assertions, "search.totalHitsOver20Queries", 0, hitsTotal);
        assertionFailures += assertEquals(assertions, "search.failures", 0, searchFailures);

        // 连续压力
        int stressFailures = 0;
        for (int i = 0; i < 100; i++) {
            try {
                app.quiz.data.entity.ProgressEntity p = progressDao.getById("current_user");
                if (p == null)
                    throw new IllegalStateException("null");
            } catch (Throwable t) {
                stressFailures++;
            }
        }
        assertionFailures += assertEquals(assertions, "stress.getUserProgress.100x.failures", 0, stressFailures);

        boolean passed = (assertionFailures == 0);
        report.addProperty("passed", passed);
        report.addProperty("assertionFailures", assertionFailures);
        report.add("assertions", assertions);
        report.addProperty("bankCountBefore", banksBefore);
        report.addProperty("bankCountAfter", banksAfter);
        report.addProperty("questionsBefore", questionsBefore);
        report.addProperty("questionsAfter", questionsAfter);
        report.addProperty("searchTrials", searchTrials);
        report.addProperty("searchFailures", searchFailures);
        report.addProperty("searchHitsTotal", hitsTotal);
        report.addProperty("stressFailures", stressFailures);
        report.addProperty("exportSizeBytes", exportSizeBytes);
        com.google.gson.JsonObject banksObj = new com.google.gson.JsonObject();
        banksObj.addProperty("SELF_TEST_BANK_A", importedA);
        banksObj.addProperty("SELF_TEST_BANK_B", importedB);
        report.add("banks", banksObj);

        return report.toString();
    }

    private static int assertEquals(com.google.gson.JsonArray arr, String name, Object expected, Object actual) {
        boolean pass = expected == null ? actual == null : expected.equals(actual);
        addAssertion(arr, name, pass, "expected=" + expected + " actual=" + actual);
        return pass ? 0 : 1;
    }

    private static void assertGreaterThan(com.google.gson.JsonArray arr, String name, int floor, int actual) {
        boolean pass = actual > floor;
        addAssertion(arr, name, pass, ">" + floor + " actual=" + actual);
    }

    private static void addAssertion(com.google.gson.JsonArray arr, String name, boolean pass, String detail) {
        try {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", name);
            o.addProperty("pass", pass);
            o.addProperty("detail", detail == null ? "" : detail);
            arr.add(o);
        } catch (Throwable ignored) {
        }
    }

    private Map<String, String> hashAllQuestions() throws Exception {
        Map<String, String> out = new HashMap<>();
        final MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (QuestionEntity q : questionDao.getAll()) {
            md.reset();
            update(md, q.id);
            update(md, q.bankId);
            update(md, q.content);
            update(md, q.options);
            update(md, q.answer);
            update(md, q.type);
            update(md, q.category == null ? "" : q.category);
            byte[] digest = md.digest();
            String hex = String.format("%064x", new BigInteger(1, digest));
            out.put(q.bankId + "\u001f" + q.id, hex);
        }
        return out;
    }

    private static void update(MessageDigest md, String s) {
        md.update(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        md.update((byte) 0x1f);
    }

    private String buildSelfTestJson(String contentSeed, String prefix, int count) {
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        String[] types = { "single", "multiple", "judge" };
        String idPrefix = prefix.startsWith("SELF_A") ? "A" : "B";
        for (int i = 0; i < count; i++) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("id", idPrefix + String.format("%07d", i));
            o.addProperty("question", prefix + " question content #" + i
                    + " [seed=" + contentSeed + "][qid=" + prefix + "_" + i + "]");
            com.google.gson.JsonArray opts = new com.google.gson.JsonArray();
            opts.add(prefix + " 选项A i=" + i);
            opts.add(prefix + " 选项B i=" + i);
            opts.add(prefix + " 选项C i=" + i);
            opts.add(prefix + " 选项D i=" + i);
            o.add("options", opts);
            String type = types[i % types.length];
            o.addProperty("type", type);
            if (type.equals("judge")) {
                o.addProperty("answer", (i % 2 == 0) ? "true" : "false");
            } else if (type.equals("multiple")) {
                com.google.gson.JsonArray ans = new com.google.gson.JsonArray();
                ans.add("0");
                ans.add("2");
                o.add("answer", ans);
            } else {
                o.addProperty("answer", String.valueOf(i % 4));
            }
            o.addProperty("category", prefix + "category_" + (i % 5));
            arr.add(o);
        }
        return new com.google.gson.Gson().toJson(arr);
    }
}
