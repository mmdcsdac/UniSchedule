package com.unischedule.review.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * SM-2 更新。
 *
 * 重点锁住：三次间隔递推（1 → 6 → ×EF）、答错归零、EF 下限 1.3、next_review_at 计算。
 */
class Sm2Test {

    private val today = LocalDate.of(2026, 11, 9)

    private fun state(
        reps: Int = 0,
        ef: Double = 2.5,
        interval: Int = 0
    ) = Sm2State(reps, ef, interval, today)

    @Test
    fun `第一次答对 间隔1天 且EF上升`() {
        val after = Sm2.update(state(), correct = true, today = today)

        assertEquals(1, after.repetitions)
        assertEquals(1, after.intervalDays)
        assertEquals(2.6, after.easeFactor, 1e-9)
        assertEquals(today.plusDays(1), after.nextReviewAt)
    }

    @Test
    fun `第二次答对 间隔6天`() {
        val after = Sm2.update(state(reps = 1, ef = 2.6, interval = 1), correct = true, today = today)

        assertEquals(2, after.repetitions)
        assertEquals(6, after.intervalDays)
        assertEquals(2.7, after.easeFactor, 1e-9)
        assertEquals(today.plusDays(6), after.nextReviewAt)
    }

    @Test
    fun `第三次答对 间隔等于上一次乘新EF`() {
        // 上一次 6 天、EF 2.7 → 新 EF 2.8 → 6*2.8 = 16.8 → 四舍五入 17
        val after = Sm2.update(state(reps = 2, ef = 2.7, interval = 6), correct = true, today = today)

        assertEquals(3, after.repetitions)
        assertEquals(17, after.intervalDays)
        assertEquals(2.8, after.easeFactor, 1e-9)
        assertEquals(today.plusDays(17), after.nextReviewAt)
    }

    @Test
    fun `答错 重复次数归零 间隔重置为1天`() {
        val after = Sm2.update(state(reps = 4, ef = 2.5, interval = 30), correct = false, today = today)

        assertEquals(0, after.repetitions)
        assertEquals(1, after.intervalDays)
        assertEquals(today.plusDays(1), after.nextReviewAt)
    }

    @Test
    fun `答错时 EF 也按公式下降`() {
        val after = Sm2.update(state(reps = 1, ef = 2.5, interval = 1), correct = false, today = today)
        // q=2 → delta = 0.1 - 3*(0.08 + 3*0.02) = 0.1 - 0.42 = -0.32
        assertEquals(2.18, after.easeFactor, 1e-9)
    }

    @Test
    fun `连续答错 EF 不会低于 1_3`() {
        var current = state(ef = 2.5)
        repeat(10) {
            current = Sm2.update(current, correct = false, today = today)
        }
        assertEquals(1.3, current.easeFactor, 1e-9)
    }

    @Test
    fun `EF 已在 1_3 时答对 仍可回升`() {
        val after = Sm2.update(state(reps = 0, ef = 1.3, interval = 1), correct = true, today = today)
        assertEquals(1.4, after.easeFactor, 1e-9)
    }

    @Test
    fun `间隔不会因为上次为0而算成0天`() {
        // 数据异常时（reps≥3 但 interval=0），仍要给出至少 1 天，绝不能"今天考完今天再考"
        val after = Sm2.update(state(reps = 3, ef = 2.5, interval = 0), correct = true, today = today)
        assertTrue(after.intervalDays >= 1)
    }

    @Test
    fun `质量分公式与经典 SM-2 一致`() {
        // q=5：+0.1；q=4：0；q=3：-0.14；q=2：-0.32
        assertEquals(2.6, Sm2.adjustEase(2.5, 5), 1e-9)
        assertEquals(2.5, Sm2.adjustEase(2.5, 4), 1e-9)
        assertEquals(2.36, Sm2.adjustEase(2.5, 3), 1e-9)
        assertEquals(2.18, Sm2.adjustEase(2.5, 2), 1e-9)
    }
}
