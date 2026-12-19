package com.unischedule.data.calendar

/**
 * 系统日历里读到的一条事件（原始字段）。
 *
 * 不直接映射成 [com.unischedule.data.entity.ScheduleEvent] ——
 * 映射需要「节次反查、周次锚点」等输入（见 ui.calendar.CalendarMapper），
 * 先把 Provider 的游标原样搬进数据类，映射是下一步的事。
 */
data class ExternalCalendarEvent(
    /** CalendarContract.Events._ID */
    val calendarEventId: Long,
    /** CalendarContract.Events.TITLE */
    val title: String?,
    /** 开始时刻（epoch millis） */
    val startTime: Long,
    /** 结束时刻（epoch millis） */
    val endTime: Long,
    val location: String?,
    val description: String?,
    /** 事件时区，如 "Asia/Shanghai" */
    val timeZone: String?
)

/**
 * 一个可读写/可读的系统日历。
 *
 * [color] 是解析好的 ARGB。Provider 里存的是 ColorKey 字符串
 * （形如 "#FF0F0F"），解析失败时回退为透明，UI 端自行兜底。
 */
data class CalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String?,
    val color: Int,
    /** 该日历在所选范围内的事件数（导入页用于「值不值得勾」） */
    val eventCount: Int = 0
)
