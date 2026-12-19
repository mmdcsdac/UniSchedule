package com.unischedule.parser.io

import android.util.Log
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.usermodel.WorkbookFactory
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * .xlsx / .xls 读取器，基于 Apache POI。
 *
 * ## 内存
 * 样例文件 485 行 × 22 列，用 XSSFWorkbook 全量读入约几 MB，完全可以接受。
 * 若将来遇到几万行的巨型课表，可换成 POI 的流式 API（SXSSF/EventModel），
 * 但那样会失去随机访问能力，而表头探测需要反复回看前几行。
 * 因此这里选择简单可靠的实现，把复杂度留给真正需要的时候。
 *
 * ## 单元格取值
 * 统一转成字符串，其中日期/时间单元格按中文习惯格式化——
 * 真实的教务表格里，日期列常常是「日期格式的数值」而不是文本，
 * 若不做这一步，上层会拿到 `45123` 这种序列号而无法解析。
 */
class XlsxTableReader private constructor(
    private val workbook: Workbook,
    private val stream: InputStream
) : TableReader {

    override val sheetNames: List<String> =
        (0 until workbook.numberOfSheets).map { workbook.getSheetName(it) }

    override var currentSheet: String = sheetNames.firstOrNull() ?: ""
        private set

    private var sheet: Sheet = workbook.getSheetAt(0)

    /** 缓存已解析的行，避免表头探测与数据解析两次遍历都走 POI */
    private val rowCache = HashMap<Int, List<String?>>()

    override fun selectSheet(name: String): Boolean {
        val idx = workbook.getSheetIndex(name)
        if (idx < 0) return false
        sheet = workbook.getSheetAt(idx)
        currentSheet = name
        rowCache.clear()
        return true
    }

    override val rowCount: Int get() = sheet.lastRowNum + 1

    override val columnCount: Int
        get() {
            // 取所有行里最宽的一行作为列数——教务表格常有合并单元格导致首行列数偏少
            var max = 0
            val it = sheet.rowIterator()
            while (it.hasNext()) {
                max = maxOf(max, it.next().lastCellNum.toInt())
            }
            return max
        }

    override fun row(index: Int): List<String?> {
        rowCache[index]?.let { return it }
        val r: Row? = sheet.getRow(index)
        val width = maxOf(columnCount, 1)
        val values = if (r == null) {
            List(width) { null }
        } else {
            (0 until maxOf(r.lastCellNum.toInt(), 0)).map { c -> readCell(r.getCell(c)) }
        }
        rowCache[index] = values
        return values
    }

    override fun head(n: Int): List<List<String?>> = (0 until minOf(n, rowCount)).map { row(it) }

    override fun close() {
        rowCache.clear()
        runCatching { workbook.close() }
        runCatching { stream.close() }
    }

    private fun readCell(cell: Cell?): String? {
        if (cell == null) return null
        return try {
            when (cell.cellType) {
                CellType.BLANK -> null
                CellType.BOOLEAN -> cell.booleanCellValue.toString()
                CellType.ERROR -> null

                CellType.NUMERIC ->
                    if (DateUtil.isCellDateFormatted(cell)) formatDateCell(cell)
                    else trimNumber(cell.numericCellValue)

                CellType.STRING -> cell.stringCellValue.trim().ifEmpty { null }

                CellType.FORMULA -> {
                    // 公式单元格：先尝试按缓存值取，取不到再退回公式文本
                    try {
                        when (cell.cachedFormulaResultType) {
                            CellType.NUMERIC ->
                                if (DateUtil.isCellDateFormatted(cell)) formatDateCell(cell)
                                else trimNumber(cell.numericCellValue)
                            CellType.STRING -> cell.stringCellValue.trim().ifEmpty { null }
                            CellType.BOOLEAN -> cell.booleanCellValue.toString()
                            else -> null
                        }
                    } catch (e: Exception) {
                        null
                    }
                }

                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "单元格读取失败 ${cell.address}", e)
            null
        }
    }

    /**
     * 日期单元格格式化。
     *
     * 关键点：值里带时间的（时分秒非零）输出成 `yyyy年MM月dd日 HH:mm`，
     * 纯日期的输出 `yyyy年MM月dd日`。
     * 这样做是因为教务表格里「日期」和「日期+时间」列往往用了同一种单元格格式，
     * 统一成中文格式后，上层的多格式解析器才能用同一套规则处理。
     */
    private fun formatDateCell(cell: Cell): String {
        val dt: LocalDateTime = cell.localDateTimeCellValue
        return if (dt.hour == 0 && dt.minute == 0 && dt.second == 0) {
            dt.toLocalDate().format(DATE_FMT)
        } else {
            dt.format(DATETIME_FMT)
        }
    }

    /** 去掉 POI 读出来的 `23.0` 这种多余小数位 */
    private fun trimNumber(v: Double): String? =
        if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString()
        else v.toString()

    companion object {
        private const val TAG = "XlsxTableReader"
        private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年MM月dd日")
        private val DATETIME_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm")

        /**
         * Excel 日期序列号 → LocalDate。
         * 基准取 1899-12-30（而非 1900-01-01），以抵消 Excel 的 1900 闰年 bug。
         */
        fun fromExcelSerial(serial: Double): LocalDate =
            LocalDate.of(1899, 12, 30).plusDays(serial.toLong())

        fun fromExcelSerialTime(serial: Double): LocalTime {
            val frac = serial - Math.floor(serial)
            val secondsOfDay = Math.round(frac * 86400.0).toInt()
            return LocalTime.ofSecondOfDay(secondsOfDay.toLong().coerceIn(0, 86399))
        }

        /**
         * @param isXls 是否 .xls（HSSF）。POI 的 WorkbookFactory 会自动嗅探，
         *              这个参数只是给调用方一个显式的语义出口。
         */
        fun open(stream: InputStream, isXls: Boolean = false): XlsxTableReader {
            val wb = try {
                WorkbookFactory.create(stream)
            } catch (e: Exception) {
                throw TableReadException.Corrupted(e.message ?: "POI 打开失败", e)
            }
            if (wb.numberOfSheets == 0) {
                runCatching { wb.close() }
                throw TableReadException.EmptyDocument()
            }
            return XlsxTableReader(wb, stream)
        }
    }
}
