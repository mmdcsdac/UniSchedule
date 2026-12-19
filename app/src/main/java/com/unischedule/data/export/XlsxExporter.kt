package com.unischedule.data.export

import com.unischedule.data.entity.ScheduleEvent
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 把课表写成 .xlsx（Apache POI）。
 *
 * 输出格式刻意**接近常见的教务导出**：一行一节课、按开始时间排序，
 * 日期/星期/节次/起止时间分列 —— 这样导出给同学也能被
 * 其它课表 App 直接解析（含本 App 自己重新导入）。
 */
object XlsxExporter {

    private val weekdayNames = arrayOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    fun write(events: List<ScheduleEvent>, out: OutputStream, zone: ZoneId) {
        // 导出器自己排序：不依赖调用方传进来的顺序，输出永远确定
        val sorted = events.sortedBy { it.startTime }
        XSSFWorkbook().use { workbook ->
            val sheet = workbook.createSheet("课表")

            val header = sheet.createRow(0)
            HEADERS.forEachIndexed { i, h -> header.createCell(i).setCellValue(h) }

            sorted.forEachIndexed { index, event ->
                val row: Row = sheet.createRow(index + 1)
                writeRow(row, event, zone)
            }
            // 列宽给个合理初值，Excel 打开不至于全挤在默认宽度
            COLUMN_WIDTHS.forEachIndexed { i, w -> sheet.setColumnWidth(i, w) }
            workbook.write(out)
        }
    }

    private fun writeRow(row: Row, event: ScheduleEvent, zone: ZoneId) {
        val start = Instant.ofEpochMilli(event.startTime).atZone(zone)
        val end = Instant.ofEpochMilli(event.endTime).atZone(zone)
        val cells = arrayOf(
            event.title,
            start.format(dateFmt),
            weekdayNames.getOrElse(event.dayOfWeek ?: 0) { "" },
            periodLabel(event),
            start.format(timeFmt),
            end.format(timeFmt),
            event.location.orEmpty(),
            event.teacher.orEmpty(),
            event.groupTag.orEmpty(),
            event.weekNumber?.toString().orEmpty(),
            event.teachingMode.orEmpty(),
            event.courseCategory.orEmpty(),
            event.content.orEmpty()
        )
        cells.forEachIndexed { i, v -> row.createCell(i).setCellValue(v) }
    }

    private fun periodLabel(event: ScheduleEvent): String = when {
        event.periodStart == null -> ""
        event.periodEnd == null || event.periodEnd == event.periodStart ->
            event.periodStart.toString()
        else -> "${event.periodStart}-${event.periodEnd}"
    }

    val HEADERS = arrayOf(
        "课程名称", "日期", "星期", "节次", "开始时间", "结束时间",
        "上课地点", "任课老师", "分组", "周次", "授课方式", "课程类别", "教学内容"
    )

    /** 列宽（POI 单位 1/256 字符宽） */
    private val COLUMN_WIDTHS = intArrayOf(
        20 * 256, 12 * 256, 8 * 256, 8 * 256, 10 * 256, 10 * 256,
        22 * 256, 12 * 256, 10 * 256, 8 * 256, 12 * 256, 12 * 256, 40 * 256
    )
}
