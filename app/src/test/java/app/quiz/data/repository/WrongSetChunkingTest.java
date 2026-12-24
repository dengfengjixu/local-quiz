package app.quiz.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import app.quiz.data.dao.QuestionDao;
import app.quiz.data.dao.QuestionProgressDao;
import app.quiz.data.entity.QuestionEntity;
import app.quiz.model.QuestionSequence;

/**
 * 错题集合装载回归：错题数超过 SQLite 单语句绑定变量上限（约 999）时，
 * 必须分批按 ID 取题且一题不丢。
 */
public class WrongSetChunkingTest {

    private static final int TOTAL = 1200; // 500 + 500 + 200
    private static final int BATCH = 500;

    private final List<Integer> chunkSizes = new ArrayList<>();

    @Test
    public void loadsMoreThanVariableLimitInChunks() {
        List<String> wrongIds = new ArrayList<>();
        for (int i = 0; i < TOTAL; i++) {
            wrongIds.add(String.format("q%07d", i));
        }

        QuestionProgressDao progressDao = fakeDao(QuestionProgressDao.class,
                (method, args) -> "getWrongQuestionIds".equals(method.getName())
                        ? new ArrayList<>(wrongIds)
                        : defaultValue(method.getReturnType()));

        QuestionDao questionDao = fakeDao(QuestionDao.class, (method, args) -> {
            if (!"getByIdsInBank".equals(method.getName())) {
                return defaultValue(method.getReturnType());
            }
            @SuppressWarnings("unchecked")
            List<String> ids = (List<String>) args[1];
            chunkSizes.add(ids.size());
            List<QuestionEntity> rows = new ArrayList<>(ids.size());
            for (String id : ids) {
                QuestionEntity q = new QuestionEntity();
                q.id = id;
                rows.add(q);
            }
            return rows;
        });

        QuizRepository repository = new QuizRepository(
                null, questionDao, null, progressDao, null, null, null, null);

        QuestionSequence sequence = repository.startWrongQuiz("bank1", null);

        assertEquals(TOTAL, sequence.questionIds.size());
        int expectedChunks = (TOTAL + BATCH - 1) / BATCH;
        assertEquals(expectedChunks, chunkSizes.size());
        int sum = 0;
        for (int size : chunkSizes) {
            assertTrue("单批不得超过 " + BATCH + ": " + size, size <= BATCH);
            sum += size;
        }
        assertEquals(TOTAL, sum);
    }

    private interface Invocation {
        Object handle(java.lang.reflect.Method method, Object[] args) throws Throwable;
    }

    @SuppressWarnings("unchecked")
    private static <T> T fakeDao(Class<T> type, Invocation invocation) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> invocation.handle(method, args));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return null;
    }
}
