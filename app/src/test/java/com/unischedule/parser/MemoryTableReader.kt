package com.unischedule.parser

import com.unischedule.parser.io.TableReader

/**
 * 内存表格，测试用。
 *
 * 让格式相关的测试不必依赖真实文件 —— 可以精确构造
 * 「表头在第几行」「某列是空的」这类边界，而不是去凑一个 xlsx。
 */
class MemoryTableReader(
    private val rows: List<List<String?>>,
    override val currentSheet: String = "Sheet1"
) : TableReader {

    override val sheetNames: List<String> = listOf(currentSheet)
    override fun selectSheet(name: String): Boolean = name == currentSheet
    override val rowCount: Int get() = rows.size
    override val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0
    override fun row(index: Int): List<String?> = rows.getOrElse(index) { emptyList() }
    override fun head(n: Int): List<List<String?>> = rows.take(n)
    override fun close() {}

    companion object {
        /**
         * 用「表头 + 数据行」构造。
         *
         * @param titles 表头行（可多行，用于模拟表头前的标题行）
         * @param data   数据行，每行是字符串列表
         */
        fun of(titles: List<List<String>>, data: List<List<String>>): MemoryTableReader =
            MemoryTableReader(
                titles.map { it.map { c -> c.ifBlank { null } } } +
                    data.map { it.map { c -> c.ifBlank { null } } }
            )
    }
}

/**
 * 华中科技大学 hub.hust.edu.cn 的「日课表 / 周课表」格式。
 *
 * 与教务系统导出的 xlsx 是**同一个班的同一份数据**，但列结构不同：
 *
 * | | xlsx 样例 | hub.hust.edu.cn |
 * |---|---|---|
 * | 日期 | `2026年08月31日` | `2026-9-10`（不补零）|
 * | 节次 | `7-8` | `1-2节` |
 * | 起始时间 | `08:00-09:40` 区间 | `08:00` **只有开始** |
 * | 授课方式 | 授课方式 | 授课形式 |
 * | 分组名称/老师/人数 | 有 | 无 |
 * | 年级/序号 | 无 | 有 |
 *
 * 这些差异**全部靠 ColumnMapping 别名 + 多格式解析吸收**，
 * 解析器本体一行都不用改 —— 这正是「与具体学校解耦」的验收标准。
 */
object HubHustFormat {

    /** 日课表的真实表头（来自 hub.hust.edu.cn 页面）*/
    val HEADERS = listOf(
        "序号", "周次", "日期", "星期", "节次", "起始时间",
        "课程名称", "授课形式", "年级", "课堂名称", "上课地点"
    )

    /** 页面标题行，表头在第 2 行（0-based 的 1）*/
    val TITLE_ROWS = listOf(listOf("麻醉学202401班"))

    /** 用户贴出的真实两行 */
    val REAL_ROWS = listOf(
        listOf(
            "01", "第2周", "2026-9-10", "星期四", "1-2节", "08:00",
            "物理诊断学", "", "2024", "临床五年一大班,影像,麻醉", "2号教学楼3大"
        ),
        listOf(
            "02", "第2周", "2026-9-10", "星期四", "3-4节", "10:10",
            "全球健康", "", "2024", "影像,麻醉", "2号教学楼20小"
        )
    )

    fun reader(): MemoryTableReader =
        MemoryTableReader.of(TITLE_ROWS + listOf(HEADERS), REAL_ROWS)
}
