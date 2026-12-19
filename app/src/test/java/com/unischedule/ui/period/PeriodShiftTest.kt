package com.unischedule.ui.period

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime

/**
 * 「智能计算」的平移规则。
 *
 * 锁住的重点：只动后面的、前面不动；越界的丢弃而不是环绕。
 */
class PeriodShiftTest {

    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

    private val slots = mapOf(
        1 to (t(8, 0) to t(8, 45)),
        2 to (t(8, 55) to t(9, 40)),
        3 to (t(10, 10) to t(10, 55)),
        4 to (t(11, 5) to t(11, 50))
    )

    @Test
    fun `改第一节 后面整体平移`() {
        // 第 1 节 08:00 → 08:30，则后面各节都往后 30 分钟
        val shifted = PeriodShift.shiftAfter(slots, editedPeriod = 1, deltaMinutes = 30)

        assertEquals(t(8, 0) to t(8, 45), shifted[1])   // 被编辑的那节本身不动
        assertEquals(t(9, 25) to t(10, 10), shifted[2])
        assertEquals(t(10, 40) to t(11, 25), shifted[3])
        assertEquals(t(11, 35) to t(12, 20), shifted[4])
    }

    @Test
    fun `改中间一节 只有它后面的动`() {
        val shifted = PeriodShift.shiftAfter(slots, editedPeriod = 2, deltaMinutes = -10)

        assertEquals(t(8, 0) to t(8, 45), shifted[1])   // 前面不动
        assertEquals(t(8, 55) to t(9, 40), shifted[2])  // 被编辑的不动
        assertEquals(t(10, 0) to t(10, 45), shifted[3]) // 后面 -10 分钟
        assertEquals(t(10, 55) to t(11, 40), shifted[4])
    }

    @Test
    fun `平移量为零时原样返回`() {
        assertEquals(slots, PeriodShift.shiftAfter(slots, editedPeriod = 1, deltaMinutes = 0))
    }

    @Test
    fun `越过后半夜的节次被丢弃而不是环绕`() {
        // 把第 1 节往后推 16 小时，后面的课会跨过零点
        val shifted = PeriodShift.shiftAfter(slots, editedPeriod = 1, deltaMinutes = 16 * 60)

        assertEquals(t(8, 0) to t(8, 45), shifted[1])
        assertEquals("跨零点的后续节次应被丢弃", 1, shifted.size)
    }

    @Test
    fun `没设过时间的节次不会凭空生成`() {
        val sparse = mapOf(
            1 to (t(8, 0) to t(8, 45)),
            5 to (t(14, 0) to t(14, 45))
        )
        val shifted = PeriodShift.shiftAfter(sparse, editedPeriod = 1, deltaMinutes = 30)

        assertEquals(2, shifted.size)
        assertEquals(t(14, 30) to t(15, 15), shifted[5])
        assertEquals("第 2-4 节本来就没有，不该被造出来", null, shifted[2])
    }

    @Test
    fun `从改前改后算平移量`() {
        assertEquals(30L, PeriodShift.deltaOf(t(8, 0), t(8, 30)))
        assertEquals(-20L, PeriodShift.deltaOf(t(10, 10), t(9, 50)))
        assertEquals(0L, PeriodShift.deltaOf(t(8, 0), t(8, 0)))
    }

    @Test
    fun `原本没设过时间时平移量为零`() {
        assertEquals(0L, PeriodShift.deltaOf(null, t(9, 0)))
    }

    @Test
    fun `负向平移到凌晨的节次也被丢弃`() {
        val early = mapOf(
            1 to (t(0, 30) to t(1, 15)),
            2 to (t(1, 25) to t(2, 10))
        )
        val shifted = PeriodShift.shiftAfter(early, editedPeriod = 1, deltaMinutes = -60)
        assertEquals("第 2 节被推到 00:25，仍在当天内，保留", 2, shifted.size)
        assertEquals(t(0, 25) to t(1, 10), shifted[2])
    }
}
