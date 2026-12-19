package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日视图的并行日程布局。
 *
 * 与周视图的关键差异：这里按**真实时间**判重叠，而不是按节次槽位。
 */
class DayLayoutTest {

    private var idCounter = 1L

    /** 用「当天第几分钟」构造事件，比写 epoch 直观 */
    private fun event(
        title: String,
        startMinute: Int,
        endMinute: Int,
        groupTag: String? = null
    ) = ScheduleEvent(
        id = idCounter++,
        title = title,
        startTime = startMinute * 60_000L,
        endTime = endMinute * 60_000L,
        timeZone = "Asia/Shanghai",
        groupTag = groupTag,
        fingerprint = Fingerprint.of(title, startMinute * 60_000L, null, groupTag)
    )

    @Test
    fun `不重叠的课各占整宽`() {
        val placed = DayLayout.layout(
            listOf(
                event("药理学", 8 * 60, 9 * 60 + 40),
                event("病理学", 10 * 60, 11 * 60 + 40)
            )
        )
        assertEquals(2, placed.size)
        placed.forEach { assertEquals(1, it.columnCount) }
    }

    @Test
    fun `时间真正重叠的课并排`() {
        // 周视图里这两门课若不在同一节次槽位就会错开；
        // 日视图按真实时间判，必须并排
        val placed = DayLayout.layout(
            listOf(
                event("选修A", 10 * 60, 11 * 60),
                event("选修B", 10 * 60 + 30, 11 * 60 + 30)
            )
        )
        assertEquals(2, placed.size)
        placed.forEach { assertEquals(2, it.columnCount) }
        assertEquals("两列必须分属不同列", 2, placed.map { it.columnIndex }.toSet().size)
    }

    @Test
    fun `首尾相接不算重叠`() {
        val placed = DayLayout.layout(
            listOf(
                event("第一节", 8 * 60, 9 * 60),
                event("第二节", 9 * 60, 10 * 60) // 9:00 开始，正好接上
            )
        )
        placed.forEach { assertEquals("相接不该并排", 1, it.columnCount) }
    }

    @Test
    fun `同课名同起止的平行班合并成一块`() {
        val events = (1..11).map {
            event("PBL专题教学（二）", 15 * 60 + 55, 17 * 60 + 30, groupTag = "第${it}组")
        }
        val placed = DayLayout.layout(events)
        assertEquals(1, placed.size)
        assertEquals(11, placed.single().block.events.size)
        assertEquals(1, placed.single().columnCount)
    }

    @Test
    fun `同课名不同时间不合并`() {
        val placed = DayLayout.layout(
            listOf(
                event("病理学", 8 * 60, 9 * 60),
                event("病理学", 14 * 60, 15 * 60)
            )
        )
        assertEquals(2, placed.size)
    }

    @Test
    fun `三块连环重叠时列数为三`() {
        val placed = DayLayout.layout(
            listOf(
                event("A", 8 * 60, 9 * 60),
                event("B", 8 * 60 + 30, 9 * 60 + 30),
                event("C", 8 * 60 + 45, 9 * 60 + 45)
            )
        )
        placed.forEach { assertEquals(3, it.columnCount) }
    }

    // ---------------- 时间轴 ----------------

    @Test
    fun `时间轴覆盖全部事件并取整到整点`() {
        val range = DayLayout.timeRange(
            listOf(
                event("早课", 8 * 60 + 10, 9 * 60 + 40),
                event("晚课", 19 * 60 + 25, 20 * 60 + 10)
            )
        )!!
        assertEquals(8 * 60 * 60_000L, range.start)      // 8:10 → 取整到 8:00
        assertEquals(21 * 60 * 60_000L, range.end)       // 20:10 → 取整到 21:00
    }

    @Test
    fun `一天只有一节课时时间轴也撑开最小跨度`() {
        val range = DayLayout.timeRange(
            listOf(event("唯一一节课", 10 * 60, 10 * 60 + 45)),
            minHours = 8
        )!!
        assertTrue(
            "一节课不该占满整屏，时间轴至少撑开 8 小时",
            range.durationMillis >= 8 * 3_600_000L
        )
    }

    @Test
    fun `没有事件时时间轴为 null`() {
        assertNull(DayLayout.timeRange(emptyList()))
    }

    @Test
    fun `空输入输出空`() {
        assertTrue(DayLayout.layout(emptyList()).isEmpty())
    }
}
