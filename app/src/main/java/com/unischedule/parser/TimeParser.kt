package com.unischedule.parser

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 多格式时间解析。
 *
 * 教务系统导出的表格里，同一个字段在不同学校、不同年份的写法差别极大，
 * 而用户没法要求教务改格式。所以这里对每种字段都尽量多认几种写法，
 * 认不出来就返回 null 让上层如实报告，**绝不猜**——猜错的时间会变成错误的闹铃。
 *
 * 全部方法都是纯函数、不抛异常，方便单测覆盖。
 */
object TimeParser {

    // ---------------- 日期 ----------------

    private val CN_DATE = Regex("""(\d{4})\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*日""")
    private val SEP_DATE = Regex("""(\d{4})\s*[-/.]\s*(\d{1,2})\s*[-/.]\s*(\d{1,2})""")
    private val COMPACT_DATE = Regex("""^(\d{4})(\d{2})(\d{2})$""")
    private val CN_MONTH_DAY = Regex("""(\d{1,2})\s*月\s*(\d{1,2})\s*日""")
    private val MONTH_DAY = Regex("""^(\d{1,2})\s*[-/.]\s*(\d{1,2})$""")

    /**
     * 解析日期。
     *
     * 支持：`2026年08月31日`、`2026-08-31`、`2026/8/31`、`2026.08.31`、
     * `20260831`、以及 Excel 日期序列号（如 `46265`）。
     *
     * 只有「月日」没有年份时（如 `8月31日`），用 [fallbackYear] 补全。
     * 学期横跨年末，这种写法在 12 月/1 月的课表里很常见，
     * 因此补年时会做一个跨年修正：若月份比 [fallbackMonth] 小很多，说明是下一年。
     *
     * @param fallbackYear  缺年份时的基准年
     * @param fallbackMonth 缺年份时的基准月，用于跨年修正
     */
    fun parseDate(
        raw: String?,
        fallbackYear: Int? = null,
        fallbackMonth: Int? = null
    ): LocalDate? {
        val s = normalize(raw) ?: return null

        CN_DATE.find(s)?.let { m ->
            return safeDate(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }
        SEP_DATE.find(s)?.let { m ->
            return safeDate(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }
        COMPACT_DATE.matchEntire(s)?.let { m ->
            return safeDate(m.groupValues[1], m.groupValues[2], m.groupValues[3])
        }

        // 只有月日
        val md = CN_MONTH_DAY.find(s) ?: MONTH_DAY.matchEntire(s)
        if (md != null && fallbackYear != null) {
            val month = md.groupValues[1].toIntOrNull() ?: return null
            val day = md.groupValues[2].toIntOrNull() ?: return null
            val year = if (fallbackMonth != null && month < fallbackMonth - 6) {
                fallbackYear + 1
            } else {
                fallbackYear
            }
            return safeDate(year.toString(), month.toString(), day.toString())
        }

        // Excel 日期序列号：纯数字且落在合理区间（约 1954-2064 年）
        s.toDoubleOrNull()?.let { serial ->
            if (serial >= 20000 && serial <= 60000) {
                return LocalDate.of(1899, 12, 30).plusDays(serial.toLong())
            }
        }
        return null
    }

    private fun safeDate(y: String, m: String, d: String): LocalDate? = try {
        LocalDate.of(y.toInt(), m.toInt(), d.toInt())
    } catch (e: Exception) {
        null
    }

    // ---------------- 起止时间 ----------------

    /** 匹配 `08:00`、`8:00`、`08：00`（全角冒号） */
    private val HM = Regex("""(\d{1,2})\s*[:：]\s*(\d{1,2})""")

    /** 匹配 `0800` 这种无冒号写法 */
    private val COMPACT_RANGE = Regex("""^(\d{2})(\d{2})\s*[-~—–至到]\s*(\d{2})(\d{2})$""")

    /**
     * 解析起止时间。
     *
     * 支持：`08:00-09:40`、`8:00~9:40`、`08:00—09:40`、`0800-0940`、`08：00-09：40`。
     *
     * 只给了一个时间（如 `08:00`）时 [ParsedTimeRange.end] 为 null，
     * 由调用方决定补多久 —— 这里不替用户做主。
     *
     * 找不到任何时间返回 null。
     */
    fun parseTimeRange(raw: String?): ParsedTimeRange? {
        val s = normalize(raw) ?: return null

        COMPACT_RANGE.matchEntire(s)?.let { m ->
            val v = m.groupValues
            val start = safeTime(v[1], v[2]) ?: return null
            val end = safeTime(v[3], v[4]) ?: return null
            return ParsedTimeRange(start, end)
        }

        val times = HM.findAll(s).mapNotNull { m ->
            safeTime(m.groupValues[1], m.groupValues[2])
        }.toList()

        return when (times.size) {
            0 -> null
            1 -> ParsedTimeRange(times[0], null)
            else -> ParsedTimeRange(times[0], times[1])
        }
    }

    private fun safeTime(h: String, m: String): LocalTime? = try {
        val hour = h.toInt()
        val minute = m.toInt()
        if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute) else null
    } catch (e: Exception) {
        null
    }

    // ---------------- 节次 ----------------

    /**
     * 「表示一段区间」的连接符：连字符、波浪号、破折号、以及中文的「至/到」。
     *
     * 顿号和逗号**不在其中** —— 它们是「枚举」而非「区间」。
     * 这个区分是实际写错之后才补上的：
     * 把 `、`/`,` 混进这里，`1,3,5` 会被当成 1-3 展开成 1,2,3，多出两门课的周次。
     */
    private const val RANGE_SEP = """[-~—–至到]"""

    /** 「表示并列」的连接符。连续两段之间靠它连接 */
    private const val LIST_SEP = """[、,，;；]"""

    /** 节次的合理取值范围。超出这个范围的多半是认错了列 */
    private const val MAX_PERIOD = 20

    /**
     * 解析节次，如 `1-2`、`7-8`、`9-12`、`第5-7节`、`4-4`、`5`、`第3、4节`。
     *
     * 返回值是 (起, 止)。单节（`5`）返回 (5, 5)。
     *
     * 顿号/逗号写的「第3、4节」按**区间**处理（(3,4)）而不是两个独立的节：
     * 中文教务表里它表达的就是「连着上两节」。
     * 但 `1,3,5` 这种是**枚举**，会被识别为不连续，取首尾 (1,5) 并在网格上
     * 占 5 行 —— 对不连续的节次，网格本来也无法精确表达，如实告知比瞎猜好。
     *
     * **注意**：节次**不能**用来推算上课时间。
     * 样例数据里「节次 5-6」对应 14:00-15:35 和 14:30-16:05 两种真实时间，
     * 「节次 7-8」对应 15:55-17:30 和 16:25-18:00。同一个学院内部都不一致。
     * 节次只用于 Phase 4 的网格纵向定位。
     */
    fun parsePeriod(raw: String?): Pair<Int, Int>? {
        val s = normalize(raw) ?: return null
        // 去掉括号里的附加信息（如「5(3学分)」的学分），
        // 否则那个 3 会被当成节次，把 (5,5) 变成 (3,5)
        val cleaned = s
            .replace(Regex("""[（(][^）)]*[）)]"""), "")
            .replace(Regex("""[第节次课\s]"""), "")
        if (cleaned.isEmpty()) return null

        // 取出全部数字，用首尾两个作为区间。
        // 这样 `5、6、7` → (5,7)、`3、4` → (3,4)、`7-5` → (5,7) 都能正确处理，
        // 而只匹配第一对数字会让 `第5、6、7节` 变成 (5,6)，网格上少画一行。
        val nums = Regex("""\d{1,2}""").findAll(cleaned)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
        if (nums.isEmpty()) return null
        // 任何一个数字越界，就认为这一列认错了，整体放弃。
        // 不用 filter 把越界的丢掉 —— 那样 `0-3` 会被悄悄读成第 3 节，
        // 把一个明显的错误变成一个看起来正常的错误答案。
        if (nums.any { it !in 1..MAX_PERIOD }) return null

        val a = nums.first()
        val b = nums.last()
        return if (a <= b) a to b else b to a
    }

    // ---------------- 周次 ----------------

    /**
     * 解析周次，返回展开后的周次列表。
     *
     * 支持：`1`、`第3周`、`1-16`、`1~16周`、`1,3,5`、`1-16周(单)`、`1-16(双周)`。
     * 用于网格课表（一个格子代表多周）；扁平明细表每行只有一个周次，也能用。
     *
     * 只有「单周/双周」而没有范围时返回 null —— 没有基准范围就无法展开，
     * 这种情况交给上层提示用户，而不是擅自假设 1-20 周。
     */
    fun parseWeekNumbers(raw: String?): List<Int>? {
        val s = normalize(raw) ?: return null
        val oddOnly = s.contains("单")
        val evenOnly = s.contains("双")

        // 去掉文字，只留数字和分隔符
        val cleaned = s.replace(Regex("""[第周教学\s]"""), "")
            .replace(Regex("""[（(][^）)]*[）)]"""), "")
        if (cleaned.isEmpty()) return null

        // 先按「并列符」切成若干段，每段要么是区间（1-16），要么是单个数字（3）。
        // 必须先切分再判断：否则 `1,3,5` 会被区间正则当成 `1,3` 而展开成 1,2,3。
        val weeks = linkedSetOf<Int>()
        var matched = false
        cleaned.split(Regex(LIST_SEP)).forEach { segment ->
            val seg = segment.trim()
            if (seg.isEmpty()) return@forEach

            val range = Regex("""^(\d{1,2})\s*$RANGE_SEP\s*(\d{1,2})$""").matchEntire(seg)
            if (range != null) {
                val a = range.groupValues[1].toIntOrNull() ?: return@forEach
                val b = range.groupValues[2].toIntOrNull() ?: return@forEach
                matched = true
                if (a <= b) (a..b).forEach { weeks.add(it) } else (b..a).forEach { weeks.add(it) }
                return@forEach
            }

            // 「第3周」「3周」这类单值：把非数字字符去掉再取
            val single = Regex("""^[^\d]*(\d{1,2})[^\d]*$""").matchEntire(seg)
            if (single != null) {
                single.groupValues[1].toIntOrNull()?.let { weeks.add(it); matched = true }
                return@forEach
            }

            // 段内还混着文字（如「1-3周,7-8周」被切成了「1-3周」），
            // 退回按「提取所有区间、再提取孤立数字」处理
            var consumed = seg
            Regex("""(\d{1,2})\s*$RANGE_SEP\s*(\d{1,2})""").findAll(seg).forEach { m ->
                val a = m.groupValues[1].toIntOrNull() ?: return@forEach
                val b = m.groupValues[2].toIntOrNull() ?: return@forEach
                matched = true
                if (a <= b) (a..b).forEach { weeks.add(it) } else (b..a).forEach { weeks.add(it) }
                consumed = consumed.replace(m.value, " ")
            }
            Regex("""\d{1,2}""").findAll(consumed).forEach { m ->
                m.value.toIntOrNull()?.let { weeks.add(it); matched = true }
            }
        }

        if (!matched) return null
        val sorted = weeks.filter { it in 1..60 }.sorted()
        if (sorted.isEmpty()) return null

        return when {
            oddOnly && !evenOnly -> sorted.filter { it % 2 == 1 }
            evenOnly && !oddOnly -> sorted.filter { it % 2 == 0 }
            else -> sorted
        }.ifEmpty { null }
    }

    /** 只要一个周次时用这个（扁平明细表的「周次」列） */
    fun parseWeek(raw: String?): Int? = parseWeekNumbers(raw)?.firstOrNull()

    // ---------------- 星期 ----------------

    private val CN_NUM = mapOf(
        '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6,
        '日' to 7, '天' to 7, '七' to 7
    )

    private val EN_DAYS = mapOf(
        "mon" to 1, "monday" to 1,
        "tue" to 2, "tues" to 2, "tuesday" to 2,
        "wed" to 3, "weds" to 3, "wednesday" to 3,
        "thu" to 4, "thur" to 4, "thurs" to 4, "thursday" to 4,
        "fri" to 5, "friday" to 5,
        "sat" to 6, "saturday" to 6,
        "sun" to 7, "sunday" to 7
    )

    /**
     * 解析星期，返回 1=周一 … 7=周日（ISO-8601）。
     *
     * 支持 `周一`、`星期三`、`礼拜天`、`周1`、`1`、`Mon`、`Monday`。
     *
     * 之所以连裸数字 `1` 都认：有些教务系统「星期」列导出的就是 1-7，
     * 而这一列既然被映射成了 DAY_OF_WEEK，语义已经确定，不会误判。
     */
    fun parseDayOfWeek(raw: String?): Int? {
        val s = normalize(raw) ?: return null

        EN_DAYS[s.lowercase(Locale.ROOT)]?.let { return it }

        // 中文数字：周/星期/礼拜 + 一~日
        for (ch in s) {
            CN_NUM[ch]?.let { return it }
        }
        // 纯数字：1-7
        val n = s.filter { it.isDigit() }.toIntOrNull()
        if (n != null && n in 1..7) return n
        // 「星期日」里的「日」已被上面覆盖；这里兜 0=周日 的写法
        if (n == 0) return 7
        return null
    }

    // ---------------- 工具 ----------------

    /**
     * 归一化：全角空格→半角、全角冒号→半角、各种破折号统一成 `-`、合并空白。
     *
     * 破折号归一化是必须的：教务从 Word 粘到 Excel 时，
     * `08:00-09:40` 里的连字符常常变成 `—`(U+2014) 或 `–`(U+2013)，
     * 肉眼完全看不出区别，却会让最朴素的分割逻辑全部失效。
     */
    fun normalize(raw: String?): String? {
        val s = raw
            ?.replace('　', ' ')
            ?.replace('：', ':')
            ?.replace(Regex("""[‐-―−]"""), "-")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
        return s?.takeIf { it.isNotEmpty() }
    }
}

data class ParsedTimeRange(val start: LocalTime, val end: LocalTime?)

/**
 * 节次 → 时间的对照表。
 *
 * **只在文件没有「起始时间」列时才用得到**，且只能给一个粗略估计。
 * 真实数据已证明节次与时间不是一一映射（见 [TimeParser.parsePeriod]），
 * 所以用这张表算出来的时间**不足以支撑闹铃**，Phase 2 会为此发一条 warning。
 *
 * Phase 3 可以让用户按自己学校的作息修改这张表。
 */
class PeriodTimeTable(val slots: Map<Int, Pair<LocalTime, LocalTime>>) {

    /** 取 [start]..[end] 节的起止时间。任一节缺失返回 null */
    fun range(start: Int, end: Int): Pair<LocalTime, LocalTime>? {
        val s = slots[start] ?: return null
        val e = slots[end] ?: return null
        return s.first to e.second
    }

    companion object {

        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")

        /**
         * 把节次表序列化成「1=08:00-08:45;2=08:55-09:40;…」。
         *
         * 刻意不用 JSON/其它库：Room 的 TypeConverter 也可以做，
         * 但这种自描述文本**纯 Kotlin 可解析**，JVM 单测直接断言，
         * 且数据库里一眼能看懂（调试友好）。
         */
        fun formatEntries(slots: Map<Int, Pair<LocalTime, LocalTime>>): String =
            slots.entries
                .sortedBy { it.key }
                .joinToString(";") { (period, range) ->
                    "$period=${range.first.format(TIME_FMT)}-${range.second.format(TIME_FMT)}"
                }

        /**
         * 解析 [formatEntries] 的产物。
         *
         * 逐段容错：某一段损坏（缺分隔符、时间不合法）就跳过该节，
         * 绝不因为一段坏数据丢掉整张表 —— 用户手改数据库时也能自愈。
         */
        fun parseEntries(text: String): Map<Int, Pair<LocalTime, LocalTime>> {
            val result = HashMap<Int, Pair<LocalTime, LocalTime>>()
            text.split(';').forEach { segment ->
                if (segment.isBlank()) return@forEach
                val eq = segment.indexOf('=')
                if (eq <= 0) return@forEach
                val period = segment.substring(0, eq).toIntOrNull() ?: return@forEach
                val times = segment.substring(eq + 1).split('-')
                if (times.size != 2) return@forEach
                val start = parseTime(times[0]) ?: return@forEach
                val end = parseTime(times[1]) ?: return@forEach
                if (end <= start) return@forEach
                result[period] = start to end
            }
            return result
        }

        private fun parseTime(text: String): LocalTime? = runCatching {
            LocalTime.parse(text.trim(), TIME_FMT)
        }.getOrNull()

        /** 大多数高校的通用作息，仅供参考 */
        val DEFAULT = PeriodTimeTable(
            mapOf(
                1 to (LocalTime.of(8, 0) to LocalTime.of(8, 45)),
                2 to (LocalTime.of(8, 55) to LocalTime.of(9, 40)),
                3 to (LocalTime.of(10, 10) to LocalTime.of(10, 55)),
                4 to (LocalTime.of(11, 5) to LocalTime.of(11, 50)),
                5 to (LocalTime.of(14, 0) to LocalTime.of(14, 45)),
                6 to (LocalTime.of(14, 55) to LocalTime.of(15, 40)),
                7 to (LocalTime.of(15, 55) to LocalTime.of(16, 40)),
                8 to (LocalTime.of(16, 50) to LocalTime.of(17, 35)),
                9 to (LocalTime.of(18, 30) to LocalTime.of(19, 15)),
                10 to (LocalTime.of(19, 25) to LocalTime.of(20, 10)),
                11 to (LocalTime.of(20, 20) to LocalTime.of(21, 5)),
                12 to (LocalTime.of(21, 15) to LocalTime.of(22, 0))
            )
        )
    }
}
