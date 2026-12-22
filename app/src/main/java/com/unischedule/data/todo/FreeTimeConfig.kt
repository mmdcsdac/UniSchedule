package com.unischedule.data.todo

import android.content.Context
import java.time.LocalTime

/**
 * 空闲提醒的可配置参数。
 *
 * 以前这些值写死在 [FreeTimeFinder] 里，用户改不了；现在持久化到 SharedPreferences，
 * 在「空闲提醒设置」页调整，保存后立刻重排全部待办闹钟。
 */
data class FreeTimeConfig(
    /** 一天里允许提醒的起点 */
    val dayStart: LocalTime = DEFAULT_DAY_START,
    /** 一天里允许提醒的终点，必须晚于 [dayStart] */
    val dayEnd: LocalTime = DEFAULT_DAY_END,
    /** 小于这个长度的空隙不打扰（分钟） */
    val minFreeMinutes: Long = DEFAULT_MIN_FREE_MINUTES,
    /** 往后找多少天还没空就放弃 */
    val maxDaysAhead: Int = DEFAULT_MAX_DAYS_AHEAD
) {
    companion object {
        val DEFAULT_DAY_START: LocalTime = LocalTime.of(8, 0)
        val DEFAULT_DAY_END: LocalTime = LocalTime.of(22, 0)
        const val DEFAULT_MIN_FREE_MINUTES = 20L
        const val DEFAULT_MAX_DAYS_AHEAD = 7

        const val MIN_FREE_MINUTES = 1L
        const val MAX_FREE_MINUTES = 240L
        const val MIN_DAYS_AHEAD = 1
        const val MAX_DAYS_AHEAD = 30

        val DEFAULT = FreeTimeConfig()

        /** 把非法输入钳到合法范围，避免设置页把排程器搞崩 */
        fun sanitize(
            dayStart: LocalTime,
            dayEnd: LocalTime,
            minFreeMinutes: Long,
            maxDaysAhead: Int
        ): FreeTimeConfig {
            val start = dayStart.withSecond(0).withNano(0)
            var end = dayEnd.withSecond(0).withNano(0)
            if (!end.isAfter(start)) {
                // LocalTime 加一小时越过午夜会绕回 00:00，这时改到 23:59
                val plusOneHour = start.plusHours(1)
                end = if (plusOneHour.isAfter(start)) plusOneHour else LocalTime.of(23, 59)
            }
            val minutes = minFreeMinutes.coerceIn(MIN_FREE_MINUTES, MAX_FREE_MINUTES)
            val days = maxDaysAhead.coerceIn(MIN_DAYS_AHEAD, MAX_DAYS_AHEAD)
            return FreeTimeConfig(start, end, minutes, days)
        }
    }
}

/** [FreeTimeConfig] 的持久化读写（SharedPreferences，无需数据库迁移） */
class FreeTimeConfigStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FreeTimeConfig = FreeTimeConfig.sanitize(
        dayStart = LocalTime.of(
            prefs.getInt(KEY_START_HOUR, FreeTimeConfig.DEFAULT_DAY_START.hour),
            prefs.getInt(KEY_START_MINUTE, FreeTimeConfig.DEFAULT_DAY_START.minute)
        ),
        dayEnd = LocalTime.of(
            prefs.getInt(KEY_END_HOUR, FreeTimeConfig.DEFAULT_DAY_END.hour),
            prefs.getInt(KEY_END_MINUTE, FreeTimeConfig.DEFAULT_DAY_END.minute)
        ),
        minFreeMinutes = prefs.getLong(KEY_MIN_FREE, FreeTimeConfig.DEFAULT_MIN_FREE_MINUTES),
        maxDaysAhead = prefs.getInt(KEY_MAX_DAYS, FreeTimeConfig.DEFAULT_MAX_DAYS_AHEAD)
    )

    fun save(config: FreeTimeConfig) {
        val safe = FreeTimeConfig.sanitize(
            config.dayStart, config.dayEnd, config.minFreeMinutes, config.maxDaysAhead
        )
        prefs.edit()
            .putInt(KEY_START_HOUR, safe.dayStart.hour)
            .putInt(KEY_START_MINUTE, safe.dayStart.minute)
            .putInt(KEY_END_HOUR, safe.dayEnd.hour)
            .putInt(KEY_END_MINUTE, safe.dayEnd.minute)
            .putLong(KEY_MIN_FREE, safe.minFreeMinutes)
            .putInt(KEY_MAX_DAYS, safe.maxDaysAhead)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "unischedule.free_time_config"
        const val KEY_START_HOUR = "day_start_hour"
        const val KEY_START_MINUTE = "day_start_minute"
        const val KEY_END_HOUR = "day_end_hour"
        const val KEY_END_MINUTE = "day_end_minute"
        const val KEY_MIN_FREE = "min_free_minutes"
        const val KEY_MAX_DAYS = "max_days_ahead"
    }
}
