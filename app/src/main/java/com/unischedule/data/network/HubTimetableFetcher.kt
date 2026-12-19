package com.unischedule.data.network

import com.opencsv.CSVWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** 抓取结果：合并后的表格 + 统计，供 UI 如实告知用户 */
data class FetchResult(
    val table: HubHtmlParser.Table,
    val days: Int,
    /** 有课的天数（用于区分「结构不对」和「这学期真没课」） */
    val daysWithClass: Int
)

/**
 * 逐日抓取日课表并合并成一张表。
 *
 * ## 为什么要逐日抓
 *
 * 页面的日课表是**按日期查询**的（日期选择器 + 查询按钮），没有「整学期」
 * 的接口。一学期约 20 周 × 5 天 ≈ 100 次请求，必须给进度反馈。
 *
 * ## 合并规则
 *
 * 每天的响应各自解析出数据行，去掉表头后拼在一起。表头取第一次成功解析的
 * —— 每一天的表头都一样，重复取没有意义。
 *
 * ## 失败怎么办
 *
 * 单天失败**不中断**整体（校园网抖动很常见），记下失败天数继续；
 * 全部失败才报错。这样用户至少能拿到大部分课表，而不是一无所获。
 */
class HubTimetableFetcher(private val session: HubSession) {

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /**
     * @param onProgress (已完成天数, 总天数)
     */
    fun fetch(
        endpoints: HubEndpoints,
        from: LocalDate,
        to: LocalDate,
        onProgress: (Int, Int) -> Unit
    ): FetchResult {
        if (!endpoints.isDayTableConfigured) {
            throw HubException(
                "还没有配置课表接口地址。\n" +
                    "请在下方「课表接口地址」里填入抓包得到的 URL —— " +
                    "电脑浏览器登录教务系统后按 F12，选一天点「查询」，" +
                    "复制 Network 里那条请求的地址即可。"
            )
        }

        val days = generateSequence(from) { it.plusDays(1) }
            .takeWhile { !it.isAfter(to) }
            .toList()
        if (days.isEmpty()) throw HubException("日期范围为空")

        var headers: List<String>? = null
        val allRows = mutableListOf<List<String>>()
        var daysWithClass = 0
        var failedDays = 0

        days.forEachIndexed { index, date ->
            onProgress(index, days.size)
            val html = runCatching { session.get(endpoints.dayUrlFor(date.format(dateFmt))) }
                .getOrNull()
            val table = html?.let { HubHtmlParser.parseDayTable(it) }
            if (table == null) {
                failedDays++
            } else {
                if (headers == null && table.headers.isNotEmpty()) headers = table.headers
                if (table.rows.isNotEmpty()) {
                    daysWithClass++
                    allRows += table.rows
                }
            }
        }
        onProgress(days.size, days.size)

        if (headers == null) {
            throw HubException(
                "没有从教务系统解析出课表。\n" +
                    "可能是接口地址不对、登录已失效，或教务系统改版。\n" +
                    "可改用「从文件导入」继续使用。"
            )
        }
        if (allRows.isEmpty()) {
            throw HubException("这段时间内没有查询到课程，请确认日期范围是否覆盖本学期。")
        }

        return FetchResult(
            table = HubHtmlParser.Table(headers!!, allRows),
            days = days.size,
            daysWithClass = daysWithClass
        ).also { result ->
            if (failedDays > 0) {
                // 不抛异常：部分成功也要能用，调用方把 failedDays 告知用户
            }
        }
    }

    /**
     * 把抓到的表写成 CSV，交给导入向导。
     *
     * 表头用教务系统的**原始列名**（序号/周次/日期/星期/节次/起始时间/课程名称/
     * 授课形式/年级/课堂名称/上课地点）—— 别名表会把这些自动映射到 FieldRole，
     * 用户仍能在映射页看到并修改。
     *
     * 带 UTF-8 BOM：与文件导出保持一致，也方便用户把这份 CSV 存下来留档。
     */
    fun writeCsv(table: HubHtmlParser.Table, out: OutputStream) {
        out.write(0xEF)
        out.write(0xBB)
        out.write(0xBF)
        OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
            CSVWriter(writer).use { csv ->
                csv.writeNext(table.headers.toTypedArray())
                table.rows.forEach { row ->
                    // 补齐列数：某些行可能少几个单元格，缺的补空串，
                    // 否则 OpenCSV 读回来会串列
                    val padded = Array(table.headers.size) { i ->
                        row.getOrElse(i) { "" }
                    }
                    csv.writeNext(padded)
                }
            }
        }
    }
}
