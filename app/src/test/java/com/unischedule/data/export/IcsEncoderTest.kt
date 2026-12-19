package com.unischedule.data.export

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneId

/**
 * ICS 编码器的三个 RFC 5545 坑：转义、折行、时区。
 * 输出是纯字符串，直接逐行断言。
 */
class IcsEncoderTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun event(
        title: String = "药理学",
        location: String? = null,
        description: String? = null,
        start: Long = epoch(LocalDate.of(2026, 9, 7), 8),
        end: Long = epoch(LocalDate.of(2026, 9, 7), 9, 40),
        timeZone: String = "Asia/Shanghai"
    ) = ScheduleEvent(
        id = 1,
        title = title,
        startTime = start,
        endTime = end,
        timeZone = timeZone,
        location = location,
        content = description,
        fingerprint = Fingerprint.of(title, start, location, null)
    )

    // ---------------- 结构 ----------------

    @Test
    fun `日历头尾正确`() {
        val ics = IcsEncoder.encode(listOf(event()), zone)
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"))
        assertTrue(ics.trimEnd().endsWith("END:VCALENDAR"))
        assertTrue(ics.contains("PRODID:-//UniSchedule//CN"))
    }

    @Test
    fun `事件包含必要字段`() {
        val ics = IcsEncoder.encode(
            listOf(event(location = "2号教学楼3大(1层)", description = "老师：阮秋蓉")),
            zone
        )
        assertTrue("SUMMARY 缺了", ics.contains("SUMMARY:药理学"))
        assertTrue("LOCATION 缺了", ics.contains("LOCATION:2号教学楼3大(1层)"))
        // 描述由编码器拼装：「教学内容：」前缀 + content 字段
        assertTrue("DESCRIPTION 缺了", ics.contains("DESCRIPTION:教学内容：老师：阮秋蓉"))
        assertTrue("UID 缺了", ics.contains("UID:"))
    }

    @Test
    fun `非 UTC 时区带 TZID 参数`() {
        val ics = IcsEncoder.encode(listOf(event()), zone)
        // 2026-09-07 08:00 上海
        assertTrue(
            "应包含 TZID 与墙钟时间，实际：$ics",
            ics.contains("DTSTART;TZID=Asia/Shanghai:20260907T080000")
        )
        assertTrue(
            ics.contains("DTEND;TZID=Asia/Shanghai:20260907T094000")
        )
    }

    @Test
    fun `UTC 时区用 Z 后缀`() {
        val ics = IcsEncoder.encode(listOf(event(timeZone = "UTC")), zone)
        assertTrue(ics.contains("DTSTART:20260907T000000Z"))
    }

    // ---------------- 转义 ----------------

    @Test
    fun `分号逗号反斜杠换行全部转义`() {
        val escaped = IcsEncoder.escapeText("a;b,c\\d\ne")
        assertEquals("a\\;b\\,c\\\\d\\ne", escaped)
    }

    @Test
    fun `地点含逗号时转义进 LOCATION`() {
        val ics = IcsEncoder.encode(
            listOf(event(location = "同济校区,3号楼")), zone
        )
        assertTrue(ics.contains("LOCATION:同济校区\\,3号楼"))
    }

    @Test
    fun `描述里的换行被转义成字面反斜杠n`() {
        val ics = IcsEncoder.encode(
            listOf(event(description = "老师：明章银\n分组：1组")), zone
        )
        assertTrue(ics.contains("DESCRIPTION:教学内容：老师：明章银\\n分组：1组"))
    }

    // ---------------- 折行 ----------------

    @Test
    fun `短行不折`() {
        assertEquals("SUMMARY:药理学", IcsEncoder.fold("SUMMARY:药理学"))
    }

    @Test
    fun `超长行折行后每段不超过 75 字节且以 CRLF 空格续行`() {
        val long = "DESCRIPTION:" + "教学内容非常非常长".repeat(20)
        val folded = IcsEncoder.fold(long)
        assertTrue("应发生折行", folded.contains("\r\n "))

        // 每一段（去掉折行标记后）UTF-8 长度都不超 75
        folded.split("\r\n ").forEach { segment ->
            val len = segment.toByteArray(StandardCharsets.UTF_8).size
            assertTrue("段长 $len 超限", len <= 75)
        }
        // 折行不丢内容
        assertEquals(
            long, folded.replace("\r\n ", "")
        )
    }

    @Test
    fun `折行不劈开中文字符`() {
        // 构造一个纯中文长行，验证折点处内容还原后完全一致（UTF-8 无乱码）
        val long = "SUMMARY:" + "病理学实验教学课程名称特别长".repeat(6)
        val folded = IcsEncoder.fold(long)
        assertEquals(long, folded.replace("\r\n ", ""))
    }

    // ---------------- UID ----------------

    @Test
    fun `同一事件两次导出 UID 相同`() {
        val e = event()
        val ics1 = IcsEncoder.encode(listOf(e), zone)
        val ics2 = IcsEncoder.encode(listOf(e), zone)
        val uid1 = ics1.lineSequence().first { it.startsWith("UID:") }
        val uid2 = ics2.lineSequence().first { it.startsWith("UID:") }
        assertEquals(uid1, uid2)
        assertTrue(uid1.endsWith("@unischedule"))
    }

    @Test
    fun `不同事件 UID 不同`() {
        val a = event(start = epoch(LocalDate.of(2026, 9, 7), 8))
        val b = event(start = epoch(LocalDate.of(2026, 9, 8), 8))
        val ics = IcsEncoder.encode(listOf(a, b), zone)
        val uids = ics.lineSequence().filter { it.startsWith("UID:") }.toList()
        assertEquals(2, uids.size)
        assertFalse(uids[0] == uids[1])
    }

    @Test
    fun `空列表只有日历骨架`() {
        val ics = IcsEncoder.encode(emptyList(), zone)
        assertFalse(ics.contains("BEGIN:VEVENT"))
        assertTrue(ics.contains("BEGIN:VCALENDAR"))
    }
}
