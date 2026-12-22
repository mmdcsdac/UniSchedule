package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.model.EventType
import com.unischedule.parser.PeriodTimeTable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 待办在课表上的叠加层（纯 Kotlin，不碰图形 API，可直接单测）。
 *
 * ## 两种待办两种画法
 *
 * - 分类为「日程」且有起止时间：转成临时 [ScheduleEvent] 交给 [BlockLayout]，
 *   与课程一起参与并排布局——同一时段两件事能同时显示，不需要另写渲染。
 * - 其它分类只设了截止时间：产出 [DeadlineMarker]，在课表对应日期、对应时刻
 *   画一条横线划出「截止到这儿」，不占课程格。
 *
 * 两者都是内存态，不写 `schedule_event` 表：待办勾选完成或改时间，Room Flow
 * 重新收集后叠加层自动消失/更新，绝不会污染导入的课表数据。
 */
object TodoTimetableOverlay {

    /** 截止线标记：dayIndex 0=周一…6=周日；slotIndex 0-based 节次行；fraction 行内比例 0..1 */
    data class DeadlineMarker(
        val dayIndex: Int,
        val slotIndex: Int,
        val fraction: Float,
        val label: String,
        val atMillis: Long
    )

    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    /** 把本周的「日程」待办转成课表事件，与课程一起并排摆放 */
    fun scheduleEvents(
        todos: List<Todo>,
        monday: Long,
        zone: ZoneId,
        periodTable: PeriodTimeTable,
        maxPeriod: Int
    ): List<ScheduleEvent> {
        val weekStart = Instant.ofEpochMilli(monday).atZone(zone).toLocalDate()
        val weekEndExclusive = weekStart.plusDays(7)
        return todos.filter { todo ->
            !todo.done && todo.category == TodoCategory.SCHEDULE &&
                todo.startAt != null && todo.dueAt != null && todo.dueAt!! > todo.startAt!!
        }.mapNotNull { todo ->
            val start = Instant.ofEpochMilli(todo.startAt!!).atZone(zone)
            val end = Instant.ofEpochMilli(todo.dueAt!!).atZone(zone)
            val date = start.toLocalDate()
            if (date.isBefore(weekStart) || !date.isBefore(weekEndExclusive)) return@mapNotNull null

            val dayIndex = java.time.temporal.ChronoUnit.DAYS.between(weekStart, date).toInt()
            val (startSlot, _) = timePosition(start.toLocalTime(), periodTable, maxPeriod)
            val (endSlot, _) = timePosition(end.toLocalTime().minusMinutes(1), periodTable, maxPeriod)
            ScheduleEvent(
                fingerprint = "todo-schedule-${todo.id}",
                title = todo.title,
                startTime = todo.startAt!!,
                endTime = todo.dueAt!!,
                timeZone = zone.id,
                periodStart = (startSlot + 1).coerceIn(1, maxPeriod),
                periodEnd = (endSlot + 1).coerceIn(startSlot + 1, maxPeriod),
                dayOfWeek = dayIndex + 1,
                eventType = EventType.NORMAL,
                location = "日程",
                remark = TodoCategory.SCHEDULE
            )
        }
    }

    /** 把本周「只有截止时间」的待办转成课表上的截止线 */
    fun deadlineMarkers(
        todos: List<Todo>,
        monday: Long,
        zone: ZoneId,
        periodTable: PeriodTimeTable,
        maxPeriod: Int
    ): List<DeadlineMarker> {
        val weekStart = Instant.ofEpochMilli(monday).atZone(zone).toLocalDate()
        val weekEndExclusive = weekStart.plusDays(7)
        return todos.filter { todo ->
            !todo.done && todo.category != TodoCategory.SCHEDULE && todo.dueAt != null
        }.mapNotNull { todo ->
            val due = Instant.ofEpochMilli(todo.dueAt!!).atZone(zone)
            val date = due.toLocalDate()
            if (date.isBefore(weekStart) || !date.isBefore(weekEndExclusive)) return@mapNotNull null

            val dayIndex = java.time.temporal.ChronoUnit.DAYS.between(weekStart, date).toInt()
            val (slotIndex, fraction) = timePosition(due.toLocalTime(), periodTable, maxPeriod)
            DeadlineMarker(
                dayIndex = dayIndex,
                slotIndex = slotIndex,
                fraction = fraction,
                label = due.toLocalTime().format(timeFmt) + " 截止",
                atMillis = todo.dueAt!!
            )
        }
    }

    /**
     * 把时刻映射到课表网格：返回 (0-based 节次行, 行内比例 0..1)。
     *
     * 落在作息表节次区间内按比例定位；早于第一节贴顶，晚于最后一节贴底，
     * 课间空档归入下一节顶部——保证任何时候都能画出一条明确的线/块。
     */
    fun timePosition(
        time: LocalTime,
        periodTable: PeriodTimeTable,
        maxPeriod: Int
    ): Pair<Int, Float> {
        val slots = periodTable.slots.toSortedMap()
        if (slots.isEmpty()) return 0 to 0f
        val firstPeriod = slots.firstKey()
        val lastPeriod = slots.filterKeys { it <= maxPeriod }.keys.maxOrNull() ?: firstPeriod
        val firstStart = slots[firstPeriod]?.first ?: return 0 to 0f
        val lastEnd = slots[lastPeriod]?.second ?: return 0 to 0f

        if (!time.isBefore(firstStart)) {
            // 从晚到早找第一个覆盖该时刻的节次
            for ((period, range) in slots.toSortedMap(compareByDescending { it })) {
                if (period > maxPeriod) continue
                if (!time.isBefore(range.first) && time.isBefore(range.second)) {
                    val total = java.time.Duration.between(range.first, range.second).toMillis()
                    val passed = java.time.Duration.between(range.first, time).toMillis()
                    val ratio = if (total > 0) (passed.toFloat() / total).coerceIn(0f, 1f) else 0f
                    return (period - 1) to ratio
                }
            }
        }
        if (time.isBefore(firstStart)) return 0 to 0f
        if (!time.isBefore(lastEnd)) return (lastPeriod - 1) to 0.95f
        // 课间空档：找之后最近的节次，贴在它顶部
        for ((period, range) in slots) {
            if (period <= maxPeriod && time.isBefore(range.first)) {
                return (period - 1) to 0f
            }
        }
        return (lastPeriod - 1) to 0.95f
    }
}
