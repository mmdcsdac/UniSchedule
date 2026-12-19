package com.unischedule.review.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 看板统计。
 *
 * 重点：打卡连续性的「今天还没做不算断」、已掌握的「≥3 次且最近一次正确」、
 * 以及题目被删后「已掌握」不再计入但总做题数保留。
 */
class ReviewStatsCalculatorTest {

    private val today = LocalDate.of(2026, 11, 9)

    private fun log(course: String, correct: Boolean, date: LocalDate, id: String = "q") =
        AnswerLog(id, course, correct, date)

    private fun question(
        id: String,
        course: String,
        reps: Int,
        lastCorrect: Boolean?
    ) = QuestionState(id, course, reps, lastCorrect)

    @Test
    fun `总数 今日数 正确率`() {
        val logs = listOf(
            log("内科学", true, today),
            log("内科学", false, today),
            log("外科学", true, today.minusDays(2))
        )
        val stats = ReviewStatsCalculator.compute(logs, emptyList(), today)

        assertEquals(3, stats.totalAnswered)
        assertEquals(2, stats.todayAnswered)
        assertEquals(2.0 / 3.0, stats.accuracy, 1e-9)
    }

    @Test
    fun `没有记录时不崩且正确率为0`() {
        val stats = ReviewStatsCalculator.compute(emptyList(), emptyList(), today)

        assertEquals(0, stats.totalAnswered)
        assertEquals(0, stats.todayAnswered)
        assertEquals(0.0, stats.accuracy, 1e-9)
        assertEquals(0, stats.streakDays)
        assertEquals(7, stats.trend.size)
        assertFalse(stats.hints.hasAny)
    }

    @Test
    fun `连续打卡从今天往回数`() {
        val days = setOf(today, today.minusDays(1), today.minusDays(2))
        assertEquals(3, ReviewStatsCalculator.streak(days, today))
    }

    @Test
    fun `今天还没做题但昨天做了 连续天数不清零`() {
        val days = setOf(today.minusDays(1), today.minusDays(2))
        assertEquals(2, ReviewStatsCalculator.streak(days, today))
    }

    @Test
    fun `断了一整天 连续归零`() {
        val days = setOf(today.minusDays(2), today.minusDays(3))
        assertEquals(0, ReviewStatsCalculator.streak(days, today))
    }

    @Test
    fun `近7天趋势 长度7 含今天 且空日为0`() {
        val logs = listOf(
            log("内科", true, today),
            log("内科", true, today),
            log("内科", false, today.minusDays(3))
        )
        val stats = ReviewStatsCalculator.compute(logs, emptyList(), today)

        assertEquals(7, stats.trend.size)
        assertEquals(today, stats.trend.last().date)
        assertEquals(today.minusDays(6), stats.trend.first().date)
        assertEquals(2, stats.trend.last().count)
        assertEquals(1, stats.trend.first { it.date == today.minusDays(3) }.count)
        assertEquals(0, stats.trend.first { it.date == today.minusDays(1) }.count)
    }

    @Test
    fun `超出7天的记录不进趋势 但仍计入总做题数`() {
        val logs = listOf(log("内科", true, today.minusDays(20)))
        val stats = ReviewStatsCalculator.compute(logs, emptyList(), today)

        assertEquals(1, stats.totalAnswered)
        assertEquals(0, stats.trend.sumOf { it.count })
    }

    @Test
    fun `各课程正确率 按做题数降序`() {
        val logs = listOf(
            log("外科学", true, today),
            log("内科学", true, today),
            log("内科学", false, today),
            log("内科学", true, today)
        )
        val stats = ReviewStatsCalculator.compute(logs, emptyList(), today)

        assertEquals("内科学", stats.perCourse.first().course)
        assertEquals(3, stats.perCourse.first().answered)
        assertEquals(2.0 / 3.0, stats.perCourse.first().accuracy, 1e-9)
        assertEquals(1.0, stats.perCourse.last().accuracy, 1e-9)
    }

    @Test
    fun `已掌握要求重复次数达3且最近一次正确`() {
        val questions = listOf(
            question("q1", "内科学", 3, true),   // 掌握
            question("q2", "内科学", 2, true),   // 次数不够
            question("q3", "内科学", 5, false),  // 最近一次错
            question("q4", "外科学", 4, null)     // 无流水
        )
        val stats = ReviewStatsCalculator.compute(emptyList(), questions, today)

        assertEquals(1, stats.mastered)
        assertEquals(4, stats.totalQuestions)
        assertEquals(0.25, stats.masteryRate, 1e-9)
        val internal = stats.masteryByCourse.first { it.course == "内科学" }
        assertEquals(1, internal.mastered)
        assertEquals(3, internal.total)
    }

    @Test
    fun `题目被删后 已掌握不再计入但总做题数保留`() {
        // questions 里只剩 q2；q1 的流水还在（删包不删流水）
        val logs = listOf(log("内科学", true, today, "q1"), log("内科学", true, today, "q2"))
        val questions = listOf(question("q2", "内科学", 3, true))
        val stats = ReviewStatsCalculator.compute(logs, questions, today)

        assertEquals(2, stats.totalAnswered)
        assertEquals(1, stats.mastered)
        assertEquals(1, stats.totalQuestions)
    }

    @Test
    fun `正确率低于60给鼓励 高于90给状态火热`() {
        assertTrue(ReviewStatsCalculator.hints(0.5, 10, 0).encourage)
        assertTrue(ReviewStatsCalculator.hints(0.95, 10, 0).onFire)
        assertFalse(ReviewStatsCalculator.hints(0.75, 10, 0).hasAny)
        // 没做题时不该给任何判断
        assertFalse(ReviewStatsCalculator.hints(0.0, 0, 0).hasAny)
    }

    @Test
    fun `连续7天给徽章`() {
        assertTrue(ReviewStatsCalculator.hints(0.8, 10, 7).streakBadge)
        assertFalse(ReviewStatsCalculator.hints(0.8, 10, 6).streakBadge)
    }

    @Test
    fun `无课程字段的流水也计入总正确率`() {
        val logs = listOf(AnswerLog("q", "未分类", true, today))
        val stats = ReviewStatsCalculator.compute(logs, emptyList(), today)
        assertEquals(1.0, stats.accuracy, 1e-9)
        assertEquals("未分类", stats.perCourse.single().course)
    }
}
