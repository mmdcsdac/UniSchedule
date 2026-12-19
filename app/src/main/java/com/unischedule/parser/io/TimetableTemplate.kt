package com.unischedule.parser.io

/**
 * 课表导入的**应有格式**模板。
 *
 * 为什么要内置：课程表只能由用户从教务系统 / 别人手里拿到文件再导入，
 * 而「什么样的表格能被认出来」此前只写在代码的别名表里，用户看不到。
 * 这里给一份最小可用的 CSV（Excel 里直接能打开、改完再导入），
 * 并在导入向导第一步展示规则 + 示例，支持复制与分享。
 *
 * 与 [com.unischedule.review.importer.PackTemplate] 同一个思路：
 * 模板文件由单元测试用**真实解析器**跑一遍，保证示例永远合法。
 */
object TimetableTemplate {

    const val FILE_NAME = "课表模板.csv"

    /**
     * 表头必须包含「课程名称」，以及**任意一种**时间表达：
     *  - 日期（推荐）→ 有确切日期，闹钟与日历导出才准
     *  - 或 星期 + 节次
     *  - 或 起止时间
     *
     * 其余列都是可选的，列名不必逐字相同 —— 导入向导会让你核对列映射。
     */
    val HEADERS = listOf(
        "日期", "星期", "节次", "课程名称", "任课老师", "上课地点", "分组名称"
    )

    /** 示例数据：日期与星期一一对应（2026-09-07 是周一） */
    val ROWS = listOf(
        listOf("2026-09-07", "星期一", "1-2节", "内科学", "张医生", "2号教学楼301", ""),
        listOf("2026-09-07", "星期一", "3-4节", "诊断学", "李医生", "形态楼2楼实验室", "第1组"),
        listOf("2026-09-08", "星期二", "5-6节", "病理学", "王医生", "基础医学院A101", "")
    )

    /** 完整 CSV（复制用）：UTF-8、首行表头 */
    val csv: String = buildString {
        appendLine(HEADERS.joinToString(","))
        ROWS.forEach { appendLine(it.joinToString(",")) }
    }

    /** 页面上展示的最小片段（表头 + 前两行），避免把整页撑长 */
    val preview: String = buildString {
        appendLine(HEADERS.joinToString(","))
        ROWS.take(2).forEach { appendLine(it.joinToString(",")) }
    }.trimEnd()
}
