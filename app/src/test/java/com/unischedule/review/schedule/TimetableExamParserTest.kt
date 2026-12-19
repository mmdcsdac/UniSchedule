package com.unischedule.review.schedule

import com.unischedule.data.entity.ScheduleEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 从课表解析考试日期：用户的课表把考试也排成了单独一条记录，
 * 所以「医学统计学 | 2026-11-20 | 医学统计学考试」这类行要能直接读出来。
 */
class TimetableExamParserTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 11, 10)

    private fun event(title: String, date: String, content: String? = null): ScheduleEvent {
        val millis = LocalDateTime.parse("${date}T08:00:00")
            .atZone(zone).toInstant().toEpochMilli()
        return ScheduleEvent(
            id = 0,
            fingerprint = "$title-$date",
            title = title,
            content = content,
            startTime = millis,
            endTime = millis + 45 * 60_000,
            timeZone = "Asia/Shanghai"
        )
    }

    @Test
    fun `能读出考试记录对应的日期`() {
        val events = listOf(
            event("医学统计学", "2026-11-20", "医学统计学考试"),
            event("药理学", "2027-01-05", "期末考试"),
            event("物理诊断学", "2026-11-10", "第 10 次课") // 普通课，不是考试
        )
        val parsed = TimetableExamParser.extract(events, today, zone)

        assertEquals(LocalDate.of(2026, 11, 20), parsed["医学统计学"])
        assertEquals(LocalDate.of(2027, 1, 5), parsed["药理学"])
        assertTrue("普通课不应被当成考试", "物理诊断学" !in parsed)
    }

    @Test
    fun `同一门课多场考试 取最早`() {
        val events = listOf(
            event("物理诊断学", "2027-01-07", "理论考试"),
            event("物理诊断学", "2026-12-30", "检体技能考试"),
            event("物理诊断学", "2026-12-31", "检体技能考试")
        )
        assertEquals(
            LocalDate.of(2026, 12, 30),
            TimetableExamParser.extract(events, today, zone)["物理诊断学"]
        )
    }

    @Test
    fun `已经考过的不算`() {
        val events = listOf(event("医学统计学", "2026-11-01", "模拟考试"))
        assertTrue(TimetableExamParser.extract(events, today, zone).isEmpty())
    }

    @Test
    fun `标题带考试也算`() {
        val events = listOf(event("医学统计学", "2026-11-20", null))
        assertTrue(TimetableExamParser.extract(events, today, zone).isEmpty())

        val named = listOf(event("医学统计学考试", "2026-11-20", null))
        assertEquals(
            LocalDate.of(2026, 11, 20),
            TimetableExamParser.extract(named, today, zone)["医学统计学考试"]
        )
    }

    @Test
    fun `没有考试记录时返回空`() {
        val events = listOf(event("病理学", "2026-12-01", "细胞损伤"))
        assertTrue(TimetableExamParser.extract(events, today, zone).isEmpty())
    }
}
