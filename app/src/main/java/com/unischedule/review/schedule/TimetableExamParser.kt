package com.unischedule.review.schedule

import com.unischedule.data.entity.ScheduleEvent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 从课表里读出考试日期。
 *
 * 课表里「考试」是单独一条记录（例如 `医学统计学 | 2026-11-20 | 医学统计学考试`），
 * 所以不需要用户再手填一遍：把标题/教学内容里含「考试」的记录挑出来，
 * 按课程取**最早的那一场**（有补考/分段考时，以第一场为准）。
 *
 * 纯函数，便于单测。
 */
object TimetableExamParser {

    /** 判定关键词：教学内容或课程名里出现这些，就当考试安排 */
    private val KEYWORDS = listOf("考试", "考核", "测验")

    /**
     * @param events 课表记录（任意顺序）
     * @param today 今天；早于今天的考试不会放进结果（已经考完了）
     * @return 课程名 → 考试日期（同课程多场取最早）
     */
    fun extract(
        events: List<ScheduleEvent>,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault()
    ): Map<String, LocalDate> {
        val result = LinkedHashMap<String, LocalDate>()

        events.forEach { event ->
            val text = listOfNotNull(event.title, event.content).joinToString(" ")
            if (KEYWORDS.none { text.contains(it) }) return@forEach
            // 「期末实习考试」这种和课程同名的事件：title 就是课程名
            val course = event.title?.trim().orEmpty()
            if (course.isEmpty()) return@forEach

            val date = Instant.ofEpochMilli(event.startTime).atZone(zone).toLocalDate()
            if (date.isBefore(today)) return@forEach

            val existing = result[course]
            if (existing == null || date.isBefore(existing)) result[course] = date
        }
        return result
    }
}
