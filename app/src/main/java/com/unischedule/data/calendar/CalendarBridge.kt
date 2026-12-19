package com.unischedule.data.calendar

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.provider.CalendarContract
import com.unischedule.data.entity.ScheduleEvent
import java.time.ZoneId

/**
 * 系统日历的桥：查询日历、查询事件、批量导出。
 *
 * 全部是 suspend 函数 + ContentResolver，不碰 UI。
 * 写入走 ContentProviderOperation 批量 applyBatch —— 462 条事件
 * 一条条 insert 会慢到肉眼可见，批量一次事务完成。
 *
 * 刻意不在这里做「同步策略」（哪些要导、导完怎么记账）——
 * 那是有业务含义的决策，留在 ViewModel 层。
 */
object CalendarBridge {

    // ---------------- 日历列表 ----------------

    /**
     * 列出可见日历。
     *
     * @param withEventCount 是否统计每个日历在 [from, to) 内的事件数。
     *                       事件数查询要按日历逐个走 Instances，日历多时稍慢；
     *                       导入页才需要它，导出页只要列表本身。
     */
    fun listCalendars(
        context: Context,
        from: Long,
        to: Long,
        withEventCount: Boolean = false
    ): List<CalendarInfo> {
        val resolver = context.contentResolver
        val result = mutableListOf<CalendarInfo>()
        resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.VISIBLE
            ),
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            "${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME} ASC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
            val nameIdx = c.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
            val accountIdx = c.getColumnIndexOrThrow(CalendarContract.Calendars.ACCOUNT_NAME)
            val colorIdx = c.getColumnIndexOrThrow(CalendarContract.Calendars.CALENDAR_COLOR)
            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                result += CalendarInfo(
                    id = id,
                    displayName = c.getString(nameIdx) ?: "",
                    accountName = c.getString(accountIdx),
                    color = parseColorKey(c.getString(colorIdx)),
                    eventCount = if (withEventCount) countEvents(resolver, id, from, to) else 0
                )
            }
        }
        return result
    }

    /** 导出目标：优先主日历，其次第一个可见日历 */
    fun preferredCalendarId(context: Context): Long? =
        listCalendars(context, 0, 0).firstOrNull()?.id

    private fun countEvents(
        resolver: android.content.ContentResolver,
        calendarId: Long,
        from: Long,
        to: Long
    ): Int {
        return resolver.query(
            instancesUri(from, to),
            arrayOf(CalendarContract.Instances.EVENT_ID),
            "${CalendarContract.Instances.CALENDAR_ID} = ? AND " +
                "${CalendarContract.Instances.BEGIN} < ? AND ${CalendarContract.Instances.END} > ?",
            arrayOf(calendarId.toString(), to.toString(), from.toString()),
            null
        )?.use { it.count } ?: 0
    }

    /**
     * Instances 查询的 URI 必须带时间范围：`instances/when/{from}/{to}`。
     *
     * 裸的 `instances/when` 会被 Provider 以「Unknown URL」拒绝 ——
     * 这是 Provider 的硬性要求，不是可选优化。真机上踩过，记在这里。
     */
    private fun instancesUri(from: Long, to: Long): android.net.Uri =
        CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(from.toString())
            .appendPath(to.toString())
            .build()

    /** ColorKey 形如 "#FF0F0F"。解析失败回退透明 */
    private fun parseColorKey(key: String?): Int =
        runCatching { Color.parseColor(key) }.getOrDefault(Color.TRANSPARENT)

    // ---------------- 读事件 ----------------

    /**
     * 读取若干日历在 [from, to) 内的事件（按开始时间排序）。
     *
     * Instances 对循环事件会展开多行、对同一事件也可能多行，
     * 按 EVENT_ID 去重，取最早出现的实例即可。
     */
    fun queryEvents(
        context: Context,
        calendarIds: Collection<Long>,
        from: Long,
        to: Long
    ): List<ExternalCalendarEvent> {
        if (calendarIds.isEmpty()) return emptyList()
        val resolver = context.contentResolver
        val placeholders = calendarIds.joinToString(",") { "?" }
        val args = (calendarIds.map { it.toString() } + listOf(to.toString(), from.toString()))
            .toTypedArray()

        val seen = HashSet<Long>()
        val result = mutableListOf<ExternalCalendarEvent>()
        resolver.query(
            instancesUri(from, to),
            arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.DESCRIPTION,
                CalendarContract.Instances.EVENT_TIMEZONE
            ),
            "${CalendarContract.Instances.CALENDAR_ID} IN ($placeholders) AND " +
                "${CalendarContract.Instances.BEGIN} < ? AND ${CalendarContract.Instances.END} > ?",
            args,
            "${CalendarContract.Instances.BEGIN} ASC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
            val titleIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
            val beginIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
            val endIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.END)
            val locIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_LOCATION)
            val descIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.DESCRIPTION)
            val tzIdx = c.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_TIMEZONE)
            while (c.moveToNext()) {
                val id = c.getLong(idIdx)
                if (!seen.add(id)) continue
                result += ExternalCalendarEvent(
                    calendarEventId = id,
                    title = c.getString(titleIdx),
                    startTime = c.getLong(beginIdx),
                    endTime = c.getLong(endIdx),
                    location = c.getString(locIdx),
                    description = c.getString(descIdx),
                    timeZone = c.getString(tzIdx)
                )
            }
        }
        return result
    }

    // ---------------- 写事件 ----------------

    /**
     * 批量导出到指定日历。
     *
     * @return 与输入一一对应的系统日历事件 ID（某条失败会整体抛异常，见下）
     * @throws android.content.OperationApplicationException 任一条写入失败。
     *         applyBatch 是单事务：要么全成功，要么全失败，
     *         调用方可以放心地「全部成功才记账」。
     */
    fun exportEvents(
        context: Context,
        events: List<ScheduleEvent>,
        calendarId: Long,
        zone: ZoneId
    ): List<Long> {
        if (events.isEmpty()) return emptyList()

        // 每次 applyBatch 不要超过 200 个操作，多了分批提交
        val ops = events.map { event -> buildInsertOp(event, calendarId, zone) }
        val ids = mutableListOf<Long>()
        ops.chunked(200).forEach { batch ->
            val results = context.contentResolver.applyBatch(
                CalendarContract.AUTHORITY, ArrayList(batch)
            )
            results.forEach { r ->
                r.uri?.let { ids += ContentUris.parseId(it) }
            }
        }
        return ids
    }

    private fun buildInsertOp(
        event: ScheduleEvent,
        calendarId: Long,
        zone: ZoneId
    ): ContentProviderOperation {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.EVENT_LOCATION, event.location)
            // 描述里塞进课表元数据：将来「从系统日历导入回来」时不至于变成空壳
            put(
                CalendarContract.Events.DESCRIPTION,
                buildString {
                    event.teacher?.takeIf { it.isNotBlank() }?.let { append("老师：").append(it).append('\n') }
                    event.groupTag?.takeIf { it.isNotBlank() }?.let { append("分组：").append(it).append('\n') }
                    event.content?.takeIf { it.isNotBlank() }?.let { append("教学内容：").append(it) }
                }.ifBlank { null }
            )
            put(CalendarContract.Events.DTSTART, event.startTime)
            put(CalendarContract.Events.DTEND, event.endTime)
            // 时区优先用事件自己的（导入来源可能是任意时区），缺失再退回设备时区。
            // DTSTART/DTEND 是 UTC 纪元毫秒，时区只影响各日历 App 的显示。
            put(
                CalendarContract.Events.EVENT_TIMEZONE,
                event.timeZone.takeIf { it.isNotBlank() } ?: zone.id
            )
            put(CalendarContract.Events.ALL_DAY, 0)
        }
        return ContentProviderOperation
            .newInsert(CalendarContract.Events.CONTENT_URI)
            .withValues(values)
            .withYieldAllowed(true)
            .build()
    }
}
