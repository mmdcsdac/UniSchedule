package com.unischedule.reminder

import android.app.AlarmManager
import android.content.Context
import android.os.Build

/**
 * 版本兼容的闹钟能力查询。
 *
 * ## 为什么必须有这个
 *
 * `AlarmManager.canScheduleExactAlarms()` 是 **API 31（Android 12）才加入**的，
 * 在 26~30 的设备上直接调用会抛 `NoSuchMethodError` —— 不是 lint 噪音，
 * 是运行时会崩的真 bug。老版本没有「精确闹钟权限」这个概念，一律视为允许。
 *
 * 全项目所有 canScheduleExactAlarms 调用都必须走这里，不要自己写版本判断。
 */
object AlarmCompat {

    fun canScheduleExactAlarms(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                    .canScheduleExactAlarms()
            }.getOrDefault(true)
        } else {
            true
        }
}
