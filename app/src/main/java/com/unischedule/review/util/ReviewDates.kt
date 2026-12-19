package com.unischedule.review.util

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * 复习模块的日期/时间格式统一在这里。
 *
 * 全部用 `java.time`（minSdk 26 + 已开 core library desugaring，项目里
 * [com.unischedule.parser.TimeParser] 也是这么用的）。
 */
object ReviewDates {

    /** 数据库里的日期列格式："yyyy-MM-dd"（ISO_LOCAL_DATE） */
    private val DATE: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    /** answered_at 的格式："yyyy-MM-dd'T'HH:mm:ss" */
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /** 展示用："yyyy年M月d日" */
    private val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日")

    fun today(): LocalDate = LocalDate.now()

    fun format(date: LocalDate): String = date.format(DATE)

    fun parseDate(text: String?): LocalDate? {
        if (text.isNullOrBlank()) return null
        return try {
            LocalDate.parse(text.trim().take(10), DATE)
        } catch (e: DateTimeParseException) {
            null
        }
    }

    fun nowStamp(): String = LocalDateTime.now().format(STAMP)

    fun parseStamp(text: String?): LocalDateTime? {
        if (text.isNullOrBlank()) return null
        return try {
            LocalDateTime.parse(text.trim(), STAMP)
        } catch (e: DateTimeParseException) {
            // 兼容带毫秒/时区的写法（将来若改存储格式也不至于全读不出来）
            runCatching { LocalDateTime.parse(text.trim()) }.getOrNull()
        }
    }

    /** 从 answered_at 取本地日期；解析失败返回 null（统计时直接跳过这条） */
    fun dateOfStamp(text: String?): LocalDate? =
        parseStamp(text)?.toLocalDate() ?: parseDate(text?.take(10))

    fun displayDate(date: LocalDate): String = date.format(DISPLAY_DATE)

    /** "M/d" —— 7 天趋势图的横轴标签，短到不挤 */
    fun shortLabel(date: LocalDate): String = "${date.monthValue}/${date.dayOfMonth}"
}
