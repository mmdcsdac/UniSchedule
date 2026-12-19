package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.parser.PeriodTimeTable
import java.time.Instant
import java.time.ZoneId

/**
 * 一周事件的网格摆放算法。纯 Kotlin，不碰图形 API，单测直接断言。
 *
 * ## 合并规则
 *
 * 同一 (天, 节次区间, 课程名) 的事件合并成**一个块**。这是「分组全导入」的
 * 关键：PBL 11 个组同时上课，不合并会画出 11 个并排窄条，谁也读不出内容；
 * 合并后一个块 + 「×11」角标，详情弹窗里再逐个列出组。
 *
 * ## 列分配规则（经典贪心）
 *
 * 块按 (开始节, 结束节降序) 排序，逐个放进**第一个空闲列**（该列上一块
 * 的结束节 < 当前块的开始节）。摆放完毕后，每个块的列宽 = 1 / 与它
 * 重叠的块数。重叠只会发生在不同课程之间 —— 同课名已合并。
 */
object BlockLayout {

    /** 一个待摆放的块（已合并） */
    data class Block(
        val events: List<ScheduleEvent>,
        /** 0=周一 … 6=周日 */
        val dayIndex: Int,
        /** 0-based 节次（第 1 节 → 0） */
        val startSlot: Int,
        /** 0-based，含 */
        val endSlot: Int
    )

    /** 摆放完成后的块 */
    data class PlacedBlock(
        val block: Block,
        val columnIndex: Int,
        /** 与它重叠的块数（含自身），列宽 = 1/columnCount */
        val columnCount: Int
    )

    /**
     * @param events 一周内的事件
     * @param maxPeriod 网格最大节数（决定块下界钳制范围）
     * @param periodTable 缺节次时按这张作息表反查（用户可编辑的夏/冬令时表）
     */
    fun layout(
        events: List<ScheduleEvent>,
        maxPeriod: Int,
        zone: ZoneId,
        periodTable: PeriodTimeTable = PeriodTimeTable.DEFAULT
    ): List<PlacedBlock> {
        val merged = merge(events, zone, maxPeriod, periodTable)
        val result = ArrayList<PlacedBlock>()
        for (day in 0..6) {
            val dayBlocks = merged.filter { it.dayIndex == day }
                // 先开始的排前面；同开始节的，占得久的排前面（视觉上长块在左）
                .sortedWith(compareBy({ it.startSlot }, { -it.endSlot }))
            if (dayBlocks.isEmpty()) continue
            result += placeDay(dayBlocks)
        }
        return result
    }

    // ---------------- 合并 ----------------

    private fun merge(
        events: List<ScheduleEvent>,
        zone: ZoneId,
        maxPeriod: Int,
        periodTable: PeriodTimeTable
    ): List<Block> {
        val groups = LinkedHashMap<String, MutableList<ScheduleEvent>>()
        events.forEach { e ->
            val day = dayIndex(e, zone) ?: return@forEach
            val raw = slots(e, zone, periodTable) ?: return@forEach
            // 钳制到网格内：开始节超出网格直接丢弃，结束节截断
            if (raw.first > maxPeriod - 1) return@forEach
            val start = raw.first.coerceIn(0, maxPeriod - 1)
            val end = raw.second.coerceIn(start, maxPeriod - 1)
            val key = "$day|$start|$end|${e.title}"
            groups.getOrPut(key) { mutableListOf() }.add(e)
        }
        return groups.values.map { list ->
            val first = list.first()
            val raw = slots(first, zone, periodTable)!!
            Block(
                events = list.sortedBy { it.startTime },
                dayIndex = dayIndex(first, zone)!!,
                startSlot = raw.first.coerceIn(0, maxPeriod - 1),
                endSlot = raw.second.coerceIn(raw.first.coerceIn(0, maxPeriod - 1), maxPeriod - 1)
            )
        }
    }

    /** 星期：优先用实体上的 dayOfWeek，缺失时从绝对时间反推 */
    private fun dayIndex(event: ScheduleEvent, zone: ZoneId): Int? {
        val dow = event.dayOfWeek
        if (dow != null && dow in 1..7) return dow - 1
        return Instant.ofEpochMilli(event.startTime).atZone(zone)
            .dayOfWeek.value - 1 // 周一=0，恰好与 dayIndex 定义一致
    }

    /**
     * 事件的节次槽位。
     *
     * 优先用实体上的 periodStart/periodEnd；都没有时（极少数文件没有节次列）
     * 用默认作息表按时间反查 —— 网格展示可以降级，闹铃与日历用的绝对时间不受影响。
     */
    private fun slots(
        event: ScheduleEvent,
        zone: ZoneId,
        periodTable: PeriodTimeTable
    ): Pair<Int, Int>? {
        val ps = event.periodStart
        val pe = event.periodEnd
        if (ps != null && pe != null && ps in 1..MAX_PERIOD && pe in 1..MAX_PERIOD) {
            return (ps - 1) to (pe - 1)
        }
        val start = Instant.ofEpochMilli(event.startTime).atZone(zone).toLocalTime()
        val end = Instant.ofEpochMilli(event.endTime).atZone(zone).toLocalTime()
        val s = periodAt(start, periodTable) ?: return null
        val e = periodAt(end.minusMinutes(1), periodTable) ?: return null
        return s to e
    }

    private fun periodAt(time: java.time.LocalTime, periodTable: PeriodTimeTable): Int? =
        periodTable.slots.entries.firstOrNull { (_, r) ->
            !time.isBefore(r.first) && time.isBefore(r.second)
        }?.key?.minus(1)

    // ---------------- 摆放 ----------------

    private fun placeDay(sorted: List<Block>): List<PlacedBlock> {
        // 每列最后一个块的 endSlot。找不到可容纳的列就开新列
        val columnEnds = ArrayList<Int>()
        val placed = ArrayList<PlacedBlock>()

        sorted.forEach { b ->
            val col = columnEnds.indexOfFirst { it < b.startSlot }
            val index = if (col == -1) {
                columnEnds.add(b.endSlot)
                columnEnds.size - 1
            } else {
                columnEnds[col] = b.endSlot
                col
            }
            placed += PlacedBlock(b, index, 0)
        }

        // 列宽 = 1 / 重叠块数。只算直接重叠（教科书简化，视觉上足够整齐）
        placed.forEachIndexed { i, p ->
            val n = 1 + placed.count { q ->
                q !== p &&
                    q.block.startSlot <= p.block.endSlot &&
                    q.block.endSlot >= p.block.startSlot
            }
            placed[i] = p.copy(columnCount = n)
        }
        return placed
    }

    /** 与 PeriodTimeTable.DEFAULT 一致；节次超出这个范围的网格装不下 */
    const val MAX_PERIOD = 12
}
