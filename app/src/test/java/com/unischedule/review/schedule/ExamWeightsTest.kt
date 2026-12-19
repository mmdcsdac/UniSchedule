package com.unischedule.review.schedule

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** 考试加权曲线：默认值、边界、用户自定义、夹紧 */
class ExamWeightsTest {

    private val today = LocalDate.of(2026, 11, 10)
    private val defaults = ExamWeights()

    private fun weight(daysLeft: Long) = defaults.weightFor(today, today.plusDays(daysLeft))

    @Test
    fun `默认曲线按档位取值`() {
        assertEquals(3.0, weight(0), 1e-9)
        assertEquals(3.0, weight(3), 1e-9)
        assertEquals(2.5, weight(4), 1e-9)
        assertEquals(2.5, weight(7), 1e-9)
        assertEquals(2.0, weight(8), 1e-9)
        assertEquals(2.0, weight(14), 1e-9)
        assertEquals(1.0, weight(15), 1e-9)
    }

    @Test
    fun `考试已过 走 past 档`() {
        assertEquals(0.1, weight(-1), 1e-9)
        assertEquals(0.1, weight(-30), 1e-9)
    }

    @Test
    fun `用户自定义曲线生效`() {
        // 考前两周就开始冲：把最后两档调高
        val cram = ExamWeights(urgent = 4.0, near = 3.0, soon = 2.5)
        assertEquals(4.0, cram.weightFor(2), 1e-9)
        assertEquals(3.0, cram.weightFor(6), 1e-9)
        assertEquals(2.5, cram.weightFor(12), 1e-9)
        assertEquals(1.0, cram.weightFor(30), 1e-9)
    }

    @Test
    fun `把曲线调平 就变成不看时间`() {
        // 三档都设成 2.0（包括「无考试」那档），权重就不再随距离变化
        val flat = ExamWeights(urgent = 2.0, near = 2.0, soon = 2.0, none = 2.0)
        assertEquals(2.0, flat.weightFor(1), 1e-9)
        assertEquals(2.0, flat.weightFor(10), 1e-9)
        assertEquals(2.0, flat.weightFor(100), 1e-9)
    }

    @Test
    fun `clamp 按 0_5 对齐并夹在区间内`() {
        assertEquals(3.0, ExamWeights.clamp(3.0), 1e-9)
        assertEquals(3.0, ExamWeights.clamp(3.24), 1e-9) // 6.48 → 6 档
        assertEquals(3.5, ExamWeights.clamp(3.4), 1e-9) // 6.8 → 7 档
        assertEquals(0.5, ExamWeights.clamp(0.0), 1e-9)
        assertEquals(0.5, ExamWeights.clamp(-2.0), 1e-9)
        assertEquals(5.0, ExamWeights.clamp(99.0), 1e-9)
    }

    @Test
    fun `越界构造会抛异常`() {
        try {
            ExamWeights(urgent = 9.0)
            throw AssertionError("应该拒绝越界权重")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }
}
