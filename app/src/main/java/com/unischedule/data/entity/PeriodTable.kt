package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.unischedule.parser.PeriodTimeTable
import java.time.LocalTime

/**
 * 用户可编辑的作息时间表。
 *
 * 高校作息会随夏令时/冬令时（或学校统一调整）变化，比如夏季第一节
 * 08:00 开始、冬季 08:30。用户为每个时段建一张表、填上起止日期，
 * 系统按日期自动选「当前生效」的表。
 *
 * ## 存储形式
 *
 * [entriesText] 是「1=08:00-08:45;2=08:55-09:40;…」格式的自描述文本
 * （解析/格式化见 [PeriodTimeTable.parseEntries] / [PeriodTimeTable.formatEntries]）。
 * 不建子表：整表永远整体读写，JSON 在这里只会徒增解析层。
 */
@Entity(tableName = "period_table")
data class PeriodTable(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** 名称，如「夏季作息」「冬季作息」 */
    @ColumnInfo(name = "name")
    val name: String,

    /** 生效起始日期（epoch millis，含当天）。null = 不限 */
    @ColumnInfo(name = "effective_from")
    val effectiveFrom: Long? = null,

    /** 生效结束日期（epoch millis，含当天）。null = 不限 */
    @ColumnInfo(name = "effective_to")
    val effectiveTo: Long? = null,

    /** 节次表文本，见 [PeriodTimeTable.formatEntries] */
    @ColumnInfo(name = "entries_text")
    val entriesText: String,

    @ColumnInfo(name = "is_builtin")
    val isBuiltin: Boolean = false,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
) {

    /** 解析成节次 → 起止时间的映射 */
    fun entries(): Map<Int, Pair<LocalTime, LocalTime>> =
        PeriodTimeTable.parseEntries(entriesText)

    fun hasDateRange(): Boolean = effectiveFrom != null || effectiveTo != null
}

/** 一天结束（含当天）用的常量偏移 */
const val DAY_END_OFFSET_MILLIS = 24L * 3600 * 1000 - 1

/**
 * 解析「当前生效」的作息表。纯函数，可单测。
 *
 * 规则：
 * 1. 有日期范围的表：今天落在 [effectiveFrom, effectiveTo]（含两端全天）之内
 *    即生效，多张同时满足取范围最早建立的（先设者优先）
 * 2. 没有日期范围的表：作为常驻兜底，多张取最新
 * 3. 都没有 → null（调用方回退 DEFAULT）
 */
fun resolveActivePeriodTable(
    tables: List<PeriodTable>,
    atMillis: Long
): PeriodTable? {
    val inRange = tables
        .filter { it.hasDateRange() }
        .filter { t ->
            (t.effectiveFrom == null || atMillis >= t.effectiveFrom) &&
                (t.effectiveTo == null || atMillis <= t.effectiveTo + DAY_END_OFFSET_MILLIS)
        }
        .minByOrNull { it.createdAt }
    if (inRange != null) return inRange

    return tables
        .filter { !it.hasDateRange() }
        .maxByOrNull { it.createdAt }
}
