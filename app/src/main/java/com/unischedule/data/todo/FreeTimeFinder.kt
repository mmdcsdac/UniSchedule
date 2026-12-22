package com.unischedule.data.todo

import com.unischedule.data.entity.ScheduleEvent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 一段时间被占用（上课、日程待办、或已安排的提醒）。
 *
 * 用毫秒区间而不是课程对象，是为了让「课程」与「日程待办」「别的空闲提醒」
 * 用同一套空档扫描逻辑，不再只避课程。
 */
data class BusySpan(val start: Long, val end: Long)

/**
 * 「空闲时间提醒」的落点计算。
 *
 * ## 解决什么问题
 *
 * 作业提醒最怕撞在上课时间 —— 手机在口袋里震一下，你却正在听讲。
 * 这个模式让提醒只在**没课、没日程、没别的提醒**的空档里响：把当天被占用的时间段抠掉，
 * 剩下的空隙里挑一个够长的，把提醒放在它的开头。
 *
 * ## 规则
 *
 * - 只考虑 [FreeTimeConfig.dayStart, FreeTimeConfig.dayEnd] 之内
 * - 空隙必须 ≥ [FreeTimeConfig.minFreeMinutes]（默认 20 分钟）——太短的课间不值得打扰
 * - 当天没有合适空隙就往后找，最多 [FreeTimeConfig.maxDaysAhead] 天
 * - 空档由「排序后相邻两个占用区间之间的间隔」推出
 *
 * 纯函数，不碰系统时钟与数据库，单测直接断言。
 */
object FreeTimeFinder {

    /** 一天里允许提醒的时间窗（旧常量，保留供兼容） */
    val DAY_START: LocalTime = FreeTimeConfig.DEFAULT_DAY_START
    val DAY_END: LocalTime = FreeTimeConfig.DEFAULT_DAY_END

    /** 小于这个长度的空隙不打扰用户（旧常量，保留供兼容） */
    const val DEFAULT_MIN_FREE_MINUTES = FreeTimeConfig.DEFAULT_MIN_FREE_MINUTES

    /** 往后找多少天还没空就放弃（旧常量，保留供兼容） */
    const val MAX_DAYS_AHEAD = FreeTimeConfig.DEFAULT_MAX_DAYS_AHEAD

    /** 旧签名：只按课程事件查找，参数可自定义 */
    fun findNextFreeSlot(
        eventsByDate: Map<LocalDate, List<ScheduleEvent>>,
        from: LocalDateTime,
        zone: ZoneId,
        minFreeMinutes: Long = DEFAULT_MIN_FREE_MINUTES,
        maxDaysAhead: Int = MAX_DAYS_AHEAD
    ): LocalDateTime? = findNextFreeSlotWithBusy(
        busyByDate = eventsByDate.mapValues { (_, list) ->
            list.map { BusySpan(it.startTime, it.endTime) }
        },
        from = from,
        zone = zone,
        config = FreeTimeConfig.DEFAULT.copy(
            minFreeMinutes = minFreeMinutes,
            maxDaysAhead = maxDaysAhead
        )
    )

    /** 新签名：按任意占用区间 + 可配置参数查找 */
    fun findNextFreeSlotWithBusy(
        busyByDate: Map<LocalDate, List<BusySpan>>,
        from: LocalDateTime,
        zone: ZoneId,
        config: FreeTimeConfig = FreeTimeConfig.DEFAULT
    ): LocalDateTime? {
        var day = from.toLocalDate()
        repeat(config.maxDaysAhead + 1) {
            val slot = firstFreeSlotWithBusy(
                day, busyByDate[day].orEmpty(), from, zone, config
            )
            if (slot != null) return slot
            day = day.plusDays(1)
        }
        return null
    }

    /** 旧签名：某一天里第一个够长的空闲段起点，只避课程 */
    fun firstFreeSlotOn(
        date: LocalDate,
        events: List<ScheduleEvent>,
        from: LocalDateTime,
        zone: ZoneId,
        minFreeMinutes: Long = DEFAULT_MIN_FREE_MINUTES
    ): LocalDateTime? = firstFreeSlotWithBusy(
        date = date,
        busy = events.map { BusySpan(it.startTime, it.endTime) },
        from = from,
        zone = zone,
        config = FreeTimeConfig.DEFAULT.copy(minFreeMinutes = minFreeMinutes)
    )

    /**
     * 某一天里第一个够长的空闲段的**起点**，同时避让所有 [busy] 占用区间。
     *
     * @param from 只返回不早于它的时刻（同一天内多次调用时用得上）
     */
    fun firstFreeSlotWithBusy(
        date: LocalDate,
        busy: List<BusySpan>,
        from: LocalDateTime,
        zone: ZoneId,
        config: FreeTimeConfig = FreeTimeConfig.DEFAULT
    ): LocalDateTime? {
        var cursor = maxOf(date.atTime(config.dayStart), from)
        val windowEnd = date.atTime(config.dayEnd)
        if (!cursor.isBefore(windowEnd)) return null

        val cursorMillis = cursor.atZone(zone).toInstant().toEpochMilli()
        val spans = busy
            .filter { maxOf(it.start, it.end) > cursorMillis }
            .sortedBy { it.start }

        for (span in spans) {
            val startMillis = span.start
            val endMillis = maxOf(span.start, span.end) // 防御脏数据里 end < start
            val start = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDateTime()
            val end = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDateTime()

            if (start.isAfter(cursor)) {
                val gap = Duration.between(cursor, start).toMinutes()
                if (gap >= config.minFreeMinutes) return cursor
            }
            if (end.isAfter(cursor)) cursor = end
            if (!cursor.isBefore(windowEnd)) return null
        }

        val tail = Duration.between(cursor, windowEnd).toMinutes()
        return if (tail >= config.minFreeMinutes) cursor else null
    }
}
