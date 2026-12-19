package com.unischedule.data.todo

import com.unischedule.data.entity.ScheduleEvent
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 「空闲时间提醒」的落点计算。
 *
 * ## 解决什么问题
 *
 * 作业提醒最怕撞在上课时间 —— 手机在口袋里震一下，你却正在听讲。
 * 这个模式让提醒只在**没课的空档**里响：把当天有课的时间段抠掉，
 * 剩下的空隙里挑一个够长的，把提醒放在它的开头。
 *
 * ## 规则
 *
 * - 只考虑 [DAY_START, DAY_END] 之内（22:00 之后的提醒没有意义）
 * - 空隙必须 ≥ [minFreeMinutes]（默认 20 分钟）——太短的课间不值得打扰
 * - 当天没有合适空隙就往后找，最多 [MAX_DAYS_AHEAD] 天
 * - 事件列表里的空档由「排序后相邻两节课之间的间隔」推出
 *
 * 纯函数，不碰系统时钟与数据库，单测直接断言。
 */
object FreeTimeFinder {

    /** 一天里允许提醒的时间窗 */
    val DAY_START: LocalTime = LocalTime.of(8, 0)
    val DAY_END: LocalTime = LocalTime.of(22, 0)

    /** 小于这个长度的空隙不打扰用户 */
    const val DEFAULT_MIN_FREE_MINUTES = 20L

    /** 往后找多少天还没空就放弃 */
    const val MAX_DAYS_AHEAD = 7

    /**
     * 找出 [from] 之后最近的一个空闲时刻。
     *
     * @param eventsByDate 每个日期当天的全部课程事件（日期 → 事件列表）
     * @param from 从这个时刻之后开始找
     * @return 建议的提醒时刻；找不到返回 null
     */
    fun findNextFreeSlot(
        eventsByDate: Map<LocalDate, List<ScheduleEvent>>,
        from: LocalDateTime,
        zone: ZoneId,
        minFreeMinutes: Long = DEFAULT_MIN_FREE_MINUTES,
        maxDaysAhead: Int = MAX_DAYS_AHEAD
    ): LocalDateTime? {
        var day = from.toLocalDate()
        repeat(maxDaysAhead + 1) {
            val slot = firstFreeSlotOn(day, eventsByDate[day].orEmpty(), from, zone, minFreeMinutes)
            if (slot != null) return slot
            day = day.plusDays(1)
        }
        return null
    }

    /**
     * 某一天里第一个够长的空闲段的**起点**。
     *
     * @param from 只返回不早于它的时刻（同一天内多次调用时用得上）
     */
    fun firstFreeSlotOn(
        date: LocalDate,
        events: List<ScheduleEvent>,
        from: LocalDateTime,
        zone: ZoneId,
        minFreeMinutes: Long = DEFAULT_MIN_FREE_MINUTES
    ): LocalDateTime? {
        // 当天可提醒窗口的起点：不早于 DAY_START，也不早于 from
        var cursor = maxOf(date.atTime(DAY_START), from)
        val windowEnd = date.atTime(DAY_END)
        if (!cursor.isBefore(windowEnd)) return null

        // 只保留与窗口有交集的课，按开始时间排序
        val busy = events
            .map { it.startTime to it.endTime }
            .filter { (start, end) -> end > cursor.atZone(zone).toInstant().toEpochMilli() }
            .sortedBy { it.first }

        for ((startMillis, endMillis) in busy) {
            val start = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDateTime()
            val end = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDateTime()

            // 这之前的空档够长吗？
            if (start.isAfter(cursor)) {
                val gap = java.time.Duration.between(cursor, start).toMinutes()
                if (gap >= minFreeMinutes) return cursor
            }
            // 把游标推到这节课之后
            if (end.isAfter(cursor)) cursor = end
            if (!cursor.isBefore(windowEnd)) return null
        }

        // 最后一节课之后到窗口结束
        val tail = java.time.Duration.between(cursor, windowEnd).toMinutes()
        return if (tail >= minFreeMinutes) cursor else null
    }
}
