package com.unischedule.data.export

import com.opencsv.CSVWriter
import com.unischedule.data.entity.ScheduleEvent
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 把课表写成 .csv（OpenCSV）。
 *
 * 开头写 UTF-8 BOM：没有 BOM 时 Excel 会按 GBK 解码，
 * 中文全部变成乱码 —— 这是 CSV 导出的第一大坑。
 */
object CsvExporter {

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    fun write(events: List<ScheduleEvent>, out: OutputStream, zone: ZoneId) {
        // BOM 必须先于任何内容写入
        out.write(0xEF.toInt())
        out.write(0xBB.toInt())
        out.write(0xBF.toInt())

        OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
            CSVWriter(writer).use { csv ->
                csv.writeNext(XlsxExporter.HEADERS)
                // 导出器自己排序：不依赖调用方传进来的顺序
                events.sortedBy { it.startTime }.forEach { event ->
                    csv.writeNext(rowOf(event, zone))
                }
            }
        }
    }

    private fun rowOf(event: ScheduleEvent, zone: ZoneId): Array<String> {
        val start = Instant.ofEpochMilli(event.startTime).atZone(zone)
        val end = Instant.ofEpochMilli(event.endTime).atZone(zone)
        return arrayOf(
            event.title,
            start.format(dateFmt),
            event.dayOfWeek?.toString().orEmpty(),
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
    }

    private fun periodLabel(event: ScheduleEvent): String = when {
        event.periodStart == null -> ""
        event.periodEnd == null || event.periodEnd == event.periodStart ->
            event.periodStart.toString()
        else -> "${event.periodStart}-${event.periodEnd}"
    }
}
