package com.unischedule.data.network

import com.unischedule.review.json.LiteJson
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 华科 HUB 网页课表（JSON 接口）的解析与整学期抓取。
 *
 * ## 取证依据（2026-12-22，真实登录态下调用）
 *
 * `GET /schedule/getCurrentXq` 返回：
 * ```
 * {"QMKSZC":19,"XQMC":"2026年秋季","QSRQ":"2026-08-31 00:00:00",
 *  "JSRQ":"2027-01-16 00:00:00","XQH":"20261"}
 * ```
 *
 * `GET /schedule/getStudentScheduleByDate?DATE=2026-08-31` 返回 JSON 数组，
 * 每条是一节课的全大写字段：
 * `RQ`(日期)、`ZC`(周次)、`XQ`(星期)、`JC`(节次)、`QSJC`/`JSJC`(起止节次)、
 * `KSSJ`/`JSSJ`(起止时间)、`KCBH`(课程代码)、`KCMC`(课程名称)、
 * `JGXM`(任课老师)、`JSMC`(教室)、`KTMC`(课堂名称)、`KTRS`(人数)、
 * `QZZC`(起止周)、`KCZXS`(总学时)、`KCZXF`(学分)……
 *
 * ## 与用户平时导入的 Excel 的关键差异
 *
 * Excel 有 22 列，含「课程类别 / 授课方式 / **教学内容** / 职称 / 合班 /
 * 分组名称 / 分组数 / 语种 / 开课院系 / 备注」；网页 JSON **没有这些字段**，
 * 尤其「教学内容」（每节课具体讲什么）完全不存在。这里统一输出与 Excel
 * 完全一致的 22 列表头，缺失列留空，让导入向导和列映射零改动兼容，
 * 但绝不能凭空编造教学内容 —— 界面必须显式提醒用户。
 */
object HubWebApiParser {

    /** 与用户 Excel 完全一致的 22 列表头，顺序也一致 */
    val HEADERS: List<String> = listOf(
        "周次", "日期", "星期", "节次", "起始时间", "课程代码", "课程名称",
        "课程类别", "授课方式", "教学内容", "学时", "任课老师", "职称",
        "上课地点", "合班", "分组名称", "分组数", "语种", "开课院系",
        "课堂名称", "人数", "备注"
    )

    /** 教学内容列的下标，供 UI / 测试校验它确实为空 */
    const val CONTENT_COLUMN = 9

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** 当前学期信息 */
    data class TermInfo(
        val xqh: String,
        val name: String,
        val start: LocalDate?,
        val end: LocalDate?
    )

    /** 单周起止日期（selectZzc 的 ZCFW 项） */
    data class WeekRange(val week: Int, val start: LocalDate?, val end: LocalDate?)

    /** 把 JSON 对象按大写键取字符串 */
    private fun field(obj: Map<String, Any?>, vararg keys: String): String {
        for (key in keys) {
            val v = LiteJson.stringOrNull(obj[key])?.trim().orEmpty()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    fun parseTerm(json: String): TermInfo {
        val obj = LiteJson.asObjectOrNull(LiteJson.parse(json))
            ?: throw HubException("当前学期信息格式不对，请确认已登录 HUB")
        return TermInfo(
            xqh = field(obj, "XQH"),
            name = field(obj, "XQMC"),
            start = parseDate(field(obj, "QSRQ")),
            end = parseDate(field(obj, "JSRQ"))
        )
    }

    /** 解析学期列表，返回「学期号 → 学期名」 */
    fun parseTermList(json: String): List<Pair<String, String>> {
        val arr = LiteJson.asArrayOrNull(LiteJson.parse(json)) ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = LiteJson.asObjectOrNull(item) ?: return@mapNotNull null
            val xqh = field(obj, "XQH")
            if (xqh.isEmpty()) null else xqh to field(obj, "XQMC")
        }
    }

    fun parseWeekRanges(json: String): List<WeekRange> {
        val obj = LiteJson.asObjectOrNull(LiteJson.parse(json)) ?: return emptyList()
        val arr = LiteJson.asArrayOrNull(obj["ZCFW"]) ?: return emptyList()
        return arr.mapNotNull { item ->
            val w = LiteJson.asObjectOrNull(item) ?: return@mapNotNull null
            WeekRange(
                week = field(w, "ZC").toIntOrNull() ?: 0,
                start = parseDate(field(w, "KS")),
                end = parseDate(field(w, "JS"))
            )
        }
    }

    /**
     * 把一天的日课表 JSON 数组转成与 Excel 同序的 22 列数据行。
     *
     * 日课表接口返回的是数组；若已被重定向到登录页（HTML），抛出带提示的异常。
     */
    fun parseDay(json: String): List<List<String>> {
        val trimmed = json.trim()
        if (!trimmed.startsWith("[")) {
            throw HubException("HUB 返回了非课表数据，登录可能已失效，请重新登录 HUB 后再试")
        }
        val arr = LiteJson.asArrayOrNull(LiteJson.parse(trimmed)) ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = LiteJson.asObjectOrNull(item) ?: return@mapNotNull null
            val course = field(obj, "KCMC")
            if (course.isEmpty()) return@mapNotNull null

            val period = normalizePeriod(field(obj, "JC"))
            val startPeriod = field(obj, "QSJC").toIntOrNull()
            val endPeriod = field(obj, "JSJC").toIntOrNull()
            // Excel 的「学时」列是本次课占几节，网页的 KCZXS 是整门课总学时，
            // 语义不同，所以用起止节次推算本次课学时，避免把 64 学时塞进一节课。
            val hours = when {
                startPeriod != null && endPeriod != null && endPeriod >= startPeriod ->
                    (endPeriod - startPeriod + 1).toString()
                else -> period.substringAfter('-', period).toIntOrNull()?.toString().orEmpty()
            }
            val startTime = field(obj, "KSSJ")
            val endTime = field(obj, "JSSJ")
            val timeRange = if (startTime.isNotEmpty() && endTime.isNotEmpty()) {
                "$startTime-$endTime"
            } else {
                startTime
            }
            val weekRange = field(obj, "QZZC")
            val remark = buildString {
                if (weekRange.isNotEmpty()) append("起止周：").append(weekRange)
            }

            listOf(
                field(obj, "ZC"),                     // 周次
                field(obj, "RQ"),                     // 日期
                weekday(field(obj, "XQ")),            // 星期
                period,                               // 节次
                timeRange,                            // 起始时间
                field(obj, "KCBH"),                   // 课程代码
                course,                               // 课程名称
                "",                                   // 课程类别（网页无）
                "",                                   // 授课方式（网页无）
                "",                                   // 教学内容（网页无，绝不编造）
                hours,                                // 学时（本次课）
                field(obj, "JGXM"),                   // 任课老师
                "",                                   // 职称（网页无）
                field(obj, "JSMC"),                   // 上课地点
                "",                                   // 合班（网页无）
                "",                                   // 分组名称（网页无）
                "",                                   // 分组数（网页无）
                "",                                   // 语种（网页无）
                "",                                   // 开课院系（网页无）
                field(obj, "KTMC"),                   // 课堂名称
                field(obj, "KTRS"),                   // 人数
                remark                                // 备注
            )
        }
    }

    /** 节次 "1-2节" / "1-2" → "1-2" */
    fun normalizePeriod(raw: String): String =
        raw.trim().replace("节", "").replace(Regex("\\s+"), "")

    /** 星期 "1".."7" → "周一".."周日"（也兼容已是中文的情况） */
    fun weekday(raw: String): String = when (raw.trim()) {
        "1" -> "周一"
        "2" -> "周二"
        "3" -> "周三"
        "4" -> "周四"
        "5" -> "周五"
        "6" -> "周六"
        "7", "0" -> "周日"
        else -> raw.trim()
    }

    fun parseDate(raw: String): LocalDate? {
        val datePart = raw.trim().take(10)
        return runCatching { LocalDate.parse(datePart, dateFmt) }.getOrNull()
    }

    /** 生成与 [HEADERS] 同序的一行，缺失列补空 */
    fun paddedRow(row: List<String>): Array<String> =
        Array(HEADERS.size) { i -> row.getOrElse(i) { "" } }
}

/**
 * 按学期逐日抓取 HUB 的 JSON 日课表。
 *
 * [request] 是纯函数 `(完整URL) -> 响应文本`，真正发请求由调用方注入
 * （Activity 里用 [HubSession] 带 WebView Cookie 发请求），这样解析与
 * 合并逻辑能在 JVM 单测里直接跑真实 JSON。
 */
class HubWebApiFetcher(
    private val config: HubWebApiConfig,
    private val request: (String) -> String
) {

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    data class Result(
        val table: HubHtmlParser.Table,
        val termName: String,
        val days: Int,
        val failedDays: Int
    )

    fun fetch(onProgress: (Int, Int) -> Unit = { _, _ -> }): Result {
        val term = HubWebApiParser.parseTerm(
            request(config.endpoint(config.currentTermPath))
        )
        val xqh = config.termOverride.ifBlank { term.xqh }
        if (xqh.isBlank()) {
            throw HubException("没有拿到当前学期号，请确认已登录 HUB 网页")
        }

        val weeks = runCatching {
            HubWebApiParser.parseWeekRanges(
                request(config.endpoint(config.weekRangePath, "XQH=$xqh"))
            )
        }.getOrDefault(emptyList())

        val (from, to) = dateRange(term, weeks)
        val days = generateSequence(from) { it.plusDays(1) }
            .takeWhile { !it.isAfter(to) }
            .take(MAX_DAYS)
            .toList()
        if (days.isEmpty()) throw HubException("学期日期范围为空，请稍后重试或改用文件导入")

        val rows = mutableListOf<List<String>>()
        var failedDays = 0
        days.forEachIndexed { index, date ->
            if (index % 5 == 0 || index == days.lastIndex) {
                onProgress(index + 1, days.size)
            }
            val url = config.endpoint(config.daySchedulePath, "DATE=${date.format(dateFmt)}")
            val json = runCatching { request(url) }.getOrNull()
            if (json == null) {
                failedDays++
            } else {
                runCatching { HubWebApiParser.parseDay(json) }
                    .onSuccess { rows += it }
                    .onFailure { failedDays++ }
            }
        }
        onProgress(days.size, days.size)

        if (failedDays == days.size) {
            throw HubException(
                "整学期请求全部失败。请确认 HUB 登录态仍有效（网页里能看到课表），" +
                    "或检查校园网连接后重试。"
            )
        }
        if (rows.isEmpty()) {
            throw HubException("本学期在网页上查询不到课程，请确认学期是否正确，或改用文件导入")
        }
        return Result(
            table = HubHtmlParser.Table(HubWebApiParser.HEADERS, rows),
            termName = term.name,
            days = days.size,
            failedDays = failedDays
        )
    }

    /** 优先用学期起止日期，缺失时用周次表或当前日期兜底 */
    private fun dateRange(
        term: HubWebApiParser.TermInfo,
        weeks: List<HubWebApiParser.WeekRange>
    ): Pair<LocalDate, LocalDate> {
        if (term.start != null && term.end != null && !term.end.isBefore(term.start)) {
            return term.start to term.end
        }
        val starts = weeks.mapNotNull { it.start }
        val ends = weeks.mapNotNull { it.end }
        if (starts.isNotEmpty() && ends.isNotEmpty()) {
            return starts.sorted().first() to ends.sorted().last()
        }
        val today = LocalDate.now()
        return today.minusDays(60) to today.plusDays(140)
    }

    private companion object {
        /** 一个学期最多 30 周，兜底上限防止异常日期把请求数撑爆 */
        const val MAX_DAYS = 210
    }
}
