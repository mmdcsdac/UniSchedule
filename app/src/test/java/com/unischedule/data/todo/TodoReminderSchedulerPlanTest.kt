package com.unischedule.data.todo

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.entity.TodoReminderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 待办空闲提醒排程的纯计算测试。
 *
 * 覆盖三处修复：避让日程待办、多条空闲提醒不撞车、参数可配置。
 */
class TodoReminderSchedulerPlanTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val day: LocalDate = LocalDate.of(2026, 9, 7)
    private val now: Long = day.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()

    private fun millis(time: LocalTime, date: LocalDate = day): Long =
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()

    private fun local(time: LocalTime, date: LocalDate = day): LocalDateTime = date.atTime(time)

    private fun course(
        start: LocalTime,
        end: LocalTime,
        id: Long = idCounter++,
        on: LocalDate = day
    ): ScheduleEvent = ScheduleEvent(
        id = id,
        title = "课$id",
        startTime = millis(start, on),
        endTime = millis(end, on),
        timeZone = zone.id,
        fingerprint = "fp$id"
    )

    private fun todo(
        id: Long,
        mode: TodoReminderMode,
        startAt: Long? = null,
        dueAt: Long? = null,
        customRemindAt: Long? = null,
        category: String = TodoCategory.HOMEWORK
    ) = Todo(
        id = id,
        title = "待办$id",
        category = category,
        startAt = startAt,
        dueAt = dueAt,
        reminderMode = mode.name,
        customRemindAt = customRemindAt
    )

    private fun planOf(
        reminderTodos: List<Todo>,
        busyTodos: List<Todo> = emptyList(),
        eventsByDate: Map<LocalDate, List<ScheduleEvent>> = emptyMap(),
        config: FreeTimeConfig = FreeTimeConfig.DEFAULT
    ) = TodoReminderScheduler.plan(reminderTodos, busyTodos, eventsByDate, config, now, zone)

    @Test
    fun `日程待办占住的时间段不会被空闲提醒选中`() {
        // 8:00-10:00 有课，10:00-12:00 有日程；默认 20 分钟空档 → 第一个可用空档是 12:00
        val schedule = todo(
            id = 1, mode = TodoReminderMode.NONE,
            startAt = millis(LocalTime.of(10, 0)),
            dueAt = millis(LocalTime.of(12, 0)),
            category = TodoCategory.SCHEDULE
        )
        val free = todo(id = 2, mode = TodoReminderMode.FREE_TIME)
        val result = planOf(
            reminderTodos = listOf(free),
            busyTodos = listOf(schedule),
            eventsByDate = mapOf(day to listOf(course(LocalTime.of(8, 0), LocalTime.of(10, 0))))
        )
        assertEquals(millis(LocalTime.of(12, 0)), result[2L])
    }

    @Test
    fun `两条空闲提醒按 id 顺序错开 不会同一时刻一起响`() {
        val a = todo(id = 1, mode = TodoReminderMode.FREE_TIME)
        val b = todo(id = 2, mode = TodoReminderMode.FREE_TIME)
        val result = planOf(reminderTodos = listOf(b, a))
        assertEquals(millis(LocalTime.of(8, 0)), result[1L])
        assertEquals(millis(LocalTime.of(8, 20)), result[2L])
    }

    @Test
    fun `自定义提醒也会避让 空闲提醒不撞自定义时刻`() {
        val custom = todo(
            id = 1, mode = TodoReminderMode.CUSTOM,
            customRemindAt = millis(LocalTime.of(8, 0))
        )
        val free = todo(id = 2, mode = TodoReminderMode.FREE_TIME)
        val result = planOf(reminderTodos = listOf(custom, free))
        assertEquals(millis(LocalTime.of(8, 0)), result[1L])
        assertEquals(millis(LocalTime.of(8, 1)), result[2L])
    }

    @Test
    fun `可配置窗口起点和最小空档生效`() {
        val config = FreeTimeConfig(
            dayStart = LocalTime.of(6, 0),
            dayEnd = LocalTime.of(20, 0),
            minFreeMinutes = 45L,
            maxDaysAhead = 2
        )
        val free = todo(id = 1, mode = TodoReminderMode.FREE_TIME)
        // 6:00-8:00 有课，8:00-8:30 只有 30 分钟（<45 跳过），8:30-10:00 有课 → 10:00 命中
        val result = planOf(
            reminderTodos = listOf(free),
            eventsByDate = mapOf(
                day to listOf(
                    course(LocalTime.of(6, 0), LocalTime.of(8, 0)),
                    course(LocalTime.of(8, 30), LocalTime.of(10, 0))
                )
            ),
            config = config
        )
        assertEquals(millis(LocalTime.of(10, 0)), result[1L])
    }

    @Test
    fun `可配置搜索天数生效`() {
        val config = FreeTimeConfig(maxDaysAhead = 1)
        val busy = (0..2).associate { offset ->
            val d = day.plusDays(offset.toLong())
            d to listOf(course(LocalTime.of(6, 0), LocalTime.of(23, 0), id = 100L + offset, on = d))
        }
        val free = todo(id = 1, mode = TodoReminderMode.FREE_TIME)
        assertNull(planOf(reminderTodos = listOf(free), eventsByDate = busy, config = config)[1L])
    }

    @Test
    fun `空档晚于截止时间依然放弃`() {
        val free = todo(
            id = 1, mode = TodoReminderMode.FREE_TIME,
            dueAt = millis(LocalTime.of(8, 30))
        )
        val result = planOf(
            reminderTodos = listOf(free),
            eventsByDate = mapOf(day to listOf(course(LocalTime.of(6, 0), LocalTime.of(9, 0))))
        )
        assertFalse(result.containsKey(1L))
    }

    @Test
    fun `配置非法值被钳到合法范围`() {
        val fixed = FreeTimeConfig.sanitize(
            dayStart = LocalTime.of(23, 0),
            dayEnd = LocalTime.of(8, 0), // 早于起点，应顺延到 23:59
            minFreeMinutes = -5,
            maxDaysAhead = 99
        )
        assertTrue(fixed.dayEnd.isAfter(fixed.dayStart))
        assertEquals(FreeTimeConfig.MIN_FREE_MINUTES, fixed.minFreeMinutes)
        assertEquals(FreeTimeConfig.MAX_DAYS_AHEAD, fixed.maxDaysAhead)

        val fixed2 = FreeTimeConfig.sanitize(
            dayStart = LocalTime.of(8, 0),
            dayEnd = LocalTime.of(22, 0),
            minFreeMinutes = 999,
            maxDaysAhead = 0
        )
        assertEquals(FreeTimeConfig.MAX_FREE_MINUTES, fixed2.minFreeMinutes)
        assertEquals(FreeTimeConfig.MIN_DAYS_AHEAD, fixed2.maxDaysAhead)
    }

    @Test
    fun `新增的 BusySpan 扫描支持自定义窗口内任意占用区间`() {
        val config = FreeTimeConfig(dayStart = LocalTime.of(9, 0), dayEnd = LocalTime.of(12, 0), minFreeMinutes = 30)
        val busy = listOf(
            BusySpan(millis(LocalTime.of(9, 0)), millis(LocalTime.of(10, 0))),
            BusySpan(millis(LocalTime.of(10, 10)), millis(LocalTime.of(11, 0)))
        )
        assertEquals(
            local(LocalTime.of(11, 0)),
            FreeTimeFinder.firstFreeSlotWithBusy(day, busy, local(LocalTime.of(9, 0)), zone, config)
        )
    }

    private companion object {
        var idCounter = 500L
    }
}
