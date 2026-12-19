package com.unischedule.data.export

import com.unischedule.data.entity.ScheduleEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 自研轻量 ICS 编码器（RFC 5545 子集）。
 *
 * 用户早前在 ical4j 与自研之间选了自研 —— 课表导出只需要
 * VEVENT 的 SUMMARY/LOCATION/DESCRIPTION/DTSTART/DTEND ，
 * 不值得为这几个字段引一整棵依赖树。
 *
 * 两个 RFC 5545 硬性要求在这里认真实现，否则部分日历 App 会拒收文件：
 *  1. **行折叠**：单行不得超过 75 个八位组（octet），超长在字符边界处
 *     折成 `CRLF + 空格` 续行。中文是 3 字节/字，按字节数折叠，
 *     绝不把一个字的字节劈开（那会造出乱码）。
 *  2. **TEXT 转义**：反斜杠、分号、逗号、换行在文本值里必须转义。
 *
 * 纯 Kotlin，输出 String —— 单测里可以直接断言每一行。
 */
object IcsEncoder {

    private const val FOLD_LIMIT_OCTETS = 75

    private val DT_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /**
     * 把一学期事件编码成 .ics 文件内容。
     *
     * UID 用指纹（sha1 hex）—— 同一门课重复导出产生相同 UID，
     * 支持 UID 的日历 App 会把它识别为同一事件而不是重复导入。
     */
    fun encode(events: List<ScheduleEvent>, zone: ZoneId): String = buildString {
        append("BEGIN:VCALENDAR\r\n")
        append("VERSION:2.0\r\n")
        append("PRODID:-//UniSchedule//CN\r\n")
        append("CALSCALE:GREGORIAN\r\n")

        events.forEach { event ->
            val eventZone = runCatching { ZoneId.of(event.timeZone) }.getOrDefault(zone)
            append("BEGIN:VEVENT\r\n")
            append(fold("UID:${event.fingerprint}@unischedule")).append("\r\n")
            append(fold("DTSTAMP:${DT_FORMAT.format(Instant.now().atZone(ZoneId.of("UTC")))}Z")).append("\r\n")
            append(fold(dtProperty("DTSTART", event.startTime, eventZone))).append("\r\n")
            append(fold(dtProperty("DTEND", event.endTime, eventZone))).append("\r\n")
            append(fold("SUMMARY:${escapeText(event.title)}")).append("\r\n")
            event.location?.takeIf { it.isNotBlank() }?.let {
                append(fold("LOCATION:${escapeText(it)}")).append("\r\n")
            }
            val description = buildString {
                event.teacher?.takeIf { it.isNotBlank() }?.let { append("老师：").append(it).append('\n') }
                event.groupTag?.takeIf { it.isNotBlank() }?.let { append("分组：").append(it).append('\n') }
                event.teachingMode?.takeIf { it.isNotBlank() }?.let { append("授课方式：").append(it).append('\n') }
                event.content?.takeIf { it.isNotBlank() }?.let { append("教学内容：").append(it) }
            }.trim()
            if (description.isNotEmpty()) {
                append(fold("DESCRIPTION:${escapeText(description)}")).append("\r\n")
            }
            append("END:VEVENT\r\n")
        }

        append("END:VCALENDAR\r\n")
    }

    /**
     * 日期时间属性。
     *
     * UTC 时区用 Z 后缀（`DTSTART:20260907T080000Z`）；
     * 其它时区带 TZID 参数（`DTSTART;TZID=Asia/Shanghai:20260907T080000`）。
     * 带 TZID 时时间是墙钟时间 —— 某些日历 App 只认这种写法。
     */
    private fun dtProperty(name: String, epochMillis: Long, zone: ZoneId): String {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zone)
        return if (zone.id == "UTC") {
            "$name:${DT_FORMAT.format(zoned)}Z"
        } else {
            "$name;TZID=${zone.id}:${DT_FORMAT.format(zoned)}"
        }
    }

    /**
     * TEXT 值转义（RFC 5545 §3.3.11）：
     * 反斜杠 → `\\`，分号 → `\;`，逗号 → `\,`，换行 → `\n`。
     */
    fun escapeText(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                ';' -> append("\\;")
                ',' -> append("\\,")
                '\n' -> append("\\n")
                '\r' -> Unit // 单行文本里直接丢回车
                else -> append(ch)
            }
        }
    }

    /**
     * 行折叠：超过 75 八位组时在字符边界处插入 CRLF+空格。
     *
     * 按 UTF-8 字节数累计 —— 中文 3 字节一个字，
     * 累计到接近上限时停住，绝不劈开一个多字节字符。
     * 折叠处本身（CRLF + 1 空格）不计入下一行限额外的要求，
     * 这里采取最常见实现：新行从 1 个空格后重新计数。
     */
    fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= FOLD_LIMIT_OCTETS) return line

        val out = StringBuilder(line.length + 16)
        var octets = 0
        for (ch in line) {
            val charBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            // 当前字符放不下了（留 0 余量）：先折叠再写
            if (octets + charBytes > FOLD_LIMIT_OCTETS) {
                out.append("\r\n ")
                octets = 1 // 续行的起始空格占 1 个八位组
            }
            out.append(ch)
            octets += charBytes
        }
        return out.toString()
    }
}
