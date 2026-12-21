package app.quiz.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.room3.Room;
import androidx.sqlite.driver.bundled.BundledSQLiteDriver;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.dao.QuizSessionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.QuestionEmbeddingEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.entity.QuestionProgressEntity;
import app.quiz.data.entity.QuizSessionEntity;
import app.quiz.data.entity.QuizSessionResultEntity;
import app.quiz.data.repository.ProgressRepository;

import com.google.gson.Gson;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * DAO / 事务集成测试（设备 / 模拟器运行）。
 *
 * 使用内存 Room 数据库验证行级完成标记的聚合统计、会话读写与外键级联清理，
 * 为后续重构提供回归保护。
 */
@RunWith(AndroidJUnit4.class)
public class DaoIntegrationTest {

    private AppDatabase db;
    private QuestionProgressDao questionProgressDao;
    private QuizSessionDao quizSessionDao;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .setDriver(new BundledSQLiteDriver())
                .allowMainThreadQueries()
                .build();
        questionProgressDao = db.questionProgressDao();
        quizSessionDao = db.quizSessionDao();
    }

    @After
    public void tearDown() {
        db.close();
    }

    @Test
    public void counts_areAggregatedPerBank() {
        seedBank("bank1", "q1", "q2", "q3");
        seedBank("bank2", "q1");
        questionProgressDao.upsert(row("bank1", "q1", true, true, false, 0));
        questionProgressDao.upsert(row("bank1", "q2", true, false, true, 2));
        questionProgressDao.upsert(row("bank1", "q3", false, false, false, 0));
        questionProgressDao.upsert(row("bank2", "q1", true, false, false, 1));

        QuestionProgressDao.BankProgressCounts bank1 =
                questionProgressDao.getCountsForBank("bank1");
        assertNotNull(bank1);
        assertEquals("bank1", bank1.bankId);
        assertEquals(2, bank1.doneCount);
        assertEquals(1, bank1.wrongCount);
        assertEquals(1, bank1.sequentialDone);
        assertEquals(1, bank1.weightedDone);

        QuestionProgressDao.BankProgressCounts bank2 =
                questionProgressDao.getCountsForBank("bank2");
        assertNotNull(bank2);
        assertEquals(1, bank2.doneCount);
        assertEquals(1, bank2.wrongCount);
    }

    /** 题库级计数缓存支持增量更新与归零兜底。 */
    @Test
    public void bankProgressCounts_applyDeltaAndClampAtZero() {
        seedBank("bank1", "q1");
        db.bankDao().applyProgressDelta("bank1", 1, 1, 0, 0);
        BankEntity bank = db.bankDao().getById("bank1");
        assertEquals(1, bank.doneCount);
        assertEquals(1, bank.wrongCount);
        assertEquals(0, bank.sequentialDone);

        db.bankDao().applyProgressDelta("bank1", -1, -1, 0, 0);
        bank = db.bankDao().getById("bank1");
        assertEquals(0, bank.doneCount);
        assertEquals(0, bank.wrongCount);

        // 过度扣减被 MAX(0, ...) 钳制
        db.bankDao().applyProgressDelta("bank1", -1, -1, 0, 0);
        bank = db.bankDao().getById("bank1");
        assertEquals(0, bank.doneCount);
        assertEquals(0, bank.wrongCount);
    }

    /** 删除 active 题库时 user_progress.active_bank_id 由外键置空。 */
    @Test
    public void deletingActiveBank_setsActiveBankNull() {
        seedBank("bank1", "q1");
        seedBank("bank2", "q1");
        app.quiz.data.entity.ProgressEntity progress =
                new app.quiz.data.entity.ProgressEntity("current_user", "bank1");
        db.progressDao().upsert(progress);

        db.bankDao().deleteById("bank1");

        app.quiz.data.entity.ProgressEntity loaded = db.progressDao().getById("current_user");
        assertNotNull(loaded);
        assertNull(loaded.activeBankId);
    }

    @Test
    public void sequentialAndWrongQueries_returnOnlyMatchingRows() {
        seedBank("bank1", "q1", "q2", "q3");
        questionProgressDao.upsert(row("bank1", "q1", true, true, false, 0));
        questionProgressDao.upsert(row("bank1", "q2", true, false, true, 3));
        questionProgressDao.upsert(row("bank1", "q3", true, false, false, 0));

        assertEquals(1, questionProgressDao.getSequentialDoneIds("bank1").size());
        assertEquals("q1", questionProgressDao.getSequentialDoneIds("bank1").get(0));
        assertEquals(1, questionProgressDao.getWrongQuestionIds("bank1").size());
        assertEquals("q2", questionProgressDao.getWrongQuestionIds("bank1").get(0));
    }

    /** 删除题库时由外键级联清理题目、进度、会话与结果，且不影响其它题库。 */
    @Test
    public void deletingBank_cascadesChildRowsAndKeepsOtherBanks() {
        seedBank("bank1", "q1");
        seedBank("bank2", "q1");
        questionProgressDao.upsert(row("bank1", "q1", true, true, false, 0));
        questionProgressDao.upsert(row("bank2", "q1", true, true, false, 0));
        quizSessionDao.upsert(session("bank1", "c:", 1));
        quizSessionDao.upsert(session("bank2", "c:", 1));
        quizSessionDao.upsertResult(result("bank1", "q1"));
        quizSessionDao.upsertResult(result("bank2", "q1"));

        db.bankDao().deleteById("bank1");

        assertNull(db.bankDao().getById("bank1"));
        assertTrue(db.questionDao().getByBankId("bank1").isEmpty());
        assertTrue(questionProgressDao.getByBankId("bank1").isEmpty());
        assertTrue(quizSessionDao.getResults("bank1", "sequential", "c:").isEmpty());
        assertNull(quizSessionDao.get("bank1", "sequential", "c:"));

        assertNotNull(db.bankDao().getById("bank2"));
        assertEquals(1, db.questionDao().getByBankId("bank2").size());
        assertEquals(1, questionProgressDao.getByBankId("bank2").size());
        assertNotNull(quizSessionDao.get("bank2", "sequential", "c:"));
        assertEquals(1, quizSessionDao.getResults("bank2", "sequential", "c:").size());
    }

    /** 删除题目时级联清理该题的进度、会话结果与派生向量。 */
    @Test
    public void deletingQuestions_cascadesProgressResultsAndEmbeddings() {
        seedBank("bank1", "q1", "q2");
        questionProgressDao.upsert(row("bank1", "q1", true, true, false, 0));
        quizSessionDao.upsert(session("bank1", "c:", 0));
        quizSessionDao.upsertResult(result("bank1", "q1"));

        QuestionEmbeddingEntity embedding = new QuestionEmbeddingEntity();
        embedding.bankId = "bank1";
        embedding.questionId = "q1";
        embedding.vector = new byte[] { 1, 2, 3, 4 };
        db.questionEmbeddingDao().upsertAll(new ArrayList<>(Arrays.asList(embedding)));

        db.questionDao().deleteByBankId("bank1");

        assertTrue(db.questionDao().getByBankId("bank1").isEmpty());
        assertTrue(questionProgressDao.getByBankId("bank1").isEmpty());
        assertTrue(quizSessionDao.getResults("bank1", "sequential", "c:").isEmpty());
        assertTrue(db.questionEmbeddingDao().getByBankId("bank1").isEmpty());
    }

    @Test
    public void sessionDao_roundTripsAndClears() {
        seedBank("bank1", "q1", "q2");
        QuizSessionEntity session = new QuizSessionEntity();
        session.bankId = "bank1";
        session.mode = "sequential";
        session.chapterKey = "c:";
        session.currentIndex = 1;
        session.idsJson = "[\"q1\",\"q2\"]";
        quizSessionDao.upsert(session);

        QuizSessionResultEntity result = new QuizSessionResultEntity();
        result.bankId = "bank1";
        result.mode = "sequential";
        result.chapterKey = "c:";
        result.questionId = "q1";
        result.ok = true;
        quizSessionDao.upsertResult(result);

        QuizSessionEntity loaded = quizSessionDao.get("bank1", "sequential", "c:");
        assertNotNull(loaded);
        assertEquals(1, loaded.currentIndex);
        assertEquals("c:", loaded.chapterKey);
        assertEquals(1, quizSessionDao.getResults("bank1", "sequential", "c:").size());

        quizSessionDao.updateIndex("bank1", "sequential", "c:", 2);
        assertEquals(2, quizSessionDao.get("bank1", "sequential", "c:").currentIndex);

        quizSessionDao.deleteResults("bank1", "sequential", "c:");
        quizSessionDao.deleteSession("bank1", "sequential", "c:");
        assertNull(quizSessionDao.get("bank1", "sequential", "c:"));
        assertTrue(quizSessionDao.getResults("bank1", "sequential", "c:").isEmpty());
    }

    /** 回归：切换章节答题时，各章节会话与位置各自保留，互不覆盖。 */
    @Test
    public void sessionDao_keepsSeparateProgressPerChapter() {
        seedBank("bank1", "q1", "q2", "q3");
        quizSessionDao.upsert(session("c:第一章", 3));
        quizSessionDao.upsert(session("c:第二章", 1));

        assertEquals(3, quizSessionDao.get("bank1", "sequential", "c:第一章").currentIndex);
        assertEquals(1, quizSessionDao.get("bank1", "sequential", "c:第二章").currentIndex);

        quizSessionDao.updateIndex("bank1", "sequential", "c:第二章", 2);
        assertEquals(3, quizSessionDao.get("bank1", "sequential", "c:第一章").currentIndex);
        assertEquals(2, quizSessionDao.get("bank1", "sequential", "c:第二章").currentIndex);
    }

    /** 会话题目序列过滤已删除的悬空 ID，并把待答下标重映射到新序列。 */
    @Test
    public void loadSession_filtersDanglingIdsAndRemapsIndex() {
        seedBank("bank1", "q1", "q2");
        ProgressRepository repository = new ProgressRepository(db.progressDao(),
                questionProgressDao, quizSessionDao, db.questionDao(), db.bankDao(),
                new Gson(), db);
        List<String> ids = Arrays.asList("q1", "missing", "q2");

        // 当前待答题就是悬空 ID：应前进到下一个有效题目（q2，新下标 1）
        repository.startSession("bank1", "sequential", null, ids, 1);
        ProgressRepository.QuizSession fromDangling =
                repository.loadSession("bank1", "sequential", null);
        assertNotNull(fromDangling);
        assertEquals(Arrays.asList("q1", "q2"), fromDangling.ids);
        assertEquals(1, fromDangling.index);

        // 悬空 ID 位于待答题之前：原下标 2（q2）应重映射为新下标 1
        repository.startSession("bank1", "sequential", null, ids, 2);
        ProgressRepository.QuizSession afterRemoved =
                repository.loadSession("bank1", "sequential", null);
        assertNotNull(afterRemoved);
        assertEquals(Arrays.asList("q1", "q2"), afterRemoved.ids);
        assertEquals(1, afterRemoved.index);
    }

    /** 写入题库及其题目，满足进度/会话表的外键约束。 */
    private void seedBank(String bankId, String... questionIds) {
        db.bankDao().upsert(new BankEntity(bankId, "uuid-" + bankId, bankId,
                questionIds.length, 1L, 1L, ""));
        List<QuestionEntity> questions = new ArrayList<>();
        for (String questionId : questionIds) {
            QuestionEntity question = new QuestionEntity(questionId, bankId,
                    "content-" + questionId, "[\"A\"]", "A", "single", "cat");
            question.contentHash = "hash-" + questionId;
            questions.add(question);
        }
        db.questionDao().insertAll(questions);
    }

    private static QuizSessionResultEntity result(String bankId, String questionId) {
        QuizSessionResultEntity result = new QuizSessionResultEntity();
        result.bankId = bankId;
        result.mode = "sequential";
        result.chapterKey = "c:";
        result.questionId = questionId;
        result.ok = true;
        return result;
    }

    private static QuizSessionEntity session(String chapterKey, int index) {
        return session("bank1", chapterKey, index);
    }

    private static QuizSessionEntity session(String bankId, String chapterKey, int index) {
        QuizSessionEntity entity = new QuizSessionEntity();
        entity.bankId = bankId;
        entity.mode = "sequential";
        entity.chapterKey = chapterKey;
        entity.currentIndex = index;
        entity.idsJson = "[\"q1\",\"q2\",\"q3\"]";
        return entity;
    }

    private static QuestionProgressEntity row(String bankId, String questionId, boolean done,
            boolean sequential, boolean weighted, int wrongCount) {
        QuestionProgressEntity entity = new QuestionProgressEntity();
        entity.bankId = bankId;
        entity.questionId = questionId;
        entity.statsJson = "{\"weight\":0.5}";
        entity.doneOnce = done;
        entity.sequentialDone = sequential;
        entity.weightedDone = weighted;
        entity.wrongStreak = wrongCount;
        entity.inWrongBook = wrongCount > 0;
        return entity;
    }
}
