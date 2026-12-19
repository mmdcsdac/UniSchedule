package com.unischedule.data.export

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

/**
 * xlsx 导出：写完再用 POI 读回来，逐格断言。
 * 这种「导出→重开」的往返测试能抓住列错位、表头丢失这类肉眼难查的问题。
 */
class XlsxExporterTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun event() = ScheduleEvent(
        id = 1,
        title = "药理学",
        startTime = epoch(LocalDate.of(2026, 9, 7), 8),
        endTime = epoch(LocalDate.of(2026, 9, 7), 9, 40),
        timeZone = "Asia/Shanghai",
        location = "2号教学楼20小(5层)",
        teacher = "明章银",
        groupTag = "1组",
        weekNumber = 1,
        dayOfWeek = 1,
        periodStart = 1,
        periodEnd = 2,
        teachingMode = "线下",
        courseCategory = "理论",
        content = "药物代谢动力学",
        fingerprint = Fingerprint.of("药理学", epoch(LocalDate.of(2026, 9, 7), 8), null, null)
    )

    @Test
    fun `往返读回的表头与数据正确`() {
        val out = ByteArrayOutputStream()
        XlsxExporter.write(listOf(event()), out, zone)

        XSSFWorkbook(ByteArrayInputStream(out.toByteArray())).use { wb ->
            val sheet = wb.getSheetAt(0)
            assertEquals("课表", sheet.sheetName)

            val header = sheet.getRow(0)
            XlsxExporter.HEADERS.forEachIndexed { i, h ->
                assertEquals("表头第 $i 列", h, header.getCell(i).stringCellValue)
            }

            val row = sheet.getRow(1)
            assertEquals("药理学", row.getCell(0).stringCellValue)
            assertEquals("2026-09-07", row.getCell(1).stringCellValue)
            assertEquals("周一", row.getCell(2).stringCellValue)
            assertEquals("1-2", row.getCell(3).stringCellValue)
            assertEquals("08:00", row.getCell(4).stringCellValue)
            assertEquals("09:40", row.getCell(5).stringCellValue)
            assertEquals("2号教学楼20小(5层)", row.getCell(6).stringCellValue)
            assertEquals("明章银", row.getCell(7).stringCellValue)
            assertEquals("1组", row.getCell(8).stringCellValue)
            assertEquals("1", row.getCell(9).stringCellValue)
            assertEquals("线下", row.getCell(10).stringCellValue)
            assertEquals("理论", row.getCell(11).stringCellValue)
            assertEquals("药物代谢动力学", row.getCell(12).stringCellValue)
        }
    }

    @Test
    fun `多行按时间排序且互不串列`() {
        val second = event().copy(
            id = 2,
            title = "病理学",
            startTime = epoch(LocalDate.of(2026, 9, 7), 10, 10),
            endTime = epoch(LocalDate.of(2026, 9, 7), 11, 50),
            fingerprint = Fingerprint.of("病理学", 0, null, null)
        )
        val out = ByteArrayOutputStream()
        XlsxExporter.write(listOf(second, event()), out, zone)

        XSSFWorkbook(ByteArrayInputStream(out.toByteArray())).use { wb ->
            val sheet = wb.getSheetAt(0)
            assertEquals("药理学", sheet.getRow(1).getCell(0).stringCellValue)
            assertEquals("病理学", sheet.getRow(2).getCell(0).stringCellValue)
        }
    }

    @Test
    fun `缺节次字段不抛异常`() {
        val noPeriod = event().copy(periodStart = null, periodEnd = null)
        val out = ByteArrayOutputStream()
        XlsxExporter.write(listOf(noPeriod), out, zone)
        XSSFWorkbook(ByteArrayInputStream(out.toByteArray())).use { wb ->
            assertEquals("", wb.getSheetAt(0).getRow(1).getCell(3).stringCellValue)
        }
    }
}
