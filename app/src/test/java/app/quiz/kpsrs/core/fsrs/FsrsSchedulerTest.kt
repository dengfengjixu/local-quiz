package app.quiz.kpsrs.core.fsrs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * FSRS-6 移植对齐测试。
 *
 * 期望值由 py-fsrs 6.3.4 生成（Scheduler(enable_fuzzing=False)），
 * 覆盖：首次评分、学习步推进、长期复习、同日短期复习、重学路径。
 */
class FsrsSchedulerTest {

    private val scheduler = FsrsScheduler()
    private val t0: Long = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()

    private fun newCard() = FsrsCard(dueAt = t0)

    private fun assertCard(
        state: Int,
        step: Int?,
        stability: Double,
        difficulty: Double,
        dueIso: String,
        actual: FsrsCard,
    ) {
        assertEquals("state", state, actual.state)
        if (step == null) assertNull("step", actual.step) else assertEquals("step", step, actual.step)
        assertNotNull("stability", actual.stability)
        assertNotNull("difficulty", actual.difficulty)
        assertEquals("stability", stability, actual.stability!!, 1e-9)
        assertEquals("difficulty", difficulty, actual.difficulty!!, 1e-9)
        assertEquals("due", Instant.parse(dueIso).toEpochMilli(), actual.dueAt)
    }

    @Test
    fun `first review matches py-fsrs for all ratings`() {
        val again = scheduler.review(newCard(), FsrsRating.AGAIN, t0)
        assertCard(1, 0, 0.212, 6.4133, "2026-01-01T00:01:00Z", again)

        val hard = scheduler.review(newCard(), FsrsRating.HARD, t0)
        assertCard(1, 0, 1.2931, 5.112170705601, "2026-01-01T00:05:30Z", hard)

        val good = scheduler.review(newCard(), FsrsRating.GOOD, t0)
        assertCard(1, 1, 2.3065, 2.118103970459, "2026-01-01T00:10:00Z", good)

        val easy = scheduler.review(newCard(), FsrsRating.EASY, t0)
        assertCard(2, null, 8.2956, 1.0, "2026-01-09T00:00:00Z", easy)
    }

    @Test
    fun `learning and review sequence matches py-fsrs`() {
        var card = newCard()

        card = scheduler.review(card, FsrsRating.GOOD, t0)
        assertCard(1, 1, 2.3065, 2.118103970459, "2026-01-01T00:10:00Z", card)

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-01T00:10:00Z"))
        assertCard(2, null, 2.3065, 2.111214235785, "2026-01-03T00:10:00Z", card)

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-02T00:00:00Z"))
        assertCard(2, null, 2.3065, 2.104331390846, "2026-01-04T00:00:00Z", card)

        card = scheduler.review(card, FsrsRating.HARD, ts("2026-01-05T00:00:00Z"))
        assertCard(2, null, 9.245614156607, 4.743715608384, "2026-01-14T00:00:00Z", card)

        card = scheduler.review(card, FsrsRating.AGAIN, ts("2026-01-06T00:00:00Z"))
        assertCard(3, 0, 1.16669443162, 8.257523432506, "2026-01-06T00:10:00Z", card)

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-07T00:00:00Z"))
        assertCard(2, null, 2.668604285424, 8.244494278371, "2026-01-10T00:00:00Z", card)

        card = scheduler.review(card, FsrsRating.EASY, ts("2026-01-10T00:00:00Z"))
        assertCard(2, null, 9.511161235597, 7.643114442066, "2026-01-20T00:00:00Z", card)
    }

    @Test
    fun `long delayed review matches py-fsrs for all ratings`() {
        val reviewAt = ts("2026-01-31T00:00:00Z")

        fun card() = FsrsCard(
            state = CardState.REVIEW,
            step = null,
            stability = 10.0,
            difficulty = 5.0,
            dueAt = t0,
            lastReviewAt = t0,
        )

        assertCard(
            3, 0, 1.616216287212, 8.341762369297, "2026-01-31T00:10:00Z",
            scheduler.review(card(), FsrsRating.AGAIN, reviewAt),
        )
        assertCard(
            2, null, 36.195548024604, 6.665995369297, "2026-03-08T00:00:00Z",
            scheduler.review(card(), FsrsRating.HARD, reviewAt),
        )
        assertCard(
            2, null, 53.557612279022, 4.990228369297, "2026-03-26T00:00:00Z",
            scheduler.review(card(), FsrsRating.GOOD, reviewAt),
        )
        assertCard(
            2, null, 91.579052037379, 3.314461369297, "2026-05-03T00:00:00Z",
            scheduler.review(card(), FsrsRating.EASY, reviewAt),
        )
    }

    @Test
    fun `same day short term review matches py-fsrs`() {
        val reviewCard = FsrsCard(
            state = CardState.REVIEW,
            step = null,
            stability = 10.0,
            difficulty = 5.0,
            dueAt = t0,
            lastReviewAt = t0,
        )
        val updated = scheduler.review(reviewCard, FsrsRating.GOOD, ts("2026-01-01T00:30:00Z"))
        assertCard(2, null, 10.0, 4.990228369297, "2026-01-11T00:30:00Z", updated)
    }

    @Test
    fun `relearning path matches py-fsrs`() {
        val reviewCard = FsrsCard(
            state = CardState.REVIEW,
            step = null,
            stability = 10.0,
            difficulty = 5.0,
            dueAt = t0,
            lastReviewAt = t0,
        )
        var card = scheduler.review(reviewCard, FsrsRating.AGAIN, ts("2026-01-31T00:00:00Z"))
        assertCard(3, 0, 1.616216287212, 8.341762369297, "2026-01-31T00:10:00Z", card)

        card = scheduler.review(card, FsrsRating.GOOD, ts("2026-01-31T00:10:00Z"))
        assertCard(2, null, 1.645384368375, 8.328648976224, "2026-02-02T00:10:00Z", card)
    }

    @Test
    fun `retrievability decays with elapsed time`() {
        val card = FsrsCard(
            state = CardState.REVIEW,
            step = null,
            stability = 10.0,
            difficulty = 5.0,
            dueAt = t0,
            lastReviewAt = t0,
        )
        assertEquals(1.0, scheduler.retrievability(card, t0), 1e-9)
        val afterTenDays = scheduler.retrievability(card, t0 + 10L * FsrsParameters.DAY_MS)
        assertEquals(0.9, afterTenDays, 0.01)
        assertEquals(0.0, scheduler.retrievability(newCard(), t0), 0.0)
    }

    @Test
    fun `interval is clamped to bounds`() {
        val longCard = FsrsCard(
            state = CardState.REVIEW,
            step = null,
            stability = 100_000.0,
            difficulty = 5.0,
            dueAt = t0,
            lastReviewAt = t0,
        )
        val updated = scheduler.review(longCard, FsrsRating.GOOD, t0 + 1000L * FsrsParameters.DAY_MS)
        val days = (updated.dueAt - (t0 + 1000L * FsrsParameters.DAY_MS)) / FsrsParameters.DAY_MS
        assertEquals(36500L, days)

        val easyNew = scheduler.review(newCard(), FsrsRating.EASY, t0)
        assert(easyNew.dueAt - t0 >= FsrsParameters.DAY_MS) { "间隔至少 1 天" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid rating throws`() {
        scheduler.review(newCard(), 0, t0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid parameter count throws`() {
        FsrsScheduler(parameters = DoubleArray(20))
    }

    private fun ts(iso: String): Long = Instant.parse(iso).toEpochMilli()
}
