package com.unischedule.reminder

import com.unischedule.data.entity.ScheduleEvent
import java.time.Instant
import java.time.ZoneId

/**
 * 提醒策略 —— 决定「哪些课在什么时刻响」。纯 Kotlin，不碰 AlarmManager，
 * 单测里给定事件与模式就能断言输出。
 *
 * ## 四种模式
 *
 * - NONE：不提醒
 * - FIRST_OF_SESSION：每天只在上午、下午、晚上**各自第一节课**前响一次。
 *   判据按开始时刻的当地小时分三档：<12 上午、12~17 下午、>=18 晚上。
 *   档内取最早开始的事件；该事件关了提醒则顺延到档内下一个开着的。
 * - EVERY_CLASS：每节课前都响
 * - CUSTOM：每节课前都响，提前时间用**每节课自己的设置**
 *   （详情弹窗里逐课可调；其余两种模式的提前时间来自设置页的全局值）
 *
 * ## 每事件开关
 *
 * 任何模式下 `reminderEnabled == false` 的事件一律不响（详情弹窗里的
 * 「这节课提醒」开关）。考试类事件可以按同样开关控制。
 */
object ReminderPolicy {

    /** 上午 */
    const val SESSION_MORNING = 0

    /** 下午 */
    const val SESSION_AFTERNOON = 1

    /** 晚上 */
    const val SESSION_EVENING = 2

    /** 按当地小时分时段：<12 上午、12~17 下午、>=18 晚上 */
    fun sessionOf(hour: Int): Int = when {
        hour < 12 -> SESSION_MORNING
        hour < 18 -> SESSION_AFTERNOON
        else -> SESSION_EVENING
    }

    /** 一次要响的提醒 */
    data class ReminderSpec(
        val eventId: Long,
        val title: String,
        val startTime: Long,
        val location: String?,
        /** 实际响铃时刻（epoch millis） */
        val fireAt: Long,
        /**
         * 提前分钟数（= (startTime - fireAt) / 60000）。
         *
         * 通知文案要写「还有 X 分钟上课」，X 必须与用户设置的一致 ——
         * 让接收端拿着这个值直接用，而不是拿系统时钟重算
         * （重算会受时钟漂移、Doze 唤醒延迟影响，文案就可能对不上）。
         */
        val leadMinutes: Int
    )

    /**
     * @param events 候选事件（已按需过滤时间范围之外的也行，这里再滤一遍窗口）
     * @param from 只对开始时间 >= from 的事件排提醒
     * @param to 只对开始时间 < to 的事件排提醒
     * @param leadMinutes 每事件的提前分钟。模式语义由**调用方**决定：
     *   FIRST_OF_SESSION / EVERY_CLASS 传「全局提前时间」，
     *   CUSTOM 传「事件自己的 reminderMinutesBefore」。
     *   策略层只认函数，不认来源 —— 来源是设置页的职责。
     */
    fun compute(
        events: List<ScheduleEvent>,
        mode: ReminderMode,
        leadMinutes: (ScheduleEvent) -> Int,
        zone: ZoneId,
        from: Long,
        to: Long
    ): List<ReminderSpec> {
        if (mode == ReminderMode.NONE) return emptyList()

        val inWindow = events
            .filter { it.reminderEnabled && it.startTime >= from && it.startTime < to }
        if (inWindow.isEmpty()) return emptyList()

        val candidates = when (mode) {
            ReminderMode.FIRST_OF_SESSION -> firstOfSessions(inWindow, zone)
            ReminderMode.EVERY_CLASS, ReminderMode.CUSTOM -> inWindow
            ReminderMode.NONE -> emptyList()
        }

        return candidates.map { e ->
            val lead = leadMinutes(e)
            ReminderSpec(
                eventId = e.id,
                title = e.title,
                startTime = e.startTime,
                location = e.location,
                fireAt = e.startTime - lead * 60_000L,
                leadMinutes = lead
            )
        }
        // 同一事件可能因边界重复出现，按 eventId 去重
        .distinctBy { it.eventId }
    }

    /**
     * 每个 (日期, 时段) 只留最早开始的一条。
     *
     * 注意「关掉提醒顺延」：档内最早的那条如果 reminderEnabled=false
     * （前面的窗口过滤没删它是因为窗口过滤用的是同一开关 —— 其实已删），
     * 这里只处理同一事件跨时段出现的重复情况。
     */
    private fun firstOfSessions(
        events: List<ScheduleEvent>,
        zone: ZoneId
    ): List<ScheduleEvent> =
        events.groupBy { e ->
            val zoned = Instant.ofEpochMilli(e.startTime).atZone(zone)
            zoned.toLocalDate() to sessionOf(zoned.hour)
        }.values.map { group -> group.minByOrNull { it.startTime }!! }
}

/** 提醒模式。存 SharedPreferences 的是 name 字符串 */
enum class ReminderMode { NONE, FIRST_OF_SESSION, EVERY_CLASS, CUSTOM }
