package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一次导入操作的记录。
 *
 * 为什么 Phase 1 就要有这张表：样例课表覆盖 20 周、482 条记录，
 * 用户几乎一定会「导入错了想撤销」或「教务处发了新版本想覆盖」。
 * 有了批次，这两件事分别是：
 *  - 撤销：`DELETE FROM schedule_event WHERE batch_id = ?`（外键 CASCADE）
 *  - 覆盖：删旧批次 + 插新批次，且不会误删用户手工添加或从系统日历导入的事件
 *
 * 若不建这张表，后期补加 `batch_id` 列就需要一次数据库迁移，成本更高。
 */
@Entity(tableName = "import_batch")
data class ImportBatch(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** 用户看到的文件名，如「26秋季课表--2024级麻醉学202401班(1).xlsx」 */
    @ColumnInfo(name = "source_name")
    val sourceName: String,

    /** 源文件 Uri 字符串（SAF），便于「重新导入」 */
    @ColumnInfo(name = "source_uri")
    val sourceUri: String? = null,

    /** 文件内容的 sha1，用于判断「这份文件已经导入过」 */
    @ColumnInfo(name = "content_hash")
    val contentHash: String? = null,

    /** 使用的列映射配置 ID */
    @ColumnInfo(name = "mapping_id")
    val mappingId: Long? = null,

    /** 源文件格式：XLSX / XLS / CSV / ICS / CALENDAR */
    @ColumnInfo(name = "format")
    val format: String,

    /** 解析出的总行数 */
    @ColumnInfo(name = "total_rows")
    val totalRows: Int = 0,

    /** 实际入库数（去重后） */
    @ColumnInfo(name = "imported_count")
    val importedCount: Int = 0,

    /** 因指纹重复被跳过的数量 */
    @ColumnInfo(name = "skipped_count")
    val skippedCount: Int = 0,

    /** 解析失败的行数 */
    @ColumnInfo(name = "failed_count")
    val failedCount: Int = 0,

    /** 识别出的学期名称，如「2026-2027年度第一学期基础医学院」 */
    @ColumnInfo(name = "semester_name")
    val semesterName: String? = null,

    /** 学期第一天（epoch millis），由事件最早日期推导 */
    @ColumnInfo(name = "semester_start")
    val semesterStart: Long? = null,

    /** 学期最后一天（epoch millis） */
    @ColumnInfo(name = "semester_end")
    val semesterEnd: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
