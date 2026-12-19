package com.unischedule.parser

import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.model.FieldRole

/**
 * 占位行过滤 —— 识别「这一格不是课，只是排课系统的占位」的行。
 *
 * ## 为什么需要它
 *
 * 样例数据里有一门叫「体育课」的课，出现在第 4-11 周的周三 7-8 节，
 * 地点、老师、院系、人数**全空**：
 *
 * ```
 * 行74  周4  周三  7-8  课程=体育课  地点=None  老师=None  院系=None  人数=None
 * ```
 *
 * 它的真实含义是「这两节课留给体育选课」，
 * 而真正选到的项目（大三-篮球 上、大三-网球 上…11 个选项）另有一组行。
 * 若把占位行也导进去，用户课表上会同时出现「体育课」和「大三-篮球 上」——
 * 后者是他真正要上的，前者是个幽灵。
 *
 * 更糟的是它还会污染冲突检测：占位行与 11 个真实选项同槽位，
 * 会形成一个 12 选项的巨簇，让用户以为要在 12 个里选。
 *
 * ## 判据为什么是这四个字段而非「地点+老师+院系」
 *
 * 样例第 484 行是一门口试形式的物理诊断学，**只有地点为空**——
 * 它是真实课程，必须保留。所以「缺地点」绝不能单独作为判据。
 *
 * 实测这 4 个字段（地点、任课老师、开课院系、人数）在 482 行里同时为空的
 * 恰好只有 8 行，全部是体育课占位行，零误伤。
 *
 * ## 为什么还要「同槽位有兄弟行」这个附加条件
 *
 * 万一某学校整张表这几列都没填（导出时没勾选），
 * 单靠字段判据会把整张表清空。加一条「同一天同一节次还有别的课」，
 * 意味着「这个位置上有真实课程」，才认定它是占位。
 * 样例数据实测这条附加条件不影响结果（8 行全部有兄弟行）。
 */
object PlaceholderFilter {

    /** 参与判定的字段。四者同时为空才可能是占位行 */
    private val PROBE_ROLES = listOf(
        FieldRole.LOCATION,
        FieldRole.TEACHER,
        FieldRole.DEPARTMENT,
        FieldRole.STUDENT_COUNT
    )

    /**
     * 一次解析过程中的占位行判定器。
     *
     * 因为附加条件需要知道「同槽位有没有别的行」，必须先扫一遍全表才能判定，
     * 所以做成有状态的对象，由 [UniversalCourseParser] 在解析前构造。
     */
    class Detector(
        private val mapping: ColumnMapping,
        private val rows: List<List<String?>>,
        private val dataStartRow: Int
    ) {
        /** 槽位 → 该槽位下的行号（不含占位行） */
        private val slotOccupancy = HashMap<SlotKey, MutableList<Int>>()

        /** 已被判定为占位的行号 */
        private val placeholders = HashSet<Int>()

        init {
            scan()
        }

        private fun scan() {
            val dateCol = mapping.columnOf(FieldRole.DATE)
            val dayCol = mapping.columnOf(FieldRole.DAY_OF_WEEK)
            val periodCol = mapping.columnOf(FieldRole.PERIOD)
            val nameCol = mapping.columnOf(FieldRole.COURSE_NAME)

            for (i in dataStartRow until rows.size) {
                val row = rows[i]
                if (row.all { it.isNullOrBlank() }) continue
                if (nameCol != null && row.getOrNull(nameCol).isNullOrBlank()) continue

                val key = SlotKey.from(row, dateCol, dayCol, periodCol)
                slotOccupancy.getOrPut(key) { mutableListOf() }.add(i)
            }

            // 先按字段判据圈出候选，再用兄弟行条件确认
            for (i in dataStartRow until rows.size) {
                val row = rows[i]
                if (!allProbeFieldsEmpty(row)) continue

                val key = SlotKey.from(
                    row,
                    mapping.columnOf(FieldRole.DATE),
                    mapping.columnOf(FieldRole.DAY_OF_WEEK),
                    mapping.columnOf(FieldRole.PERIOD)
                )
                val siblings = slotOccupancy[key].orEmpty().filter { it != i }
                if (siblings.any { sib -> !allProbeFieldsEmpty(rows[sib]) }) {
                    placeholders.add(i)
                }
            }
        }

        /** 四个探针字段是否全空 */
        private fun allProbeFieldsEmpty(row: List<String?>): Boolean =
            PROBE_ROLES.all { role ->
                val col = mapping.columnOf(role)
                col == null || row.getOrNull(col).isNullOrBlank()
            }

        /** @param rowIndex 0-based 的绝对行号 */
        fun isPlaceholder(rowIndex: Int): Boolean = rowIndex in placeholders

        fun count(): Int = placeholders.size
    }

    /**
     * 槽位键 —— 用于判断「同一时间位置」。
     *
     * 优先用 (日期, 节次)；没有日期列时退回 (星期, 节次)。
     *
     * 之所以带上节次而不是只用日期：兄弟行条件的用意是
     * 「这个时间位置上确实有别的真实课程」，判得越精确越安全。
     * 若只用日期，同一天任意一节有课就会让整天的可疑行都被判为占位，
     * 万一某学校真的整列没填，会误删一整天。
     *
     * 两者都没有时退化成同一个「未知槽位」—— 此时条件变为
     * 「表里有别的非占位行」，比不判要好，但会宽松一些。
     */
    private data class SlotKey(val a: String, val b: String) {
        companion object {
            fun from(
                row: List<String?>,
                dateCol: Int?,
                dayCol: Int?,
                periodCol: Int?
            ): SlotKey {
                val period = periodCol?.let { TimeParser.parsePeriod(row.getOrNull(it)) }
                val periodKey = period?.let { "${it.first}-${it.second}" }.orEmpty()

                val date = dateCol?.let { row.getOrNull(it)?.trim() }
                if (!date.isNullOrEmpty()) return SlotKey("D", "$date#$periodKey")

                val day = dayCol?.let { TimeParser.parseDayOfWeek(row.getOrNull(it)) }
                if (day != null || period != null) {
                    return SlotKey("W", "${day ?: 0}#$periodKey")
                }
                return SlotKey("?", "")
            }
        }
    }
}
