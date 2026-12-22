package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.model.EventType
import com.unischedule.parser.PeriodTimeTable
import com.unischedule.widget.WidgetPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 待办与课表联动的纯逻辑测试。
 *
 * 重点验证两件事：
 * 1. 日程与课程撞在同一时段时，[BlockLayout] 会把它们并排摆放（同时显示两件事）。
 * 2. 只设截止时间的待办产出一条定位准确的截止线，且「教学内容」这类信息不凭空产生。
 */
class TodoTimetableOverlayTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val table: PeriodTimeTable = PeriodTimeTable.DEFAULT
    private val maxPeriod = 12

    /** 2026-12-21 是周一 */
    private val monday: Long = LocalDate.of(2026, 12, 21)
        .atStartOfDay(zone).toInstant().toEpochMilli()

    private fun at(day: Int, hour: Int, minute: Int): Long =
        LocalDate.of(2026, 12, 21).plusDays(day.toLong())
            .atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `日程待办转成课表事件并落在正确日期与节次`() {
        val todo = Todo(
            id = 42,
            title = "小组汇报",
            category = TodoCategory.SCHEDULE,
            startAt = at(0, 19, 25),  // 周一第 10 节
            dueAt = at(0, 20, 10)
        )
        val events = TodoTimetableOverlay.scheduleEvents(listOf(todo), monday, zone, table, maxPeriod)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals("小组汇报", e.title)
        assertEquals(1, e.dayOfWeek)
        assertEquals(10, e.periodStart)
        assertEquals(10, e.periodEnd)
        assertEquals(todo.startAt, e.startTime)
        assertEquals(todo.dueAt, e.endTime)
    }

    @Test
    fun `只有截止时间的待办产出定位准确的截止线`() {
        val todo = Todo(
            id = 7,
            title = "药理学作业",
            category = TodoCategory.HOMEWORK,
            dueAt = at(2, 20, 0) // 周三第 10 节 19:25-20:10 内 35/45 处
        )
        val markers = TodoTimetableOverlay.deadlineMarkers(listOf(todo), monday, zone, table, maxPeriod)
        assertEquals(1, markers.size)
        val m = markers[0]
        assertEquals(2, m.dayIndex)
        assertEquals(9, m.slotIndex)         // 第 10 节 → 0-based 第 9 行
        assertEquals(35f / 45f, m.fraction, 0.01f)
        assertEquals("20:00 截止", m.label)
    }

    @Test
    fun `同一时段课程与日程并排显示而不是互相覆盖`() {
        val course = ScheduleEvent(
            fingerprint = "course-1",
            title = "药理学",
            startTime = at(0, 19, 25),
            endTime = at(0, 20, 10),
            timeZone = zone.id,
            periodStart = 10,
            periodEnd = 10,
            dayOfWeek = 1,
            eventType = EventType.NORMAL
        )
        val schedule = Todo(
            id = 9,
            title = "小组讨论",
            category = TodoCategory.SCHEDULE,
            startAt = at(0, 19, 25),
            dueAt = at(0, 20, 10)
        )
        val todoEvents = TodoTimetableOverlay.scheduleEvents(listOf(schedule), monday, zone, table, maxPeriod)
        val placed = BlockLayout.layout(listOf(course) + todoEvents, maxPeriod, zone, table)
        assertEquals(2, placed.size)
        assertTrue("两块都应与另一块重叠（列数 2）", placed.all { it.columnCount == 2 })
        assertEquals(
            "两块应分占不同列",
            setOf(placed[0].columnIndex, placed[1].columnIndex), setOf(0, 1)
        )
    }

    @Test
    fun `已完成的待办不进入课表叠加层`() {
        val schedule = Todo(
            id = 3, title = "已完成日程", category = TodoCategory.SCHEDULE,
            startAt = at(0, 19, 25), dueAt = at(0, 20, 10), done = true
        )
        val homework = Todo(
            id = 4, title = "已交作业", category = TodoCategory.HOMEWORK,
            dueAt = at(1, 20, 0), done = true
        )
        assertTrue(TodoTimetableOverlay.scheduleEvents(listOf(schedule), monday, zone, table, maxPeriod).isEmpty())
        assertTrue(TodoTimetableOverlay.deadlineMarkers(listOf(homework), monday, zone, table, maxPeriod).isEmpty())
    }

    @Test
    fun `时刻定位覆盖早于首节与晚于末节的边界`() {
        assertEquals(Pair(0, 0f), TodoTimetableOverlay.timePosition(LocalTime.of(6, 0), table, maxPeriod))
        // 第 1 节 08:00-08:45，08:30 → 行 0，比例 2/3
        val (slot, ratio) = TodoTimetableOverlay.timePosition(LocalTime.of(8, 30), table, maxPeriod)
        assertEquals(0, slot)
        assertEquals(2f / 3f, ratio, 0.01f)
        // 第 1、2 节之间 08:50 → 归到第 2 节顶部
        assertEquals(Pair(1, 0f), TodoTimetableOverlay.timePosition(LocalTime.of(8, 50), table, maxPeriod))
        val (lastSlot, lastRatio) = TodoTimetableOverlay.timePosition(LocalTime.of(23, 0), table, maxPeriod)
        assertEquals(11, lastSlot)
        assertTrue(lastRatio > 0.9f)
    }

    @Test
    fun `组件文案对日程显示起止时间对普通待办显示截止`() {
        val now = at(0, 12, 0)
        val scheduleText = WidgetPresentation.todoTimeText(
            TodoCategory.SCHEDULE, at(0, 19, 0), at(0, 20, 0), now, zone
        )
        assertEquals("今天 19:00-20:00", scheduleText)
        val homeworkText = WidgetPresentation.todoTimeText(
            TodoCategory.HOMEWORK, null, at(1, 20, 0), now, zone
        )
        assertEquals("明天 20:00", homeworkText)
    }
}
