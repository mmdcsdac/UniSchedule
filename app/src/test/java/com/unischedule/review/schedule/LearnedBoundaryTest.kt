package com.unischedule.review.schedule

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 知识体系边界：只出「学过的 + 马上要学的」。
 *
 * 三条规则各自都要有测试 —— 少一条就会出现「导入成功但一道题都不出」这种
 * 最难解释的故障。
 */
class LearnedBoundaryTest {

    @Test
    fun `没标课时的题永远可出`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = null, hasProgress = true, effectiveLearned = 0)
        )
    }

    @Test
    fun `课程没设进度时不限制`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 99, hasProgress = false, effectiveLearned = 0)
        )
    }

    @Test
    fun `已学范围内的题可出`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 5, hasProgress = true, effectiveLearned = 6)
        )
    }

    @Test
    fun `边界上正好是已学课时 可出`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 6, hasProgress = true, effectiveLearned = 6)
        )
    }

    @Test
    fun `超出已学一课时 仍然可出 马上要学`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 7, hasProgress = true, effectiveLearned = 6)
        )
    }

    @Test
    fun `超出两课时 不可出`() {
        assertFalse(
            LearnedBoundary.isEligible(lessonIndex = 8, hasProgress = true, effectiveLearned = 6)
        )
    }

    @Test
    fun `提前量把边界推后`() {
        // 已学 6 + 提前 2 → 有效 8，第 9 课时（马上要学）可出，第 10 不可
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 9, hasProgress = true, effectiveLearned = 8)
        )
        assertFalse(
            LearnedBoundary.isEligible(lessonIndex = 10, hasProgress = true, effectiveLearned = 8)
        )
    }

    @Test
    fun `延后到负数时边界按0算 不会把已学的也挡掉`() {
        assertTrue(
            LearnedBoundary.isEligible(lessonIndex = 1, hasProgress = true, effectiveLearned = -5)
        )
    }

    @Test
    fun `lookahead 可调 设0就只出已学的`() {
        assertFalse(
            LearnedBoundary.isEligible(
                lessonIndex = 7, hasProgress = true, effectiveLearned = 6, lookahead = 0
            )
        )
        assertTrue(
            LearnedBoundary.isEligible(
                lessonIndex = 6, hasProgress = true, effectiveLearned = 6, lookahead = 0
            )
        )
    }
}
