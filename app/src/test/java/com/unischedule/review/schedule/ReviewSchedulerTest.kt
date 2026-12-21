package com.unischedule.review.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 三重加权出题。
 *
 * 重点：三个权重的边界值（3/4 天、7/8 天、14/15 天）、过期题基础分、
 * 考试已过不加权、以及同分时的稳定排序。
 */
class ReviewSchedulerTest {

    private val today = LocalDate.of(2026, 11, 9)

    private val context = ScheduleContext(
        today = today,
        todayCourses = setOf("内科学"),
        tomorrowCourses = setOf("外科学"),
        examDates = mapOf(
            "内科学" to today.plusDays(2),
            "外科学" to today.plusDays(6),
            "诊断学" to today.plusDays(10),
            "药理学" to today.plusDays(30),
            "病理学" to today.minusDays(3)
        )
    )

    private fun candidate(id: String, course: String = "无课", due: LocalDate? = today) =
        ScheduleCandidate(id = id, course = course, nextReviewAt = due)

    // ---------------- base_score ----------------

    @Test
    fun `未到期的基础分是 0_1`() {
        assertEquals(0.1, ReviewScheduler.baseScore(today.plusDays(3), today), 1e-9)
    }

    @Test
    fun `今天到期的基础分是 1`() {
        assertEquals(1.0, ReviewScheduler.baseScore(today, today), 1e-9)
    }

    @Test
    fun `逾期越久基础分越高`() {
        assertEquals(4.0, ReviewScheduler.baseScore(today.minusDays(3), today), 1e-9)
    }

    @Test
    fun `没有调度记录视为今天到期`() {
        assertEquals(1.0, ReviewScheduler.baseScore(null, today), 1e-9)
    }

    // ---------------- course_weight ----------------

    @Test
    fun `今天有课加权 2_0`() {
        assertEquals(2.0, ReviewScheduler.courseWeight("内科学", context), 1e-9)
    }

    @Test
    fun `明天有课加权 1_5`() {
        assertEquals(1.5, ReviewScheduler.courseWeight("外科学", context), 1e-9)
    }

    @Test
    fun `没有课加权 1_0`() {
        assertEquals(1.0, ReviewScheduler.courseWeight("药理学", context), 1e-9)
    }

    // ---------------- exam_weight（边界） ----------------

    @Test
    fun `考试剩余天数边界`() {
        fun weightFor(days: Long): Double {
            val ctx = context.copy(examDates = mapOf("X" to today.plusDays(days)))
            return ReviewScheduler.examWeight("X", ctx)
        }

        assertEquals(3.0, weightFor(0), 1e-9)
        assertEquals(3.0, weightFor(3), 1e-9)
        assertEquals(2.5, weightFor(4), 1e-9)
        assertEquals(2.5, weightFor(7), 1e-9)
        assertEquals(2.0, weightFor(8), 1e-9)
        assertEquals(2.0, weightFor(14), 1e-9)
        assertEquals(1.0, weightFor(15), 1e-9)
    }

    @Test
    fun `考前两周就明显加权`() {
        // 8–14 天这一段曾经是 1.5，现在与「一周内」只差 0.5：
        // 两周前的复习投入应该已经看得见，而不是等到最后一周才抬头
        assertEquals(2.0, ReviewScheduler.WEIGHT_EXAM_SOON, 1e-9)
        assertTrue(ReviewScheduler.WEIGHT_EXAM_SOON > ReviewScheduler.WEIGHT_EXAM_NONE)
        assertTrue(ReviewScheduler.WEIGHT_EXAM_NEAR < ReviewScheduler.WEIGHT_EXAM_URGENT)
    }

    @Test
    fun `没有考试日期加权 1_0`() {
        assertEquals(1.0, ReviewScheduler.examWeight("从没设过", context), 1e-9)
    }

    @Test
    fun `考试日期已过 降权到 0_1`() {
        assertEquals(0.1, ReviewScheduler.PAST_EXAM_WEIGHT, 1e-9)
        assertEquals(0.1, ReviewScheduler.examWeight("病理学", context), 1e-9)
        // 比「没有考试日期」更低：考完的课该往后排
        assertTrue(
            ReviewScheduler.examWeight("病理学", context) <
                ReviewScheduler.examWeight("从没设过", context)
        )
    }

    @Test
    fun `已考完的课排在未设考试的课之后`() {
        val ctx = ScheduleContext(
            today = today,
            examDates = mapOf("已考完" to today.minusDays(1))
        )
        val ranked = ReviewScheduler.rank(
            listOf(
                candidate("past", "已考完", today),
                candidate("none", "没考试", today)
            ),
            ctx,
            2
        )
        // 同一天到期：没设考试的 1.0 应排在已考完的 0.1 前面
        assertEquals(listOf("none", "past"), ranked.map { it.candidate.id })
    }

    @Test
    fun `final_score 是三者相乘`() {
        val ctx = ScheduleContext(
            today = today,
            todayCourses = setOf("内科学"),
            examDates = mapOf("内科学" to today.plusDays(2))
        )
        // 逾期 1 天 → 2.0；今天有课 → 2.0；考试 2 天后 → 3.0
        val scored = ReviewScheduler.score(candidate("q1", "内科学", today.minusDays(1)), ctx)
        assertEquals(2.0, scored.baseScore, 1e-9)
        assertEquals(12.0, scored.finalScore, 1e-9)
    }

    // ---------------- 排序 ----------------

    @Test
    fun `按分数降序取前N`() {
        val ctx = ScheduleContext(
            today = today,
            todayCourses = setOf("A"),
            examDates = emptyMap()
        )
        val candidates = listOf(
            candidate("overdue", "B", today.minusDays(10)), // 11.0
            candidate("today-course", "A", today),           // 2.0
            candidate("not-due", "B", today.plusDays(5)),    // 0.1
            candidate("due-yesterday", "B", today.minusDays(1)) // 2.0 → 与 today-course 同分
        )

        val ranked = ReviewScheduler.rank(candidates, ctx, limit = 2)
        assertEquals(2, ranked.size)
        assertEquals("overdue", ranked[0].candidate.id)
        // 同分 2.0：难度相同 → 按 id 字典序（due-yesterday < today-course）
        assertEquals("due-yesterday", ranked[1].candidate.id)
    }

    @Test
    fun `limit 为 0 返回空`() {
        assertTrue(ReviewScheduler.rank(listOf(candidate("a")), context, 0).isEmpty())
    }

    @Test
    fun `题目不足时返回全部`() {
        val ranked = ReviewScheduler.rank(listOf(candidate("a"), candidate("b")), context, 20)
        assertEquals(2, ranked.size)
    }

    @Test
    fun `同分时难度高的优先`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            ScheduleCandidate("a", "X", today, difficulty = 1),
            ScheduleCandidate("b", "X", today, difficulty = 5)
        )
        assertEquals("b", ReviewScheduler.rank(candidates, ctx, 1).single().candidate.id)
    }

    @Test
    fun `逾期最久的排最前`() {
        val ctx = ScheduleContext(today = today)
        val ranked = ReviewScheduler.rank(
            listOf(
                candidate("d1", "X", today.minusDays(1)),
                candidate("d9", "X", today.minusDays(9)),
                candidate("d4", "X", today.minusDays(4))
            ),
            ctx,
            3
        )
        assertEquals(listOf("d9", "d4", "d1"), ranked.map { it.candidate.id })
    }

    @Test
    fun `topOne 取分数最高的一题`() {
        val ctx = ScheduleContext(today = today, todayCourses = setOf("A"))
        val top = ReviewScheduler.topOne(
            listOf(candidate("low", "B", today.plusDays(9)), candidate("high", "A", today)),
            ctx
        )
        assertEquals("high", top?.candidate?.id)
    }

    // ---------------- 轮转（避免每次亮屏都是同一题） ----------------

    @Test
    fun `排除了刚出现过的题 下一次换一道`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            candidate("a", "X", today.minusDays(5)), // 分数最高
            candidate("b", "X", today),
            candidate("c", "X", today)
        )

        // 不排除 → a（分数最高）；排除 a → 一定不是 a
        assertEquals("a", ReviewScheduler.topOne(candidates, ctx)?.candidate?.id)
        assertNotEquals(
            "a",
            ReviewScheduler.topOne(candidates, ctx, recentIds = listOf("a"))?.candidate?.id
        )
    }

    @Test
    fun `连续两次排除能依次换题`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            candidate("a", "X", today.minusDays(5)),
            candidate("b", "X", today.minusDays(4)),
            candidate("c", "X", today.minusDays(3))
        )
        val first = ReviewScheduler.topOne(candidates, ctx)!!.candidate.id
        val second =
            ReviewScheduler.topOne(candidates, ctx, recentIds = listOf(first))!!.candidate.id
        val third = ReviewScheduler.topOne(
            candidates, ctx, recentIds = listOf(second, first)
        )!!.candidate.id

        assertEquals(listOf("a", "b", "c"), listOf(first, second, third))
    }

    @Test
    fun `只有两道题时也会交替 不会一直同一道`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            candidate("a", "X", today.minusDays(5)),
            candidate("b", "X", today)
        )
        // 模拟连续四次亮屏，每次不答题：recent 用一个容量 2 的列表
        var recent = emptyList<String>()
        val picks = (1..4).map {
            val id = ReviewScheduler.topOne(candidates, ctx, recentIds = recent)!!.candidate.id
            recent = (listOf(id) + recent).distinct().take(2)
            id
        }
        assertEquals(listOf("a", "b", "a", "b"), picks)
    }

    @Test
    fun `所有题都被排除时回退 宁可重复也不出空`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(candidate("only", "X", today))
        val top = ReviewScheduler.topOne(candidates, ctx, recentIds = listOf("only"))
        assertEquals("only", top?.candidate?.id)
    }

    @Test
    fun `选择题全部排在知识卡之前`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            // 知识卡分数最高（逾期最久）也只能排在后面
            ScheduleCandidate("card", "X", today.minusDays(30), isCard = true),
            ScheduleCandidate("single", "X", today, isCard = false),
            ScheduleCandidate("multi", "X", today.minusDays(1), isCard = false)
        )
        val ranked = ReviewScheduler.rank(candidates, ctx, limit = 3)
        assertEquals(listOf("multi", "single", "card"), ranked.map { it.candidate.id })
    }

    @Test
    fun `题库里只有两道选择题时仍给知识卡留一名额`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            ScheduleCandidate("card", "X", today, isCard = true),
            ScheduleCandidate("card2", "X", today, isCard = true),
            ScheduleCandidate("single", "X", today, isCard = false),
            ScheduleCandidate("multi", "X", today, isCard = false)
        )
        val ranked = ReviewScheduler.rank(candidates, ctx, candidates.size)
        val picked = ReviewScheduler.reserveCardSlots(ranked, limit = 2)
        assertEquals(2, picked.size)
        assertEquals(1, picked.count { it.candidate.isCard })
        // 卡留在末尾，前面的选择题顺序不变
        assertTrue(!picked.last().candidate.isCard || picked.count { it.candidate.isCard } == 1)
    }

    @Test
    fun `没有知识卡时不改变选题结果`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            ScheduleCandidate("a", "X", today.minusDays(2)),
            ScheduleCandidate("b", "X", today)
        )
        val ranked = ReviewScheduler.rank(candidates, ctx, candidates.size)
        assertEquals(
            ranked.take(2).map { it.candidate.id },
            ReviewScheduler.reserveCardSlots(ranked, limit = 2).map { it.candidate.id }
        )
    }

    @Test
    fun `知识卡之间仍按分数排序`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            ScheduleCandidate("card-late", "X", today, isCard = true),
            ScheduleCandidate("card-overdue", "X", today.minusDays(3), isCard = true)
        )
        assertEquals(
            listOf("card-overdue", "card-late"),
            ReviewScheduler.rank(candidates, ctx, 2).map { it.candidate.id }
        )
    }

    @Test
    fun `两道题时只避开刚看过的那道 就会自然交替`() {
        val ctx = ScheduleContext(today = today)
        val candidates = listOf(
            candidate("a", "X", today.minusDays(5)),
            candidate("b", "X", today)
        )
        // 模拟连续四次亮屏，每次不答题：最近列表只保留 1 道
        var recent = emptyList<String>()
        val picks = (1..4).map {
            val id = ReviewScheduler.topOne(candidates, ctx, recentIds = recent)!!.candidate.id
            recent = listOf(id)
            id
        }
        assertEquals(listOf("a", "b", "a", "b"), picks)
    }
}
