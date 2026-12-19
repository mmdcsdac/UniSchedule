package com.unischedule.data.network

import com.unischedule.parser.ParseOptions
import com.unischedule.parser.TimeParser
import com.unischedule.parser.UniversalCourseParser
import com.unischedule.parser.io.CsvTableReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 线上导入的下半段：**抓到的表 → CSV → 解析器 → 课表事件**。
 *
 * 这段除了 HTTP 请求本身，覆盖了整条链路。它存在的意义是：
 * 抓包地址一旦配好，剩下的部分必须是已经验证过的 —— 否则用户
 * 第一次成功登录时，面对的是一堆没测过的代码。
 */
class HubFetchPipelineTest {

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 与真实页面同构的两行数据 */
    private val table = HubHtmlParser.Table(
        headers = listOf(
            "序号", "周次", "日期", "星期", "节次", "起始时间",
            "课程名称", "授课形式", "年级", "课堂名称", "上课地点"
        ),
        rows = listOf(
            listOf(
                "01", "第2周", "2026-9-10", "星期四", "1-2节", "08:00",
                "物理诊断学", "", "2024", "临床五年一大班,影像,麻醉", "2号教学楼3大"
            ),
            listOf(
                "02", "第2周", "2026-9-10", "星期四", "3-4节", "10:10",
                "全球健康", "", "2024", "影像,麻醉", "2号教学楼20小"
            )
        )
    )

    /** 用真实的写盘路径（fetcher.writeCsv）产出 CSV 字节 */
    private fun csvBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        // writeCsv 不依赖 session，传一个即可
        HubTimetableFetcher(HubSession()).writeCsv(table, out)
        return out.toByteArray()
    }

    private fun parse(): com.unischedule.parser.ParseResult {
        val reader = CsvTableReader.open(
            ByteArrayInputStream(csvBytes()), "hub_timetable.csv"
        )
        return UniversalCourseParser(ParseOptions(timeZone = cst)).parse(reader)
    }

    @Test
    fun `写出的 CSV 带 BOM 且表头完整`() {
        val bytes = csvBytes()
        assertEquals(0xEF.toByte(), bytes[0])
        assertEquals(0xBB.toByte(), bytes[1])
        assertEquals(0xBF.toByte(), bytes[2])
        val text = String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        assertTrue("表头应含 11 列", text.contains("序号") && text.contains("上课地点"))
    }

    @Test
    fun `解析出两个事件且字段正确`() {
        val result = parse()
        assertEquals(2, result.events.size)

        val first = result.events[0]
        assertEquals("物理诊断学", first.title)
        assertEquals("2号教学楼3大", first.location)
        assertEquals(4, first.dayOfWeek)      // 2026-09-10 是周四
        assertEquals(2, first.weekNumber)
        assertEquals(1, first.periodStart)    // 1-2节
        assertEquals(2, first.periodEnd)

        val start = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(first.startTime), cst
        )
        assertEquals("开始时间是 08:00", 8, start.hour)
        assertEquals(0, start.minute)
    }

    @Test
    fun `只有开始时刻时用节次推出结束时间`() {
        // 这是 hub 格式的关键差异：起始时间列只写 08:00，没有结束时间。
        // 1-2 节连上，结束必须是 09:40 —— 按「开始+45分钟」算会得到 08:45，
        // 时长错一倍，日历上显示成一小格。
        val first = parse().events[0]
        val end = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(first.endTime), cst
        )
        assertEquals(9, end.hour)
        assertEquals(40, end.minute)
        assertEquals("时长应为 100 分钟", 100, first.durationMinutes)
    }

    @Test
    fun `星期与日期自洽 不产生冲突警告`() {
        val result = parse()
        assertTrue(
            "日期与星期都写的是周四，不该警告：${result.warnings}",
            result.warnings.none { it.reason.contains("星期与日期不一致") }
        )
    }

    @Test
    fun `序号与年级列被忽略而不是报错`() {
        val mapped = parse().mapping.entries.map { it.columnIndex }
        assertTrue("序号（第 0 列）不该被映射", 0 !in mapped)
        assertTrue("年级（第 8 列）不该被映射", 8 !in mapped)
        assertEquals(2, parse().events.size)
    }

    @Test
    fun `CSV 里的逗号不会串列`() {
        // 课堂名称「临床五年一大班,影像,麻醉」里有逗号 ——
        // OpenCSV 会加引号，解析回来必须还是完整一格
        val events = parse().events
        assertTrue(
            "两门课都该解析出来（串列会导致其中一条解析失败）",
            events.any { it.title == "物理诊断学" } && events.any { it.title == "全球健康" }
        )
    }

    @Test
    fun `节次 3-4 的结束时间是 11 50`() {
        val second = parse().events.first { it.title == "全球健康" }
        val end = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(second.endTime), cst
        )
        assertEquals(11, end.hour)
        assertEquals(50, end.minute)
        assertEquals(3, second.periodStart)
        assertEquals(4, second.periodEnd)
    }

    @Test
    fun `时间解析辅助方法与该格式兼容`() {
        // 起始时间列只给开始时刻，TimeParser 必须返回 end = null（由节次补）
        val parsed = TimeParser.parseTimeRange("08:00")
        assertTrue(parsed != null && parsed.end == null)
    }
}
