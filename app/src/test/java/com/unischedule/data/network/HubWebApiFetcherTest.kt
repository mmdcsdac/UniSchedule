package com.unischedule.data.network

import com.unischedule.parser.ParseOptions
import com.unischedule.parser.UniversalCourseParser
import com.unischedule.parser.io.CsvTableReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 华科 HUB 网页课表第二套配置的测试。
 *
 * 所有 JSON 样本均来自 2026-12-22 真实登录态下 schedule 系列接口的取证结果，
 * 覆盖「网页格式与 Excel 不同」「教学内容不存在」这两个核心事实。
 */
class HubWebApiFetcherTest {

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    private val termJson = """
        {"QMKSZC":19,"XQMC":"2026年秋季","QSRQ":"2026-08-31 00:00:00",
         "JSRQ":"2027-01-16 00:00:00","XQH":"20261"}
    """.trimIndent()

    private val weekRangeJson = """
        {"SFFJ":"0","ZZC":20,"ZCFW":[
          {"KS":"2026-08-31","JS":"2026-09-06","ZC":1},
          {"KS":"2026-09-07","JS":"2026-09-13","ZC":2}
        ]}
    """.trimIndent()

    private val dayJson = """
        [
          {"JSJC":"2","JSSJ":"09:40","MXNJ":"2024","ZC":1,"KTRS":"53",
           "KTBH":"20261w9055864","KCMC":"药理学","QSZC":1,"XQH":"20261",
           "KCZXF":4,"JSZC":1,"JGXM":"明章银","QZZC":"1-1周","XQ":"1",
           "JC":"1-2节","KTMC":"影像,麻醉","KSSJ":"08:00","QSJC":"1",
           "KCBH":"w905586","KCZXS":64,"JSMC":"2号教学楼20小","RQ":"2026-08-31"},
          {"JSJC":"8","JSSJ":"17:30","MXNJ":"2024","ZC":1,"KTRS":"130",
           "KTBH":"20261w9055572","KCMC":"预防医学","QSZC":1,"XQH":"20261",
           "KCZXF":2,"JSZC":1,"JGXM":"王爱国","QZZC":"1-1周","XQ":"1",
           "JC":"7-8节","KTMC":"临床五年一大班,影像,麻醉","KSSJ":"15:55","QSJC":"7",
           "KCBH":"w905557","KCZXS":36,"JSMC":"2号教学楼3大","RQ":"2026-08-31"}
        ]
    """.trimIndent()

    @Test
    fun `默认配置指向实测的 HUB 课表接口`() {
        val cfg = HubWebApiConfig.HUST_HUB
        assertEquals("https://hubs.hust.edu.cn", cfg.baseUrl)
        assertEquals(
            "https://hubs.hust.edu.cn/schedule/getStudentScheduleByDate?DATE=2026-08-31",
            cfg.endpoint(cfg.daySchedulePath, "DATE=2026-08-31")
        )
    }

    @Test
    fun `解析当前学期起止日期`() {
        val term = HubWebApiParser.parseTerm(termJson)
        assertEquals("20261", term.xqh)
        assertEquals("2026年秋季", term.name)
        assertEquals("2026-08-31", term.start.toString())
        assertEquals("2027-01-16", term.end.toString())
    }

    @Test
    fun `日课表转成与 Excel 一致的 22 列且教学内容为空`() {
        val rows = HubWebApiParser.parseDay(dayJson)
        assertEquals(2, rows.size)
        assertEquals(22, rows[0].size)
        assertEquals(HubWebApiParser.HEADERS, listOf(
            "周次", "日期", "星期", "节次", "起始时间", "课程代码", "课程名称",
            "课程类别", "授课方式", "教学内容", "学时", "任课老师", "职称",
            "上课地点", "合班", "分组名称", "分组数", "语种", "开课院系",
            "课堂名称", "人数", "备注"
        ))

        val first = rows[0]
        assertEquals("1", first[0])                 // 周次
        assertEquals("2026-08-31", first[1])        // 日期
        assertEquals("周一", first[2])               // 星期
        assertEquals("1-2", first[3])               // 节次
        assertEquals("08:00-09:40", first[4])       // 起始时间
        assertEquals("w905586", first[5])           // 课程代码
        assertEquals("药理学", first[6])             // 课程名称
        assertEquals("", first[HubWebApiParser.CONTENT_COLUMN]) // 教学内容：网页没有
        assertEquals("2", first[10])                // 学时：本次课 2 节，而非总学时 64
        assertEquals("明章银", first[11])            // 任课老师
        assertEquals("2号教学楼20小", first[13])     // 上课地点
        assertEquals("影像,麻醉", first[19])         // 课堂名称（含逗号）
        assertEquals("53", first[20])               // 人数
        assertEquals("起止周：1-1周", first[21])     // 备注
    }

    @Test
    fun `节次与星期归一化`() {
        assertEquals("1-2", HubWebApiParser.normalizePeriod("1-2节"))
        assertEquals("9-12", HubWebApiParser.normalizePeriod("9-12"))
        assertEquals("周一", HubWebApiParser.weekday("1"))
        assertEquals("周日", HubWebApiParser.weekday("7"))
    }

    @Test
    fun `登录失效返回 HTML 时明确报登录失效而不是静默空课表`() {
        try {
            HubWebApiParser.parseDay("<html><body>cas/login</body></html>")
            fail("应该抛 HubException")
        } catch (e: HubException) {
            assertTrue(e.message!!.contains("重新登录"))
        }
    }

    @Test
    fun `整学期抓取走真实接口顺序并产出可导入 CSV`() {
        val requested = mutableListOf<String>()
        val fetcher = HubWebApiFetcher(HubWebApiConfig.HUST_HUB) { url ->
            requested += url
            when {
                url.contains("getCurrentXq") -> termJson
                url.contains("selectZzc") -> weekRangeJson
                url.contains("getStudentScheduleByDate") && url.contains("2026-08-31") -> dayJson
                url.contains("getStudentScheduleByDate") -> "[]"
                else -> throw HubException("未知接口 $url")
            }
        }
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = fetcher.fetch { done, total -> progress += done to total }

        assertEquals("2026年秋季", result.termName)
        assertEquals(2, result.table.rows.size)
        assertEquals(0, result.failedDays)
        assertEquals("https://hubs.hust.edu.cn/schedule/getCurrentXq", requested[0])
        assertTrue(requested[1].contains("selectZzc?XQH=20261"))
        assertTrue(requested.any { it.contains("DATE=2026-08-31") })
        assertTrue(progress.isNotEmpty())
        assertEquals(result.days, progress.last().first)

        val out = ByteArrayOutputStream()
        HubTimetableFetcher(HubSession()).writeCsv(result.table, out)
        val bytes = out.toByteArray()
        assertEquals(0xEF.toByte(), bytes[0])

        val reader = CsvTableReader.open(
            ByteArrayInputStream(bytes, 3, bytes.size - 3), "hub_timetable.csv"
        )
        val parsed = UniversalCourseParser(ParseOptions(timeZone = cst)).parse(reader)
        assertEquals(2, parsed.events.size)
        val first = parsed.events.first { it.title == "药理学" }
        assertEquals("2号教学楼20小", first.location)
        assertEquals("明章银", first.teacher)
        assertTrue(first.content.isNullOrEmpty()) // 网页端没有教学内容，不得编造
        assertEquals(1, first.weekNumber)
        assertEquals(1, first.periodStart)
        assertEquals(2, first.periodEnd)
        val start = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(first.startTime), cst)
        assertEquals(8, start.hour)
        assertEquals(0, start.minute)
    }
}
