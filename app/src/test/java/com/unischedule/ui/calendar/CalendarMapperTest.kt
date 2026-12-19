package com.unischedule.ui.calendar

import com.unischedule.data.calendar.ExternalCalendarEvent
import com.unischedule.data.util.Fingerprint
import com.unischedule.ui.timetable.WeekMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 系统日历事件 → 课表事件的映射。
 *
 * 固定 Asia/Shanghai 时区跑：节次反查、周次推导都依赖时区，
 * 测试必须显式传，不能让机器时区左右结果。
 */
class CalendarMapperTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** 学期第 1 周周一 = 2026-08-31（与真实数据一致） */
    private val week1Monday = epoch(LocalDate.of(2026, 8, 31), 0)

    private fun external(
        title: String?,
        start: Long,
        end: Long,
        location: String? = null,
        description: String? = null,
        timeZone: String = "Asia/Shanghai"
    ) = ExternalCalendarEvent(1, title, start, end, location, description, timeZone)

    @Test
    fun `普通事件完整映射`() {
        val e = CalendarMapper.map(
            external(
                "药理学", epoch(LocalDate.of(2026, 9, 7), 8, 0), epoch(LocalDate.of(2026, 9, 7), 9, 40),
                location = "2号教学楼20小(5层)"
            ),
            week1Monday, zone
        )!!
        assertEquals("药理学", e.title)
        assertEquals(1, e.dayOfWeek)      // 2026-09-07 是周一
        assertEquals(2, e.weekNumber)     // 第 2 周
        assertEquals(1, e.periodStart)    // 08:00-09:40 → 第 1-2 节
        assertEquals(2, e.periodEnd)
        assertEquals("2号教学楼20小(5层)", e.location)
        assertEquals(
            Fingerprint.of("药理学", e.startTime, "2号教学楼20小(5层)", null),
            e.fingerprint
        )
    }

    @Test
    fun `节次反查使用结束时间减一分钟`() {
        // 09:40 结束：DEFAULT 表第 2 节是 08:55-09:40，边界处属于第 2 节
        val e = CalendarMapper.map(
            external("早课", epoch(LocalDate.of(2026, 9, 7), 8, 0), epoch(LocalDate.of(2026, 9, 7), 9, 40)),
            week1Monday, zone
        )!!
        assertEquals(1, e.periodStart)
        assertEquals(2, e.periodEnd)
    }

    @Test
    fun `非标准时间段反查不到节次但不丢事件`() {
        // 22:30-23:00 在第 12 节（21:15-22:00）之后，反查不到任何节
        val e = CalendarMapper.map(
            external("深夜排练", epoch(LocalDate.of(2026, 9, 7), 22, 30), epoch(LocalDate.of(2026, 9, 7), 23, 0)),
            week1Monday, zone
        )!!
        assertNull("反查不到节次时事件仍保留，只是网格摆不了", e.periodStart)
        assertEquals("深夜排练", e.title)
    }

    @Test
    fun `晚间时间段反查为 10-11 节`() {
        // 20:00 落在第 10 节（19:25-20:10），20:59 落在第 11 节（20:20-21:05）
        val e = CalendarMapper.map(
            external("晚自习", epoch(LocalDate.of(2026, 9, 7), 20, 0), epoch(LocalDate.of(2026, 9, 7), 21, 0)),
            week1Monday, zone
        )!!
        assertEquals(10, e.periodStart)
        assertEquals(11, e.periodEnd)
    }

    @Test
    fun `空标题丢弃`() {
        assertNull(
            CalendarMapper.map(
                external("  ", epoch(LocalDate.of(2026, 9, 7), 8, 0), epoch(LocalDate.of(2026, 9, 7), 9, 0)),
                week1Monday, zone
            )
        )
    }

    @Test
    fun `起止相等或倒置的占位事件丢弃`() {
        assertNull(
            CalendarMapper.map(
                external("占位", 1000, 1000), week1Monday, zone
            )
        )
        assertNull(
            CalendarMapper.map(
                external("倒置", 2000, 1000), week1Monday, zone
            )
        )
    }

    @Test
    fun `周次锚点缺失时周次为 null`() {
        val e = CalendarMapper.map(
            external("药理学", epoch(LocalDate.of(2026, 9, 7), 8, 0), epoch(LocalDate.of(2026, 9, 7), 9, 40)),
            week1Monday = null, zone
        )!!
        assertNull(e.weekNumber)
        assertEquals(1, e.dayOfWeek)
    }

    @Test
    fun `派生字段按设备时区算 而不是事件自带时区`() {
        // 事件自带 America/New_York 时区，绝对时间 = 上海 2026-09-07 08:00
        // （纽约当时还是周日）。网格派生必须按设备（上海）算：周一、第 1-2 节，
        // 否则外来时区的事件会被摆错格子 —— 这是真机踩过的坑。
        val nyZone = ZoneId.of("America/New_York")
        val start = epoch(LocalDate.of(2026, 9, 7), 8, 0) // 上海周一早上 8 点
        val e = CalendarMapper.map(
            external("跨时区课", start, start + 3_600_000, timeZone = nyZone.id),
            week1Monday, zone
        )!!
        assertEquals("导入后事件属于本地课表，时区记设备时区", zone.id, e.timeZone)
        assertEquals("按设备时区算星期：上海是周一", 1, e.dayOfWeek)
        assertEquals("按设备时区反查节次：08:00 是第 1 节", 1, e.periodStart)
    }

    @Test
    fun `周次推导与 WeekMath 锚点一致`() {
        // 第 20 周的周一 = 8/31 + 19 周 = 2027-01-11
        val monday = WeekMath.weekMonday(epoch(LocalDate.of(2027, 1, 15), 10), zone)
        val e = CalendarMapper.map(
            external("期末", epoch(LocalDate.of(2027, 1, 15), 10, 0), epoch(LocalDate.of(2027, 1, 15), 11, 0)),
            week1Monday, zone
        )!!
        assertEquals(20, e.weekNumber)
        assertEquals(monday, WeekMath.weekMonday(e.startTime, zone))
    }

    @Test
    fun `描述与地点原样保留`() {
        val e = CalendarMapper.map(
            external(
                "物理诊断学",
                epoch(LocalDate.of(2026, 9, 8), 14, 0),
                epoch(LocalDate.of(2026, 9, 8), 15, 35),
                location = "2号教学楼3大(1层)",
                description = "老师：阮秋蓉\n分组：1组"
            ),
            week1Monday, zone
        )!!
        assertEquals("2号教学楼3大(1层)", e.location)
        assertEquals("老师：阮秋蓉\n分组：1组", e.content)
        assertEquals(2, e.dayOfWeek) // 2026-09-08 是周二
    }
}
