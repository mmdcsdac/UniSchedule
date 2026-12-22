package com.unischedule.widget

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 桌面组件的文案格式化（纯 JVM，方便单测）。
 *
 * RemoteViews 不能跑自定义 View，只能 setTextViewText，
 * 所以截止日期、题数这类展示逻辑集中放这里，保证待办/刷题组件口径一致。
 */
object WidgetPresentation {

    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val monthDayFmt = DateTimeFormatter.ofPattern("M月d日")

    /** 待办截止文案：今天/明天用相对日期，其余用具体日期，无截止返回空串 */
    fun todoDueText(dueAt: Long?, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (dueAt == null) return ""
        val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val due = Instant.ofEpochMilli(dueAt).atZone(zone)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), due.toLocalDate())
        return when (days) {
            0L -> "今天 ${due.format(timeFmt)}"
            1L -> "明天 ${due.format(timeFmt)}"
            -1L -> "昨天 ${due.format(timeFmt)}"
            else -> due.format(monthDayFmt) + " " + due.format(timeFmt)
        }
    }

    /** 刷题组件主数字：到期题数 */
    fun dueHeadline(due: Int): String =
        if (due <= 0) "今日已清空" else "$due 道待刷"

    /** 刷题组件副文案 */
    fun answeredSubline(answeredToday: Int): String =
        if (answeredToday <= 0) "点右侧开始刷题" else "今日已答 $answeredToday 次"

    /** 今日起始时间戳对应的 yyyy-MM-dd'T'HH:mm:ss，用于 answered_at 前缀比较 */
    fun dayStartStamp(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val today: LocalDate = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return today.atStartOfDay().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
    }

    /** 今日日期 yyyy-MM-dd，用于 next_review_at 比较 */
    fun todayStamp(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()
}
