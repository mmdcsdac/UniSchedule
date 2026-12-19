package com.unischedule.parser

import com.unischedule.data.entity.ColumnEntry
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.model.FieldRole
import com.unischedule.data.util.Fingerprint

/**
 * 表头行探测。
 *
 * 教务导出的表格极少把表头放在第一行：样例文件的前两行是
 * `2026-2027年度第一学期基础医学院` 和 `2024级麻醉学202401班(23人)` 两行大标题。
 *
 * 判据是「这一行看起来像表头吗」而非「这一行是第几行」——
 * 靠固定行号会在换一所学校时立刻失效。
 */
object HeaderDetector {

    /** 探测时最多向下看多少行。标题再长也不会超过这个数 */
    private const val MAX_SCAN_ROWS = 20

    /** 至少要有这么多个单元格非空，才算候选表头 */
    private const val MIN_FILLED_CELLS = 3

    /** 命中多少个别名才算「像表头」 */
    private const val MIN_ALIAS_HITS = 2

    /**
     * 全部已知别名，扁平化成一个集合，用于快速判断某行是否像表头。
     * 只用于**探测**，具体角色归属仍由 [ColumnMapper] 决定。
     */
    private val allAliases: Set<String> =
        ColumnMapping.defaultAliases.values.flatten().map { it.lowercase() }.toSet()

    /**
     * 找出表头行。
     *
     * 打分规则：
     *  - 命中内置别名 +3（最强的信号）
     *  - 该格是短文本（≤ 8 字）且非纯数字 +1（表头通常短，数据行是长文本）
     *  - 整行非空单元格多 +1
     *
     * 返回得分最高的行号（0-based）。一行都不像则返回 null，由上层报错。
     */
    fun detect(rows: List<List<String?>>): HeaderResult? {
        var best: HeaderResult? = null

        rows.take(MAX_SCAN_ROWS).forEachIndexed { index, row ->
            val cells = row.map { it?.trim().orEmpty() }
            val filled = cells.count { it.isNotEmpty() }
            if (filled < MIN_FILLED_CELLS) return@forEachIndexed

            var aliasHits = 0
            var shortTextCells = 0
            cells.forEach { c ->
                if (c.isEmpty()) return@forEach
                if (allAliases.contains(c.lowercase())) aliasHits++
                if (c.length <= 8 && c.toDoubleOrNull() == null) shortTextCells++
            }
            if (aliasHits < MIN_ALIAS_HITS) return@forEachIndexed

            val score = aliasHits * 3 + shortTextCells + (if (filled >= 5) 1 else 0)

            if (best == null || score > best!!.score) {
                best = HeaderResult(
                    rowIndex = index,
                    headers = cells,
                    aliasHits = aliasHits,
                    score = score
                )
            }
        }
        return best
    }

    /**
     * 从表头行推出数据起始行号。
     *
     * 表头下面常常还有一行「备注/说明」，或一整行空行，
     * 所以不能简单 +1 —— 往下找到第一个**看起来像数据**的行。
     * 判据宽松：只要非空单元格数达到表头的一半即可。
     */
    fun findDataStart(rows: List<List<String?>>, headerRowIndex: Int, headerWidth: Int): Int {
        var i = headerRowIndex + 1
        val threshold = maxOf(2, headerWidth / 2)
        while (i < rows.size) {
            val filled = rows[i].count { !it.isNullOrBlank() }
            if (filled >= threshold) return i
            i++
        }
        return headerRowIndex + 1
    }
}

data class HeaderResult(
    val rowIndex: Int,
    val headers: List<String>,
    val aliasHits: Int,
    val score: Int
)

/**
 * 列映射 —— 「解析器与具体学校解耦」的核心。
 *
 * 解析器不认识「上课地点」这四个字，只认识 [FieldRole.LOCATION]。
 * 本对象负责把任意学校的表头翻译成角色。
 *
 * ## 三级查找
 *
 * 1. [fromSaved]   表头指纹完全匹配 → 用户零操作
 * 2. [fromAliases] 内置别名模糊匹配 → 预填后给用户确认
 * 3. 都失败 → Phase 3 让用户手工指定
 */
object ColumnMapper {

    /** 网格课表探测时向下看多少行 */
    private const val MAX_GRID_SCAN_ROWS = 20

    /**
     * 用已保存的映射匹配。
     * 先按表头指纹（排序后哈希，列顺序变了也能认），
     * 指纹不中再按「课程名称列 + 日期列的表头原文」二次匹配。
     */
    fun fromSaved(saved: List<ColumnMapping>, headers: List<String>): ColumnMapping? {
        val fp = Fingerprint.headerFingerprint(headers)
        saved.firstOrNull { it.headerFingerprint == fp }?.let { return it }

        // 二次机会：表头被人加了一列（如「备注2」）指纹就变了，
        // 但课程名和日期两列的名字通常不变，用它们再试一次。
        val normalized = headers.map { it.trim() }
        return saved.firstOrNull { m ->
            val nameCol = m.columnOf(FieldRole.COURSE_NAME) ?: return@firstOrNull false
            val dateCol = m.columnOf(FieldRole.DATE) ?: return@firstOrNull false
            val savedName = m.entries.firstOrNull { it.role == FieldRole.COURSE_NAME }?.sourceHeader
            val savedDate = m.entries.firstOrNull { it.role == FieldRole.DATE }?.sourceHeader
            savedName != null && savedDate != null &&
                normalized.getOrNull(nameCol) == savedName &&
                normalized.getOrNull(dateCol) == savedDate
        }
    }

    /**
     * 用内置别名表猜一份映射。
     *
     * ## 关键：别名匹配要「一列只归一个角色」
     *
     * 样例表头里同时有「课程名称」和「课程代码」。
     * [FieldRole.COURSE_NAME] 的别名里既有「课程名称」也有「课程」，
     * 若不做占用标记，两个角色可能抢到同一列，或者「课程代码」被
     * COURSE_NAME 抢走（因为它也 `contains("课程")`）。
     *
     * 因此这里用**两轮匹配**：
     *  1. 先按别名顺序精确匹配（`defaultAliases` 里靠前的别名优先）
     *  2. 再对没匹配上的角色做一次宽松匹配，且跳过已被占用的列
     *
     * @return 猜出来的映射；连课程名都没猜出来时返回 null
     */
    fun fromAliases(headers: List<String>, sheetName: String? = null): ColumnMapping? {
        val normalized = headers.map { it.trim() }
        val taken = BooleanArray(normalized.size)
        val entries = mutableListOf<ColumnEntry>()

        // ---- 第一轮：按别名优先级精确匹配 ----
        // aliases 的顺序在这里生效：「课程名称」排在「课程」前面，
        // 所以「课程名称」列先被 COURSE_NAME 拿走，
        // 「课程代码」列不会因为也含「课程」而被抢。
        ColumnMapping.defaultAliases.forEach { (role, aliases) ->
            for (alias in aliases) {
                val idx = firstFree(normalized, taken) { h ->
                    h.equals(alias, ignoreCase = true)
                }
                if (idx >= 0) {
                    taken[idx] = true
                    entries += ColumnEntry(role, idx, normalized[idx])
                    return@forEach
                }
            }
        }

        // ---- 第二轮：宽松包含匹配，补齐第一轮没认出来的角色 ----
        ColumnMapping.defaultAliases.forEach { (role, aliases) ->
            if (entries.any { it.role == role }) return@forEach
            for (alias in aliases) {
                if (alias.length < 2) continue // 单字别名（如「周」）太容易误伤
                val idx = firstFree(normalized, taken) { h ->
                    h.contains(alias, ignoreCase = true)
                }
                if (idx >= 0) {
                    taken[idx] = true
                    entries += ColumnEntry(role, idx, normalized[idx])
                    return@forEach
                }
            }
        }

        if (entries.none { it.role == FieldRole.COURSE_NAME }) return null

        return ColumnMapping(
            name = sheetName?.takeIf { it.isNotBlank() }?.let { "自动识别：$it" } ?: "自动识别",
            headerFingerprint = Fingerprint.headerFingerprint(headers),
            headerRowIndex = 0,          // 由调用方填真实值
            dataStartRowIndex = 1,       // 同上
            entries = entries.sortedBy { it.columnIndex },
            layout = ColumnMapping.LAYOUT_FLAT,
            isBuiltin = false
        )
    }

    /**
     * 找第一个「未被占用且满足条件」的列索引。
     *
     * 不能用 `indexOfFirst { ... }` + `indexOf(h)`：表头里可能存在重名列
     * （如两个「备注」），用值反查索引会永远命中第一个，
     * 导致后一列永远无法被认领，甚至死循环。
     */
    private inline fun firstFree(
        headers: List<String>,
        taken: BooleanArray,
        predicate: (String) -> Boolean
    ): Int {
        for (i in headers.indices) {
            if (taken[i]) continue
            if (headers[i].isEmpty()) continue
            if (predicate(headers[i])) return i
        }
        return -1
    }

    /**
     * 判定这是不是一张**网格课表**（课程直接摆在星期 × 节次的格子里）。
     *
     * 判据：表头行里找不到「课程名称」列，但前几行里出现了星期名。
     * 网格课表的典型长相是：
     * ```
     *          周一      周二      周三
     * 1-2节   高数      英语      体育
     * 3-4节   物理      化学      高数
     * ```
     * 这种表没有「一行一节课」的结构，解析策略完全不同，
     * Phase 2 只负责识别出来并告诉用户「暂不支持，请用扁平表导出」。
     */
    fun looksLikeGrid(headers: List<String>, rows: List<List<String?>>): Boolean {
        val hasNameColumn = headers.any { h ->
            ColumnMapping.defaultAliases[FieldRole.COURSE_NAME]
                ?.any { alias -> h.trim().contains(alias, ignoreCase = true) } == true
        }
        if (hasNameColumn) return false

        // 找一行里出现 ≥2 个不同星期名
        return rows.take(MAX_GRID_SCAN_ROWS).any { row ->
            val days = row.mapNotNull { TimeParser.parseDayOfWeek(it) }.distinct()
            days.size >= 2
        }
    }
}
