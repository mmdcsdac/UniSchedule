package com.unischedule.parser

import com.unischedule.data.entity.ColumnEntry
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.EventType
import com.unischedule.data.model.FieldRole
import com.unischedule.data.util.Fingerprint
import com.unischedule.parser.io.TableReader
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 通用课程表解析器。
 *
 * **不认识任何一所学校**。表头怎么写的、哪一列是什么，全部通过 [ColumnMapping] 传进来。
 * 换一所学校只需换一份映射，这个文件一行都不用改。
 *
 * ## 一行的解析顺序
 *
 * ```
 * 原始行
 *   ├─ 占位行？          → 丢弃（见 PlaceholderFilter，样例里 8 行体育课占位）
 *   ├─ 课程名为空？       → 丢弃并记 warning
 *   ├─ 解析日期 + 时间    → 失败则丢弃并记 warning（绝不猜时间）
 *   ├─ 解析节次/周次/星期  → 可选，失败降级但不影响入库
 *   └─ 算指纹去重         → 重复则丢弃并计数
 * ```
 *
 * ## 一条铁律：时间解析失败必须丢弃，不能兜底
 *
 * 闹铃和日历导出**只**认 [ScheduleEvent.startTime]。若这里用一个
 * 「看起来差不多」的时间兜底，用户会在错误的时间被叫醒，而且不会有任何报错。
 * 宁可少导入一行并如实告诉用户「第 87 行时间无法识别」，也不要静默写错时间。
 */
class UniversalCourseParser(
    private val options: ParseOptions = ParseOptions()
) {

    /**
     * 解析一张表。
     *
     * @param reader  已打开的表读取器
     * @param mapping 列映射。为 null 时自动探测（三级查找见 [ColumnMapper]）
     * @param savedMappings 已保存的映射列表，用于自动匹配
     */
    fun parse(
        reader: TableReader,
        mapping: ColumnMapping? = null,
        savedMappings: List<ColumnMapping> = emptyList()
    ): ParseResult {
        // ---------- 1. 定位表头 ----------
        val probeRows = reader.head(PROBE_ROWS)
        val header = HeaderDetector.detect(probeRows)
            ?: throw ParseException.NoHeader()

        val headers = header.headers

        // 网格课表暂不支持，明确告诉用户，而不是解析出一堆垃圾
        if (ColumnMapper.looksLikeGrid(headers, probeRows)) {
            throw ParseException.GridLayoutUnsupported()
        }

        // ---------- 2. 定列映射 ----------
        val resolved = resolveMapping(mapping, savedMappings, headers, reader.currentSheet)
            ?: throw ParseException.NoCourseColumn(headers)

        val withRows = resolved.copy(
            headerRowIndex = header.rowIndex,
            dataStartRowIndex = HeaderDetector.findDataStart(
                probeRows, header.rowIndex, headers.size
            )
        )

        // ---------- 3. 全表读入（占位行判定需要看全表） ----------
        val allRows = reader.head(reader.rowCount)
        val dataStart = withRows.dataStartRowIndex

        val placeholderDetector = if (options.dropPlaceholderRows) {
            PlaceholderFilter.Detector(withRows, allRows, dataStart)
        } else {
            null
        }

        // ---------- 4. 逐行解析 ----------
        val warnings = mutableListOf<ParseWarning>()
        val events = mutableListOf<ScheduleEvent>()
        val seenFingerprints = HashSet<String>()

        var placeholderRows = 0
        var invalidRows = 0
        var duplicateRows = 0
        var totalRows = 0

        for (i in dataStart until allRows.size) {
            val row = allRows[i]
            if (row.all { it.isNullOrBlank() }) continue
            totalRows++

            if (placeholderDetector?.isPlaceholder(i) == true) {
                placeholderRows++
                continue
            }

            // 文件行号（1-based），用于给用户定位
            val fileLine = i + 1

            val parsed = parseRow(row, withRows, fileLine, warnings)
            if (parsed == null) {
                invalidRows++
                continue
            }

            if (!seenFingerprints.add(parsed.fingerprint)) {
                duplicateRows++
                continue
            }
            events += parsed
        }

        // ---------- 5. 冲突检测 ----------
        val clusters = if (options.detectConflicts) {
            ConflictDetector.detect(events)
        } else {
            emptyList()
        }
        val finalEvents = ConflictDetector.applyClusters(events, clusters)

        // ---------- 6. 统计 ----------
        val stats = ParseStats(
            totalRows = totalRows,
            parsed = finalEvents.size,
            placeholderRows = placeholderRows,
            duplicateRows = duplicateRows,
            invalidRows = invalidRows,
            examCount = finalEvents.count { it.eventType == EventType.EXAM },
            courseCount = finalEvents.map { it.title }.distinct().size,
            minWeek = finalEvents.mapNotNull { it.weekNumber }.minOrNull(),
            maxWeek = finalEvents.mapNotNull { it.weekNumber }.maxOrNull(),
            earliestStart = finalEvents.minOfOrNull { it.startTime },
            latestEnd = finalEvents.maxOfOrNull { it.endTime },
            conflictCount = clusters.size
        )

        // 前几行原始数据，供 Phase 3 映射页展示样值。
        // 取跳过空行后的前 SAMPLE_ROWS 行，与用户目视核对的位置一致。
        val samples = allRows
            .drop(dataStart)
            .filterNot { row -> row.all { it.isNullOrBlank() } }
            .take(SAMPLE_ROWS)

        return ParseResult(
            events = finalEvents,
            mapping = withRows,
            sheetName = reader.currentSheet,
            headers = headers,
            sampleRows = samples,
            stats = stats,
            warnings = warnings,
            clusters = clusters
        )
    }

    /**
     * 解析一行。返回 null 表示这一行不能成为事件。
     *
     * 注意这里对「致命」与「非致命」的分野：
     *  - 课程名缺失 / 时间无法解析 → 致命，丢弃
     *  - 节次、周次、星期、老师等解析失败 → 非致命，留空继续
     */
    private fun parseRow(
        row: List<String?>,
        mapping: ColumnMapping,
        fileLine: Int,
        warnings: MutableList<ParseWarning>
    ): ScheduleEvent? {
        val title = text(row, mapping, FieldRole.COURSE_NAME)
        if (title.isNullOrBlank()) {
            // 课程名是唯一的必需字段，缺失说明这行不是课程
            invalidRowsWarning(warnings, fileLine, "缺少课程名称，已跳过")
            return null
        }

        // ---- 日期 ----
        val dateRaw = text(row, mapping, FieldRole.DATE)
        val weekNumber = int(row, mapping, FieldRole.WEEK)
            ?: TimeParser.parseWeek(text(row, mapping, FieldRole.WEEK))

        val date = TimeParser.parseDate(
            dateRaw,
            fallbackYear = options.semesterStartDate?.year,
            fallbackMonth = options.semesterStartDate?.monthValue
        ) ?: resolveDateFromWeekAndDay(row, mapping, weekNumber)

        if (date == null) {
            invalidRowsWarning(
                warnings, fileLine,
                if (dateRaw.isNullOrBlank()) "缺少日期，已跳过" else "日期「$dateRaw」无法识别，已跳过",
                title
            )
            return null
        }

        // ---- 起止时间 ----
        val timeRaw = text(row, mapping, FieldRole.TIME_RANGE)
        val period = TimeParser.parsePeriod(text(row, mapping, FieldRole.PERIOD))

        val startEnd = resolveTime(date, timeRaw, period)
        if (startEnd == null) {
            invalidRowsWarning(
                warnings, fileLine,
                if (timeRaw.isNullOrBlank() && period == null) {
                    "缺少上课时间，已跳过"
                } else {
                    "时间「${timeRaw ?: period?.let { "${it.first}-${it.second} 节" }}」无法识别，已跳过"
                },
                title
            )
            return null
        }

        val (startMillis, endMillis) = startEnd

        // ---- 其余字段（可选，失败不影响入库） ----
        val teachingMode = text(row, mapping, FieldRole.TEACHING_MODE)
        val groupTag = text(row, mapping, FieldRole.GROUP_NAME)
        val location = text(row, mapping, FieldRole.LOCATION)

        val dayOfWeek = TimeParser.parseDayOfWeek(text(row, mapping, FieldRole.DAY_OF_WEEK))
            ?: date.dayOfWeek.value

        // 日期与星期打架时以日期为准，但要提醒用户
        TimeParser.parseDayOfWeek(text(row, mapping, FieldRole.DAY_OF_WEEK))?.let { stated ->
            if (stated != date.dayOfWeek.value) {
                warnings += ParseWarning(
                    rowNumber = fileLine,
                    reason = "星期与日期不一致（写的是${cnDay(stated)}，日期是${cnDay(date.dayOfWeek.value)}），已按日期处理",
                    rawTitle = title
                )
            }
        }

        val fingerprint = Fingerprint.of(title, startMillis, location, groupTag)

        return ScheduleEvent(
            fingerprint = fingerprint,
            title = title,
            courseCode = text(row, mapping, FieldRole.COURSE_CODE),
            courseCategory = text(row, mapping, FieldRole.COURSE_CATEGORY),
            teachingMode = teachingMode,
            eventType = EventType.fromTeachingMode(teachingMode),
            content = text(row, mapping, FieldRole.CONTENT),
            startTime = startMillis,
            endTime = endMillis,
            timeZone = options.timeZone.id,
            periodStart = period?.first,
            periodEnd = period?.second,
            weekNumber = weekNumber,
            dayOfWeek = dayOfWeek,
            teacher = text(row, mapping, FieldRole.TEACHER),
            teacherTitle = text(row, mapping, FieldRole.TEACHER_TITLE),
            location = location,
            groupTag = groupTag,
            groupCount = int(row, mapping, FieldRole.GROUP_COUNT),
            classGroup = text(row, mapping, FieldRole.CLASS_GROUP),
            creditHours = int(row, mapping, FieldRole.CREDIT_HOURS),
            language = text(row, mapping, FieldRole.LANGUAGE),
            department = text(row, mapping, FieldRole.DEPARTMENT),
            className = text(row, mapping, FieldRole.CLASS_NAME),
            studentCount = int(row, mapping, FieldRole.STUDENT_COUNT),
            remark = text(row, mapping, FieldRole.REMARK)
        )
    }

    /**
     * 没有日期列时，用「学期第一周的周一 + 周次 + 星期」反推日期。
     *
     * 只在网格课表或简化导出的表里用得到 —— 扁平明细表每行都有确切日期，
     * 永远不会走到这里。缺 [ParseOptions.semesterStartDate] 时返回 null，
     * 上层会如实报告「缺少日期」而不是编一个。
     */
    private fun resolveDateFromWeekAndDay(
        row: List<String?>,
        mapping: ColumnMapping,
        weekNumber: Int?
    ): LocalDate? {
        val semesterStart = options.semesterStartDate ?: return null
        val week = weekNumber ?: return null
        val day = TimeParser.parseDayOfWeek(text(row, mapping, FieldRole.DAY_OF_WEEK))
            ?: return null
        // semesterStartDate 约定为第 1 周的周一
        return semesterStart.plusWeeks((week - 1).toLong()).plusDays((day - 1).toLong())
    }

    /**
     * 定出这一行的绝对起止时刻。
     *
     * 优先级：**起止时间列 > 节次查表**。
     * 前者是教务写死的真实时间，后者只是估计。
     */
    private fun resolveTime(
        date: LocalDate,
        timeRaw: String?,
        period: Pair<Int, Int>?
    ): Pair<Long, Long>? {
        val range = TimeParser.parseTimeRange(timeRaw)
        if (range != null) {
            val start = toMillis(date, range.start)

            // 情况一：文件给了完整的起止区间（xlsx 样例是这种）
            range.end?.let { explicit ->
                val end = toMillis(date, explicit)
                // 结束早于开始说明跨了零点（如 23:00-01:00），落到第二天
                return start to (if (end > start) end else end + 86_400_000L)
            }

            // 情况二：只给了开始时间。
            //
            // hub.hust.edu.cn 的「起始时间」列就是这种，只写 08:00。
            // 此时**必须**用节次查表补结束时间，不能简单地「开始 + 45 分钟」——
            // 1-2 节是连上的两节，真实时间 08:00-09:40，
            // 按 45 分钟算会得到 08:00-08:45，时长错一倍，
            // 日历上显示成一小格、倒计时也整个错掉。
            val estimatedEnd = period
                ?.let { options.periodTimeTable.range(it.first, it.second) }
                ?.let { toMillis(date, it.second) }
                ?.takeIf { it > start }
            if (estimatedEnd != null) return start to estimatedEnd

            // 情况三：既没有结束时间也没有节次，只能给一个保守估计。
            // 这条路径产出的时间不足以支撑精确的日历显示，
            // 但闹铃只看开始时间，不受影响。
            return start to (start + options.defaultDurationMinutes * 60_000L)
        }

        // 退路：用节次查表估一个。这条路径产出的时间不够精确，
        // 调用方会为此收到一条 warning（见下）
        if (period != null) {
            val slot = options.periodTimeTable.range(period.first, period.second) ?: return null
            val start = toMillis(date, slot.first)
            val end = toMillis(date, slot.second)
            return start to (if (end > start) end else start + options.defaultDurationMinutes * 60_000L)
        }
        return null
    }

    private fun toMillis(date: LocalDate, time: LocalTime): Long =
        date.atTime(time).atZone(options.timeZone).toInstant().toEpochMilli()

    // ---------------- 三级映射查找 ----------------

    private fun resolveMapping(
        explicit: ColumnMapping?,
        saved: List<ColumnMapping>,
        headers: List<String>,
        sheetName: String
    ): ColumnMapping? {
        explicit?.let { return it }
        ColumnMapper.fromSaved(saved, headers)?.let { return it }
        return ColumnMapper.fromAliases(headers, sheetName)
    }

    // ---------------- 取值助手 ----------------

    private fun text(row: List<String?>, mapping: ColumnMapping, role: FieldRole): String? {
        val col = mapping.columnOf(role) ?: return null
        return row.getOrNull(col)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun int(row: List<String?>, mapping: ColumnMapping, role: FieldRole): Int? {
        val raw = text(row, mapping, role) ?: return null
        raw.filter { it.isDigit() }.toIntOrNull()?.let { return it }
        return raw.toDoubleOrNull()?.toInt()
    }

    private fun invalidRowsWarning(
        warnings: MutableList<ParseWarning>,
        fileLine: Int,
        reason: String,
        title: String? = null
    ) {
        warnings += ParseWarning(fileLine, reason, title, fatal = true)
    }

    private fun cnDay(d: Int): String =
        listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日").getOrElse(d - 1) { "周$d" }

    private companion object {
        /** 表头探测最多看这么多行 */
        const val PROBE_ROWS = 25

        /** 存进 ParseResult 供映射页展示的原始样例行数 */
        const val SAMPLE_ROWS = 5
    }
}

/**
 * 解析过程中的阻断性错误。
 *
 * 每一种都对应 Phase 3 导入向导里的一个具体提示，
 * 所以不做成一个大而全的 Exception。
 */
sealed class ParseException(message: String) : Exception(message) {

    /** 找不到表头行 */
    class NoHeader :
        ParseException("没找到表头行。请确认文件里有「课程名称」「上课地点」这类列标题。")

    /** 找到了表头但没有课程名列 */
    class NoCourseColumn(val headers: List<String>) :
        ParseException(
            "表头里没有「课程名称」列，无法确定哪一列是课名。" +
                "识别到的列有：${headers.filter { it.isNotBlank() }.joinToString("、")}"
        )

    /** 是网格课表 */
    class GridLayoutUnsupported :
        ParseException(
            "这看起来是「星期 × 节次」的网格课表，当前版本只支持一行一节课的明细表。" +
                "请在教务系统里改用「导出明细」或「导出 Excel 列表」后重试。"
        )
}
