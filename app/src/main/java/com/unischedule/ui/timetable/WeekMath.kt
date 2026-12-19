package com.unischedule.ui.timetable

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 周视图的日期运算。
 *
 * 全部以 epoch millis 进出、以 [ZoneId] 显式换算 —— 不依赖系统默认时区，
 * JVM 单测里传固定时区即可断言。
 *
 * 「教学周」的锚点推导（[semesterWeek1Monday]）：导入的数据每行都有绝对时间，
 * 却没有显式的「第 1 周周一」字段。用「最早一条事件的日期 − (周次−1)×7 天」推出。
 * 前提是最早的事件在第 1 周 —— 课表文件几乎总是如此；即便不成立，
 * 也只会让周次标签偏移几周，不会影响任何事件的绝对时间（那是入库时定死的）。
 */
object WeekMath {

    /** 7 天的毫秒数。仅用于周次差运算，跨日界一律用 LocalDate，不用它 */
    const val WEEK_MILLIS = 7L * 24 * 60 * 60 * 1000

    /** 某时刻所在周的周一 00:00（当地时区） */
    fun weekMonday(epochMillis: Long, zone: ZoneId): Long =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone)
            .toLocalDate()
            .with(java.time.DayOfWeek.MONDAY)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()

    /** 该周的下一个周一 00:00，即 observeBetween 的右开界 */
    fun weekEndExclusive(weekMonday: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(weekMonday).atZone(zone).toLocalDate()
            .plusDays(7)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli()

    /** 周一是几号（LocalDate），用于表头渲染 */
    fun mondayDate(weekMonday: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(weekMonday).atZone(zone).toLocalDate()

    /** 周内第 [dayIndex] 天（0=周一）的日期 */
    fun dateAt(weekMonday: Long, dayIndex: Int, zone: ZoneId): LocalDate =
        mondayDate(weekMonday, zone).plusDays(dayIndex.toLong())

    /**
     * 学期第 1 周的周一。由最早事件反推：
     * `最早事件所在周的周一 − (它的周次 − 1) × 7 天`。
     * 无周次信息时返回 null。
     */
    fun semesterWeek1Monday(earliestStart: Long, earliestWeek: Int?, zone: ZoneId): Long? {
        if (earliestWeek == null || earliestWeek < 1) return null
        return weekMonday(earliestStart, zone) - (earliestWeek - 1) * WEEK_MILLIS
    }

    /** 某个周一是第几教学周（1-based）。锚点缺失时返回 null */
    fun weekNumberOf(weekMonday: Long, week1Monday: Long?): Int? {
        if (week1Monday == null) return null
        val diff = (weekMonday - week1Monday) / WEEK_MILLIS
        val n = diff.toInt() + 1
        return n.takeIf { it >= 1 }
    }
}
