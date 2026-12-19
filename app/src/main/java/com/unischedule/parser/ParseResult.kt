package com.unischedule.parser

import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.entity.ScheduleEvent
import java.time.LocalDate
import java.time.ZoneId

/**
 * 解析选项。
 *
 * 默认值刻意选成「最安全」的一侧：宁可多给用户一条警告，也不要静默丢数据。
 */
data class ParseOptions(

    /**
     * 学期第一周的周一。
     *
     * 只在**没有日期列**、靠「周次 + 星期」定位的网格课表里才用得到。
     * 扁平明细表（样例那种每行都有确切日期）完全不需要它。
     */
    val semesterStartDate: LocalDate? = null,

    /** 事件时区。跨时区旅行或系统时区变更后仍能正确还原 */
    val timeZone: ZoneId = ZoneId.systemDefault(),

    /**
     * 是否剔除占位行。默认开。
     * 判据见 [PlaceholderFilter] —— 规则较严，不会误删缺地点的真实课程。
     */
    val dropPlaceholderRows: Boolean = true,

    /** 是否做冲突检测。关掉可以让 Phase 3 的预览更快，但分组选择页会没有数据 */
    val detectConflicts: Boolean = true,

    /** 没有「起始时间」列时，用节次查这张表估算时间 */
    val periodTimeTable: PeriodTimeTable = PeriodTimeTable.DEFAULT,

    /** 一行的结束时间缺失时，默认上多少分钟 */
    val defaultDurationMinutes: Long = 45
)

/**
 * 解析结果。
 *
 * 除了事件本身，还带上 [warnings] 和 [stats] —— 导入向导要能把
 * 「第 87 行缺日期，已跳过」这类信息如实告诉用户。
 * 静默丢数据是课表类 App 最招骂的行为：用户直到期末才发现少了一门课。
 */
data class ParseResult(
    val events: List<ScheduleEvent>,

    /** 本次使用的列映射，Phase 3 会把它存进数据库供下次复用 */
    val mapping: ColumnMapping,

    /** 实际解析的工作表名 */
    val sheetName: String,

    /** 识别到的表头原文，Phase 3 的映射确认页直接渲染它 */
    val headers: List<String>,

    val stats: ParseStats,
    val warnings: List<ParseWarning>,

    /** 检测到的冲突簇，Phase 3 的「选分组」页用 */
    val clusters: List<ConflictCluster>,

    /**
     * 数据区的前几行**原始**单元格，供 Phase 3 的映射确认页展示样值。
     *
     * 刻意存原始值而不是解析后的事件：用户要核对的是
     * 「这一列里到底写着什么」，拿解析结果当参照就成了循环论证 ——
     * 解析器把日期认错了，样值也跟着错，用户反而看不出问题。
     *
     * 带默认值且排在最后：这是展示用的附属信息，不该逼着
     * 已有的位置参数调用方（测试、预览构造）跟着改。
     */
    val sampleRows: List<List<String?>> = emptyList()
) {
    val isEmpty: Boolean get() = events.isEmpty()

    /** 是否能直接入库（没有任何阻断性问题） */
    val isImportable: Boolean get() = events.isNotEmpty()
}

data class ParseStats(
    /** 数据区总行数（不含表头） */
    val totalRows: Int = 0,
    /** 成功解析出的事件数 */
    val parsed: Int = 0,
    /** 因占位行被剔除的数量 */
    val placeholderRows: Int = 0,
    /** 因指纹重复被剔除的数量（含文件内重复与数据库中已存在） */
    val duplicateRows: Int = 0,
    /** 因缺关键字段被跳过的数量 */
    val invalidRows: Int = 0,
    /** 其中考试的数量 */
    val examCount: Int = 0,
    /** 不同课程名数量 */
    val courseCount: Int = 0,
    val minWeek: Int? = null,
    val maxWeek: Int? = null,
    val earliestStart: Long? = null,
    val latestEnd: Long? = null,
    /** 需要用户做选择的冲突簇数量 */
    val conflictCount: Int = 0
)

/**
 * 一条行级警告。
 *
 * [rowNumber] 是**文件里的真实行号**（1-based，含表头），
 * 这样用户能在 Excel 里直接定位过去核对。
 */
data class ParseWarning(
    val rowNumber: Int,
    val reason: String,
    val rawTitle: String? = null,
    /** 是否严重到该行无法导入 */
    val fatal: Boolean = false
)

/**
 * 一个冲突簇 —— 组需要用户二选一的平行选项。
 *
 * 例：病理学第5/6/7组、体育选课 11 选 1、PBL 专题 11 个组。
 */
data class ConflictCluster(
    val key: String,
    val options: List<ConflictOption>
) {
    val optionCount: Int get() = options.size
}

/**
 * 簇内的一个选项，供 Phase 3 的「选分组」页渲染单选项。
 *
 * 带上 [firstStart] 与 [location] 是为了让用户能分辨选项 ——
 * 光看「第5组」三个字，没人记得自己选的是哪个。
 */
data class ConflictOption(
    val optionId: String,
    val title: String,
    val groupTag: String?,
    /** 该选项在一学期里出现的次数，帮助用户判断是不是自己那门 */
    val eventCount: Int,
    val firstStart: Long,
    val location: String?,
    /** 该选项的教师，样例里同一门课不同组的老师常常不同 */
    val teacher: String?
)
