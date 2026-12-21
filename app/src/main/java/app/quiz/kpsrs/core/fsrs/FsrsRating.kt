package app.quiz.kpsrs.core.fsrs

/**
 * FSRS 四档评分，取值与 py-fsrs 的 Rating 枚举保持一致。
 *
 * - [AGAIN] = 1：完全忘记
 * - [HARD] = 2：困难
 * - [GOOD] = 3：良好
 * - [EASY] = 4：简单
 */
object FsrsRating {

    const val AGAIN = 1
    const val HARD = 2
    const val GOOD = 3
    const val EASY = 4

    /** 评分是否在合法区间 [1, 4]。 */
    @JvmStatic
    fun isValid(rating: Int): Boolean = rating in AGAIN..EASY
}
