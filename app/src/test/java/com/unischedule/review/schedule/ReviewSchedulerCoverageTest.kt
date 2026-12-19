package com.unischedule.review.schedule

import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 科目覆盖：一次练习里，每门有货的课至少轮到一次。
 *
 * 背景：用户建了 7 门课的题库，某门课（医学统计学）在「其它」档里
 * 只有 4 个名额、却有几百道题竞争，结果整场都没出现。
 */
class ReviewSchedulerCoverageTest {

    private val today = LocalDate.of(2026, 11, 10)

    private val context = ScheduleContext(
        today = today,
        todayCourses = setOf("物理诊断学", "预防医学"),
        tomorrowCourses = setOf("病理学", "药理学")
    )

    private fun cand(id: String, course: String) =
        ScheduleCandidate(id = id, course = course, nextReviewAt = today)

    @Test
    fun `其它档里每门课都能轮到`() {
        val list = mutableListOf<ScheduleCandidate>()
        // 三门非今日课程，其中医学统计学题最多、id 排最后（最容易被挤掉）
        repeat(40) { list += cand("psy_$it", "医学心理学") }
        repeat(40) { list += cand("sta_$it", "医学统计学") }
        repeat(40) { list += cand("pat_$it", "病理生理学") }

        val ranked = ReviewScheduler.rank(list, context, list.size)
        val picked = ReviewScheduler.mixByCourse(ranked, context, 6)
            .map { it.candidate.course }

        assertTrue("医学统计学必须出现：$picked", "医学统计学" in picked)
        assertTrue("医学心理学必须出现：$picked", "医学心理学" in picked)
        assertTrue("病理生理学必须出现：$picked", "病理生理学" in picked)
    }

    @Test
    fun `今日有课的三门也不会被某一门占满`() {
        val list = mutableListOf<ScheduleCandidate>()
        repeat(60) { list += cand("pd_$it", "物理诊断学") }
        repeat(60) { list += cand("pv_$it", "预防医学") }
        repeat(60) { list += cand("other_$it", "医学统计学") }

        val ranked = ReviewScheduler.rank(list, context, list.size)
        val picked = ReviewScheduler.mixByCourse(ranked, context, 8)
            .map { it.candidate.course }

        val todayCount = picked.count { it == "物理诊断学" || it == "预防医学" }
        // 今日档 60% ≈ 5 题，两门课都应出现
        assertTrue("两门今日课程都要有：$picked", picked.contains("物理诊断学"))
        assertTrue("两门今日课程都要有：$picked", picked.contains("预防医学"))
        assertTrue("占比不应超过 60% 太多：$picked", todayCount <= 6)
    }

    @Test
    fun `只有一门课时就是纯排序 不做铺开`() {
        val list = (1..20).map { cand("only_$it", "医学统计学") }
        val ranked = ReviewScheduler.rank(list, context, list.size)
        val picked = ReviewScheduler.mixByCourse(ranked, context, 5)

        assertTrue(picked.all { it.candidate.course == "医学统计学" })
        assertTrue(picked.size == 5)
    }
}
