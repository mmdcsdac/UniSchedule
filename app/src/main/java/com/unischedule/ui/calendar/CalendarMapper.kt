package com.unischedule.ui.calendar

import com.unischedule.data.calendar.ExternalCalendarEvent
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.EventType
import com.unischedule.data.util.Fingerprint
import com.unischedule.parser.PeriodTimeTable
import com.unischedule.ui.timetable.WeekMath
import java.time.Instant
import java.time.ZoneId

/**
 * 系统日历事件 → 课表事件的映射。纯 Kotlin，可单测。
 *
 * ## 与文件导入的差异
 *
 * 文件里有「节次」「周次」「分组」这些课表专属字段，系统日历里没有 ——
 * 它们全部**从绝对时间推导**：
 *
 *  - 节次：用默认作息表按时间反查（同 BlockLayout 的兜底逻辑）。反查不到
 *    也不丢事件 —— 节次为 null 的课照样进数据库，只是 Phase 4 网格按
 *    反查结果放置，反查不到就跳过显示（闹铃与日历不受影响）。
 *  - 星期：从日期算。
 *  - 周次：从「学期第 1 周周一」锚点算；锚点缺失时为 null。
 *
 * ## 时间不合法时丢弃
 *
 * 日历应用里常见「占位全天事件」（某些同步适配器生成的），
 * 起止时间为 0 或相等。这类事件映射出来只会污染课表，直接丢弃。
 */
object CalendarMapper {

    /**
     * @param week1Monday 学期第 1 周周一（epoch millis），可为 null
     * @param zone 事件的时区（缺失时回退到传入时区）
     */
    fun map(
        external: ExternalCalendarEvent,
        week1Monday: Long?,
        zone: ZoneId,
        periodTable: PeriodTimeTable = PeriodTimeTable.DEFAULT
    ): ScheduleEvent? {
        val title = external.title?.trim().orEmpty()
        if (title.isEmpty()) return null
        if (external.endTime <= external.startTime) return null

        // 网格派生字段（星期/节次/周次）一律用**设备时区** [zone] 算，
        // 而不是事件自带的时区。绝对时间是权威；但「这门课落在用户课表的
        // 星期几、第几节」是用户视角的墙钟时间 —— 外来日历的事件自带
        // 别的时区（旅行日程、同步适配器写错的时区）时，按事件时区算
        // 会把课摆错格子。真机踩过：导出时设备是 GMT，往返后所有
        // 晚间课被推导成了凌晨。
        val startZoned = Instant.ofEpochMilli(external.startTime).atZone(zone)
        val endZoned = Instant.ofEpochMilli(external.endTime).atZone(zone)
        val date = startZoned.toLocalDate()
        val monday = WeekMath.weekMonday(external.startTime, zone)

        val period = periodRange(startZoned.toLocalTime(), endZoned.toLocalTime(), periodTable)

        return ScheduleEvent(
            title = title,
            startTime = external.startTime,
            endTime = external.endTime,
            // 导入后这条事件属于本地课表，时区记设备时区 ——
            // 其它字段（闹铃、日历导出）都按本地墙钟解释它
            timeZone = zone.id,
            location = external.location?.trim()?.ifBlank { null },
            content = external.description?.trim()?.ifBlank { null },
            dayOfWeek = date.dayOfWeek.value, // ISO：1=周一，与实体定义一致
            weekNumber = WeekMath.weekNumberOf(monday, week1Monday),
            periodStart = period?.first,
            periodEnd = period?.second,
            eventType = EventType.NORMAL,
            // 指纹与文件导入同一套规则：同课名+同时刻+同地点=同一条，
            // 导入时靠唯一索引去重。groupTag 恒为 null —— 系统日历没有分组概念。
            fingerprint = Fingerprint.of(title, external.startTime, external.location, null)
        )
    }

    /**
     * 起止时间 → 节次（1-based）。
     *
     * 反查默认作息表：开始时间落在哪一节的区间里，结束时间落在哪一节里。
     * 两者都查到才算（1..2、5..7 这种完整区间）；反查不到返回 null。
     */
    private fun periodRange(
        start: java.time.LocalTime,
        end: java.time.LocalTime,
        periodTable: PeriodTimeTable
    ): Pair<Int, Int>? {
        val slots = periodTable.slots
        val startPeriod = slots.entries.firstOrNull { (_, r) ->
            !start.isBefore(r.first) && start.isBefore(r.second)
        }?.key ?: return null
        // 结束时间往回退 1 分钟再查：课 09:40 结束时恰是下节课 08:55 的边界
        val endPeriod = slots.entries.firstOrNull { (_, r) ->
            !end.minusMinutes(1).isBefore(r.first) && end.minusMinutes(1).isBefore(r.second)
        }?.key ?: return null
        if (endPeriod < startPeriod) return null
        return startPeriod to endPeriod
    }
}
