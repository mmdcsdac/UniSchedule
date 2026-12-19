package com.unischedule.reminder

import android.content.Context

/**
 * 提醒设置的持久化。
 *
 * 刻意用 SharedPreferences 而不是 Room 表：只有「模式 + 一个数字」
 * 两个键值，Room 的建表/迁移成本完全不值。读写都发生在主线程
 * （apply 异步落盘），体量也小。
 */
class ReminderStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var mode: ReminderMode
        get() = prefs.getString(KEY_MODE, null)
            ?.let { name -> runCatching { ReminderMode.valueOf(name) }.getOrNull() }
            ?: ReminderMode.NONE
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    /** CUSTOM 模式下的提前分钟数。默认 15 */
    /**
     * 全局提前分钟数。
     *
     * 「第一节课」与「每节课」两种模式用这个统一值；
     * 「自定义」模式用每节课自己的设置（详情弹窗里改，默认也取这个值）。
     */
    var leadMinutes: Int
        get() = prefs.getInt(KEY_LEAD_MINUTES, 15).coerceIn(1, 180)
        set(value) = prefs.edit().putInt(KEY_LEAD_MINUTES, value.coerceIn(1, 180)).apply()

    companion object {
        private const val PREFS_NAME = "reminder_settings"
        private const val KEY_MODE = "mode"
        private const val KEY_LEAD_MINUTES = "lead_minutes"
    }
}
