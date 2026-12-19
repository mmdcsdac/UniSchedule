package com.unischedule.review.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 配比：今天的课不能把一次练习全占了，预习与复习要留位置。
 *
 * 这些用例直接锁住「5 题全是今天的课」这个现象不再发生。
 */
class ReviewSchedulerMixTest {

    private val today = LocalDate.of(2026, 11, 10)

    private val context = ScheduleContext(
        today = today,
        todayCourses = setOf("物理诊断学"),
        tomorrowCourses = setOf("预防医学")
    )

    private fun cand(id: String, course: String, due: LocalDate = today) =
        ScheduleCandidate(id = id, course = course, nextReviewAt = due)

    private fun pick(
        candidates: List<ScheduleCandidate>,
        limit: Int
    ): List<String> {
        val ranked = ReviewScheduler.rank(candidates, context, candidates.size)
        return ReviewScheduler.mixByCourse(ranked, context, limit).map { it.candidate.id }
    }

    @Test
    fun `五题不会全给今天的课`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(10) { list += cand("today_$it", "物理诊断学") }
        repeat(10) { list += cand("tomorrow_$it", "预防医学") }
        repeat(10) { list += cand("other_$it", "药理学") }

        val ids = pick(list, 5)
        val todayCount = ids.count { it.startsWith("today") }
        val tomorrowCount = ids.count { it.startsWith("tomorrow") }
        val otherCount = ids.count { it.startsWith("other") }

        assertEquals(5, ids.size)
        assertTrue("今天的课不该全占：$ids", todayCount < 5)
        // 60/20/20 → 3/1/1 或接近
        assertTrue("今天应有 3 题左右：$todayCount", todayCount in 2..4)
        assertTrue("预习至少 1 题：$ids", tomorrowCount >= 1)
        assertTrue("复习至少 1 题：$ids", otherCount >= 1)
    }

    @Test
    fun `十题按 60-20-20 分配`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(20) { list += cand("today_$it", "物理诊断学") }
        repeat(20) { list += cand("tomorrow_$it", "预防医学") }
        repeat(20) { list += cand("other_$it", "药理学") }

        val ids = pick(list, 10)
        assertEquals(6, ids.count { it.startsWith("today") })
        assertEquals(2, ids.count { it.startsWith("tomorrow") })
        assertEquals(2, ids.count { it.startsWith("other") })
    }

    @Test
    fun `没有明天的课就退化成今天加复习`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(10) { list += cand("today_$it", "物理诊断学") }
        repeat(10) { list += cand("other_$it", "药理学") }

        val ids = pick(list, 5)
        assertEquals(5, ids.size)
        assertTrue(ids.count { it.startsWith("other") } >= 1)
        assertTrue(ids.count { it.startsWith("today") } >= 1)
    }

    @Test
    fun `只有今天的课时不硬凑 全部给今天`() {
        val list = (1..10).map { cand("today_$it", "物理诊断学") }
        val ids = pick(list, 5)
        assertEquals(5, ids.size)
        assertTrue(ids.all { it.startsWith("today") })
    }

    @Test
    fun `三题时每类至少一题`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(5) { list += cand("today_$it", "物理诊断学") }
        repeat(5) { list += cand("tomorrow_$it", "预防医学") }
        repeat(5) { list += cand("other_$it", "药理学") }

        val ids = pick(list, 3)
        assertEquals(3, ids.size)
        assertTrue(ids.any { it.startsWith("today") })
        assertTrue(ids.any { it.startsWith("tomorrow") })
        assertTrue(ids.any { it.startsWith("other") })
    }

    @Test
    fun `结果按原排名排序 今天的仍在前`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(10) { list += cand("today_$it", "物理诊断学") }
        repeat(10) { list += cand("other_$it", "药理学") }

        val ids = pick(list, 5)
        // 今天的题分数更高，所以第一题一定来自今天的课（具体是哪一道由 seed 决定）
        assertTrue(ids.first().startsWith("today"))
    }

    @Test
    fun `不足 limit 时返回全部`() {
        val list = listOf(cand("a", "物理诊断学"), cand("b", "药理学"))
        assertEquals(2, pick(list, 5).size)
    }

    @Test
    fun `同一 seed 顺序稳定 换 seed 会换题`() {
        val ctx = ScheduleContext(today = today, todayCourses = setOf("物理诊断学"))
        val list = (1..30).map { cand("q$it", "物理诊断学") }
        val ranked = ReviewScheduler.rank(list, ctx, list.size)

        val a1 = ReviewScheduler.rank(list, ctx, 5, seed = 1L).map { it.candidate.id }
        val a2 = ReviewScheduler.rank(list, ctx, 5, seed = 1L).map { it.candidate.id }
        val b = ReviewScheduler.rank(list, ctx, 5, seed = 2L).map { it.candidate.id }

        assertEquals(a1, a2)          // 同 seed 可复现
        assertNotEquals(a1, b)        // 换 seed 顺序变化
        assertEquals(5, a1.size)
    }

    @Test
    fun `复习题按课时铺开 不扎堆同一课时`() {
        val ctx = ScheduleContext(today = today, todayCourses = emptySet())
        // 课时 1 有 6 道，课时 2 有 3 道，课时 3 有 3 道 → 取 6 题时应尽量每轮各拿一道
        val list = buildList {
            repeat(6) { add(ScheduleCandidate("l1_$it", "药理学", today, lessonIndex = 1)) }
            repeat(3) { add(ScheduleCandidate("l2_$it", "药理学", today, lessonIndex = 2)) }
            repeat(3) { add(ScheduleCandidate("l3_$it", "药理学", today, lessonIndex = 3)) }
        }
        val ranked = ReviewScheduler.rank(list, ctx, list.size)
        val picked = ReviewScheduler.mixByCourse(ranked, ctx, 6, shareToday = 0.0, shareTomorrow = 0.0, shareOther = 1.0)
            .map { it.candidate.id }

        assertEquals(6, picked.size)
        // 前三个应覆盖三个不同课时
        val firstThreeLessons = picked.take(3).map { it.substringBefore('_') }.toSet()
        assertEquals(3, firstThreeLessons.size)
    }
}
