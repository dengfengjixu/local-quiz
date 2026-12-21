package app.quiz.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room3.Room;
import androidx.room3.RoomDatabase;
import androidx.sqlite.SQLiteConnection;
import androidx.sqlite.driver.bundled.BundledSQLiteDriver;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import app.quiz.data.dao.QuestionDao;
import app.quiz.data.entity.BankEntity;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.data.repository.QuestionRepository;

import kotlin.Unit;
import kotlin.coroutines.Continuation;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * SQL / FTS5 注入防护集成测试（真实 SQLite + Room + FTS5 触发器）。
 *
 * 覆盖攻击面：
 * 1. 背题搜索关键词通过 FTS5 MATCH 执行；
 * 2. 题库过滤参数 bankId 通过 RawQuery 参数绑定；
 * 3. 题目 ID 前缀通过 GLOB 执行；
 * 4. 题目、题库字段落库与 FTS 触发器同步。
 */
@RunWith(AndroidJUnit4.class)
public class SqlInjectionTest {

    private static final String Q1_ID = "abc123def456";
    private static final String Q2_ID = "xyz789uvw012";

    private static final String[] SQL_PAYLOADS = {
            "' OR 1=1 --",
            "\" OR 1=1 --",
            "') ; DROP TABLE questions; --",
            "\"; DROP TABLE questions; --",
            "1' UNION SELECT * FROM questions --",
            "x%' OR '1'='1",
            "* OR NEAR(",
            "title:(a OR b)",
            "\" OR \"\"=\"\"",
            "'; DELETE FROM questions; --",
            "a\"b",
            "search_text:foo NOT bar",
            "^ - ( ) { } [ ] :",
            "abc\u0000def\u0007' OR 1=1 --",
            "% _ * ? [a-z]"
    };

    private AppDatabase db;
    private QuestionDao questionDao;
    private QuestionRepository questionRepository;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase.class)
                .setDriver(new BundledSQLiteDriver())
                .allowMainThreadQueries()
                .addCallback(new RoomDatabase.Callback() {
                    @Override
                    public Object onCreate(@NonNull SQLiteConnection connection,
                            @NonNull Continuation<? super Unit> continuation) {
                        AppDatabase.rebuildFts5Table(connection);
                        return Unit.INSTANCE;
                    }
                })
                .build();
        questionDao = db.questionDao();
        // 搜索链路只依赖 QuestionDao，其余构造参数在测试中无需参与。
        questionRepository = new QuestionRepository(questionDao, db.bankDao(), null, db, null);

        db.bankDao().upsert(new BankEntity("bank1", "uuid-1", "题库一", 1, 1L, 1L, null));
        db.bankDao().upsert(new BankEntity("bank2", "uuid-2", "题库二", 1, 1L, 1L, null));

        QuestionEntity q1 = new QuestionEntity(Q1_ID, "bank1", "苹果是什么颜色",
                "[\"红色\",\"蓝色\"]", "A", "single", "水果");
        q1.contentHash = "hash-q1";
        q1.chapter = "第一章";
        q1.explain = "'); DROP TABLE questions; --";
        QuestionEntity q2 = new QuestionEntity(Q2_ID, "bank2", "隐藏香蕉",
                "[\"黄色\"]", "A", "single", "水果");
        q2.contentHash = "hash-q2";
        questionDao.insertAll(Arrays.asList(q1, q2));
    }

    @After
    public void tearDown() {
        db.close();
    }

    @Test
    public void maliciousSearchPayloads_cannotInjectSqlOrDropTables() {
        for (String payload : SQL_PAYLOADS) {
            List<QuestionEntity> hits = questionRepository.searchQuestions("bank1", payload);
            assertNotNull("查询结果不应为 null: " + payload, hits);
            assertTrue("恶意载荷不应命中题目: " + payload, hits.isEmpty());
            for (QuestionEntity q : hits) {
                assertFalse("不应发生跨题库数据泄露: " + payload, Q2_ID.equals(q.id));
            }
        }

        // 恶意查询之后表结构、数据与触发器仍然完整
        assertEquals(2, questionDao.countAll());
        assertEquals(1, questionDao.getByBankId("bank1").size());
        assertEquals("题库一", db.bankDao().getById("bank1").name);
        assertEquals("'); DROP TABLE questions; --", questionDao.getByBankId("bank1").get(0).explain);
        assertFalse(questionDao.searchByIdPrefix("abc123*").isEmpty());
        assertEquals(Q1_ID, questionRepository.searchQuestions("bank1", "苹果").get(0).id);
    }

    @Test
    public void maliciousBankId_isBoundAsLiteralParameter() {
        String evilBankId = "bank1' OR '1'='1";
        assertTrue(questionRepository.searchQuestions(evilBankId, "苹果").isEmpty());
        assertTrue(questionRepository.searchQuestions(evilBankId, "abc123").isEmpty());
        assertTrue(questionDao.getByBankId(evilBankId).isEmpty());
        assertTrue(questionDao.searchByIdPrefixInBank(evilBankId, "abc123*").isEmpty());

        // 正常参数仍可正确过滤
        assertEquals(1, questionRepository.searchQuestions("bank1", "苹果").size());
        assertEquals(1, questionRepository.searchQuestions("bank1", "abc123").size());
        assertEquals(Q2_ID, questionRepository.searchQuestions("bank2", "香蕉").get(0).id);
    }

    @Test
    public void idPrefixQuery_rejectsWildcardsAndSqlFragments() {
        String[] invalidPrefixes = {
                "*", "abcdef*", "??????", "' OR 1=1 --",
                "abc123' OR '1'='1", "[a-z]123456", "%abc123"
        };
        for (String payload : invalidPrefixes) {
            assertTrue("非法前缀不应命中文库题目: " + payload,
                    questionRepository.searchQuestions("bank1", payload).isEmpty());
        }

        List<QuestionEntity> hits = questionRepository.searchQuestions("bank1", "abc123");
        assertEquals(1, hits.size());
        assertEquals(Q1_ID, hits.get(0).id);
    }

    @Test
    public void maliciousStoredValues_arePersistedAsDataNotExecuted() {
        QuestionEntity evilQuestion = new QuestionEntity("sql000inj001", "bank1",
                "注入样本 '); DROP TABLE questions; --", "[\"A\"]", "A", "single",
                "x'); DELETE FROM question_banks; --");
        evilQuestion.contentHash = "hash-evil";
        questionDao.insertAll(Collections.singletonList(evilQuestion));

        String evilUuid = "'); DROP TABLE question_banks; --";
        String evilName = "题库'); DELETE FROM questions; --";
        db.bankDao().upsert(new BankEntity("bank3", evilUuid, evilName, 0, 1L, 1L, null));

        assertEquals(3, questionDao.countAll());
        assertEquals(3, db.bankDao().getAll().size());
        BankEntity loaded = db.bankDao().getByUuid(evilUuid);
        assertNotNull(loaded);
        assertEquals(evilName, loaded.name);

        List<QuestionEntity> hits = questionRepository.searchQuestions("bank1", "注入样本");
        assertEquals(1, hits.size());
        assertEquals("sql000inj001", hits.get(0).id);
    }
}
