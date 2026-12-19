package com.unischedule.ui.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 周视图日期运算。
 *
 * 固定时区 Asia/Shanghai（中国无夏令时，但接口仍显式带时区，
 * 保证这类逻辑在其它时区的机器上也能跑、也能测）。
 */
class WeekMathTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `周中的某天取到周一零点`() {
        // 2026-09-10 是周四
        val monday = WeekMath.weekMonday(epoch(LocalDate.of(2026, 9, 10), 14, 30), zone)
        assertEquals(
            "2026-09-10（周四）所在周的周一应为 9月7日",
            epoch(LocalDate.of(2026, 9, 7), 0),
            monday
        )
    }

    @Test
    fun `周一当天零点不变`() {
        val monday = WeekMath.weekMonday(epoch(LocalDate.of(2026, 9, 7), 0), zone)
        assertEquals(epoch(LocalDate.of(2026, 9, 7), 0), monday)
    }

    @Test
    fun `周日深夜属于同一周`() {
        // 2026-09-13 是周日，23:59 仍在 9/7 那一周
        val monday = WeekMath.weekMonday(epoch(LocalDate.of(2026, 9, 13), 23, 59), zone)
        assertEquals(epoch(LocalDate.of(2026, 9, 7), 0), monday)
    }

    @Test
    fun `右开界是下一个周一零点`() {
        val monday = epoch(LocalDate.of(2026, 9, 7), 0)
        assertEquals(epoch(LocalDate.of(2026, 9, 14), 0), WeekMath.weekEndExclusive(monday, zone))
    }

    @Test
    fun `学期第一周周一是事件日期减周数`() {
        // 真实数据：最早事件 2026-08-31（周一）第 1 周
        val w1 = WeekMath.semesterWeek1Monday(
            epoch(LocalDate.of(2026, 8, 31), 8), 1, zone
        )
        assertEquals(epoch(LocalDate.of(2026, 8, 31), 0), w1)
    }

    @Test
    fun `最早事件不是周一也能反推`() {
        // 若最早事件是第 2 周的周三 → 第 1 周周一 = 它的周一 − 7 天
        val w1 = WeekMath.semesterWeek1Monday(
            epoch(LocalDate.of(2026, 9, 9), 10), 2, zone
        )
        assertEquals(epoch(LocalDate.of(2026, 8, 31), 0), w1)
    }

    @Test
    fun `无周次信息时返回 null`() {
        assertNull(
            WeekMath.semesterWeek1Monday(epoch(LocalDate.of(2026, 9, 1), 8), null, zone)
        )
    }

    @Test
    fun `周次计算`() {
        val w1 = epoch(LocalDate.of(2026, 8, 31), 0)
        assertEquals(1, WeekMath.weekNumberOf(epoch(LocalDate.of(2026, 8, 31), 0), w1))
        assertEquals(2, WeekMath.weekNumberOf(epoch(LocalDate.of(2026, 9, 7), 0), w1))
        assertEquals(20, WeekMath.weekNumberOf(epoch(LocalDate.of(2027, 1, 11), 0), w1))
        assertNull(WeekMath.weekNumberOf(epoch(LocalDate.of(2026, 8, 31), 0), null))
    }

    @Test
    fun `周内取日期`() {
        val monday = epoch(LocalDate.of(2026, 9, 7), 0)
        assertEquals(LocalDate.of(2026, 9, 7), WeekMath.dateAt(monday, 0, zone))
        assertEquals(LocalDate.of(2026, 9, 10), WeekMath.dateAt(monday, 3, zone))
        assertEquals(LocalDate.of(2026, 9, 13), WeekMath.dateAt(monday, 6, zone))
    }
}
