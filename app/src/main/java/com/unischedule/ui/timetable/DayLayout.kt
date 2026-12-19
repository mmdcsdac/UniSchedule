package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent

/**
 * 日视图的并行日程布局。
 *
 * 与周视图的 [BlockLayout] 的区别：
 *  - 周视图按**节次**摆格，一格一行，行高固定
 *  - 日视图按**真实时间**摆，纵向是连续的时间轴 ——
 *    这样才能看出「这节课 100 分钟、那节 45 分钟」，
 *    也才能把**时间上真正重叠**的课并排显示
 *
 * 列分配仍是经典的贪心：按开始时间排序，每块放进第一个「上一块已经结束」的列；
 * 列宽 = 1 / 与它重叠的块数。
 *
 * 纯 Kotlin，不碰图形 API，单测直接断言。
 */
object DayLayout {

    /** 一个要绘制的块（可能由多条同课同时间的事件合并而来，如平行班） */
    data class Block(
        val events: List<ScheduleEvent>,
        val startTime: Long,
        val endTime: Long
    ) {
        val title: String get() = events.first().title
    }

    data class Placed(
        val block: Block,
        val columnIndex: Int,
        /** 与它重叠的块数（含自身），列宽 = 1/columnCount */
        val columnCount: Int
    )

    /** 时间轴范围（epoch millis），用于把时间映射成纵向位置 */
    data class TimeRange(val start: Long, val end: Long) {
        val durationMillis: Long get() = (end - start).coerceAtLeast(1)
    }

    /**
     * @param events 某一天的全部事件（顺序无所谓）
     */
    fun layout(events: List<ScheduleEvent>): List<Placed> {
        if (events.isEmpty()) return emptyList()

        // 同课名 + 同起止时间 = 同一节课的多个平行班，合并成一块
        val merged = events
            .groupBy { Triple(it.title, it.startTime, it.endTime) }
            .values
            .map { list ->
                Block(
                    events = list.sortedBy { it.id },
                    startTime = list.first().startTime,
                    endTime = list.first().endTime
                )
            }
            .sortedWith(compareBy({ it.startTime }, { -it.endTime }))

        val columnEnds = ArrayList<Long>()
        val placed = merged.map { block ->
            val free = columnEnds.indexOfFirst { it <= block.startTime }
            val column = if (free == -1) {
                columnEnds.add(block.endTime)
                columnEnds.size - 1
            } else {
                columnEnds[free] = block.endTime
                free
            }
            Placed(block, column, 0)
        }

        return placed.map { p ->
            val overlaps = placed.count { q ->
                q !== p && q.block.startTime < p.block.endTime && q.block.endTime > p.block.startTime
            }
            p.copy(columnCount = overlaps + 1)
        }
    }

    /**
     * 时间轴范围：覆盖全部事件，向外取整到整点。
     *
     * 至少撑开 [minHours] 小时 —— 一天只有一节课时，让那块占满整屏
     * 既难看也没有信息量。
     */
    fun timeRange(events: List<ScheduleEvent>, minHours: Int = 8): TimeRange? {
        if (events.isEmpty()) return null
        val earliest = events.minOf { it.startTime }
        val latest = events.maxOf { it.endTime }

        val start = floorToHour(earliest)
        var end = ceilToHour(latest)
        val minSpan = minHours * 3_600_000L
        if (end - start < minSpan) {
            end = start + minSpan
        }
        return TimeRange(start, end)
    }

    private fun floorToHour(millis: Long): Long {
        val hour = 3_600_000L
        return (millis / hour) * hour
    }

    private fun ceilToHour(millis: Long): Long {
        val hour = 3_600_000L
        return ((millis + hour - 1) / hour) * hour
    }
}
