package app.quiz.kpsrs.core.fsrs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.Instant;

/**
 * FSRS-6 移植对齐测试。
 *
 * 期望值由 py-fsrs 6.3.4 生成（Scheduler(enable_fuzzing=False)），
 * 覆盖：首次评分、学习步推进、长期复习、同日短期复习、重学路径。
 */
public class FsrsSchedulerTest {
    private final FsrsScheduler scheduler = new FsrsScheduler();
    private final long t0 = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();

    private FsrsCard newCard() {
        return new FsrsCard(t0);
    }

    private void assertCard(
            int state,
            Integer step,
            double stability,
            double difficulty,
            String dueIso,
            FsrsCard actual) {
        assertEquals("state", state, actual.getState());
        if (step == null) {
            assertNull("step", actual.getStep());
        } else {
            assertEquals("step", step, actual.getStep());
        }
        assertNotNull("stability", actual.getStability());
        assertNotNull("difficulty", actual.getDifficulty());
        assertEquals("stability", stability, actual.getStability(), 1e-9);
        assertEquals("difficulty", difficulty, actual.getDifficulty(), 1e-9);
        assertEquals("due", Instant.parse(dueIso).toEpochMilli(), actual.getDueAt());
    }

    private static long ts(String iso) {
        return Instant.parse(iso).toEpochMilli();
    }

    private FsrsCard reviewCard() {
        return new FsrsCard(
                CardState.REVIEW,
                null,
                10.0,
                5.0,
                t0,
                t0,
                0L);
    }

    @Test
    public void firstReviewMatchesPyFsrsForAllRatings() {
        FsrsCard again = scheduler.review(newCard(), FsrsRating.AGAIN, t0);
        assertCard(1, 0, 0.212, 6.4133, "2026-01-01T00:01:00Z", again);

        FsrsCard hard = scheduler.review(newCard(), FsrsRating.HARD, t0);
        assertCard(1, 0, 1.2931, 5.112170705601, "2026-01-01T00:05:30Z", hard);

        FsrsCard good = scheduler.review(newCard(), FsrsRating.GOOD, t0);
        assertCard(1, 1, 2.3065, 2.118103970459, "2026-01-01T00:10:00Z", good);

        FsrsCard easy = scheduler.review(newCard(), FsrsRating.EASY, t0);
        assertCard(2, null, 8.2956, 1.0, "2026-01-09T00:00:00Z", easy);
    }

    @Test
    public void learningAndReviewSequenceMatchesPyFsrs() {
        FsrsCard card = newCard();

        card = scheduler.review(card, FsrsRating.GOOD, t0);
        assertCard(1, 1, 2.3065, 2.118103970459, "2026-01-01T00:10:00Z", card);

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-01T00:10:00Z"));
        assertCard(2, null, 2.3065, 2.111214235785, "2026-01-03T00:10:00Z", card);

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-02T00:00:00Z"));
        assertCard(2, null, 2.3065, 2.104331390846, "2026-01-04T00:00:00Z", card);

        card = scheduler.review(card, FsrsRating.HARD, ts("2026-01-05T00:00:00Z"));
        assertCard(2, null, 9.245614156607, 4.743715608384, "2026-01-14T00:00:00Z", card);

        card = scheduler.review(card, FsrsRating.AGAIN, ts("2026-01-06T00:00:00Z"));
        assertCard(3, 0, 1.16669443162, 8.257523432506, "2026-01-06T00:10:00Z", card);

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-07T00:00:00Z"));
        assertCard(2, null, 2.668604285424, 8.244494278371, "2026-01-10T00:00:00Z", card);

        card = scheduler.review(card, FsrsRating.EASY, ts("2026-01-10T00:00:00Z"));
        assertCard(2, null, 9.511161235597, 7.643114442066, "2026-01-20T00:00:00Z", card);
    }

    @Test
    public void longDelayedReviewMatchesPyFsrsForAllRatings() {
        long reviewAt = ts("2026-01-31T00:00:00Z");

        assertCard(
                3, 0, 1.616216287212, 8.341762369297, "2026-01-31T00:10:00Z",
                scheduler.review(reviewCard(), FsrsRating.AGAIN, reviewAt));
        assertCard(
                2, null, 36.195548024604, 6.665995369297, "2026-03-08T00:00:00Z",
                scheduler.review(reviewCard(), FsrsRating.HARD, reviewAt));
        assertCard(
                2, null, 53.557612279022, 4.990228369297, "2026-03-26T00:00:00Z",
                scheduler.review(reviewCard(), FsrsRating.GOOD, reviewAt));
        assertCard(
                2, null, 91.579052037379, 3.314461369297, "2026-05-03T00:00:00Z",
                scheduler.review(reviewCard(), FsrsRating.EASY, reviewAt));
    }

    @Test
    public void sameDayShortTermReviewMatchesPyFsrs() {
        FsrsCard updated = scheduler.review(
                reviewCard(), FsrsRating.GOOD, ts("2026-01-01T00:30:00Z"));
        assertCard(2, null, 10.0, 4.990228369297, "2026-01-11T00:30:00Z", updated);
    }

    @Test
    public void relearningPathMatchesPyFsrs() {
        FsrsCard card = scheduler.review(
                reviewCard(), FsrsRating.AGAIN, ts("2026-01-31T00:00:00Z"));
        assertCard(3, 0, 1.616216287212, 8.341762369297, "2026-01-31T00:10:00Z", card);

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-31T00:10:00Z"));
        assertCard(2, null, 1.645384368375, 8.328648976224, "2026-02-02T00:10:00Z", card);
    }

    @Test
    public void retrievabilityDecaysWithElapsedTime() {
        assertEquals(1.0, scheduler.retrievability(reviewCard(), t0), 1e-9);
        long afterTenDays = t0 + 10L * FsrsParameters.DAY_MS;
        assertEquals(0.9, scheduler.retrievability(reviewCard(), afterTenDays), 0.01);
        assertEquals(0.0, scheduler.retrievability(newCard(), t0), 0.0);
    }

    @Test
    public void intervalIsClampedToBounds() {
        FsrsCard longCard = new FsrsCard(
                CardState.REVIEW,
                null,
                100_000.0,
                5.0,
                t0,
                t0,
                0L);
        long reviewAt = t0 + 1000L * FsrsParameters.DAY_MS;
        FsrsCard updated = scheduler.review(longCard, FsrsRating.GOOD, reviewAt);
        long days = (updated.getDueAt() - reviewAt) / FsrsParameters.DAY_MS;
        assertEquals(36500L, days);

        FsrsCard easyNew = scheduler.review(newCard(), FsrsRating.EASY, t0);
        assertTrue("间隔至少 1 天", easyNew.getDueAt() - t0 >= FsrsParameters.DAY_MS);
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidRatingThrows() {
        scheduler.review(newCard(), 0, t0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidParameterCountThrows() {
        new FsrsScheduler(new double[20]);
    }
}
