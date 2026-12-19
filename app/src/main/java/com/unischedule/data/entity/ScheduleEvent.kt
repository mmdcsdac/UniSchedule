package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.unischedule.data.model.EventType

/**
 * 一次具体的课（或考试）。
 *
 * 「一次」是刻意的：样例课表第 4 行起每行都带明确日期，同一门课跨 20 周会产生
 * 多条记录（如病理学 93 条）。这样做的代价是行数多，好处是**每个事件都有确定的
 * 绝对时间**，Phase 5 日历导出和 Phase 6 闹铃可以直接用，无需再做 RRULE 展开。
 *
 * ## 时间字段为什么有两套
 *
 * [periodStart]/[periodEnd]（节次）和 [startTime]/[endTime]（真实时刻）**必须分开存**。
 * 样例数据分析显示「节次 → 时间」不是一一映射：
 *
 * ```
 * 节次 5-6 → 14:00-15:35 (26次)  或  14:30-16:05 (19次)
 * 节次 7-8 → 15:55-17:30 (142次) 或  16:25-18:00 (39次)
 * ```
 *
 * 连同一个学院内部都不一致。因此：
 *  - Phase 4 的课表网格用 [periodStart]/[periodEnd] 决定画在第几行
 *  - Phase 5/6 的日历与闹铃**只能**用 [startTime]/[endTime]
 *
 * 若图省事用节次推算时间，闹铃会在错误的时间叫醒用户，且不会报错——这是最危险的一类 bug。
 */
@Entity(
    tableName = "schedule_event",
    indices = [
        // 唯一索引 + OnConflictStrategy.IGNORE = 数据库层面的去重，无竞态
        Index(value = ["fingerprint"], unique = true),
        // Phase 4 按周/按天查询
        Index(value = ["start_time"]),
        Index(value = ["week_number"]),
        Index(value = ["day_of_week", "period_start"]),
        // 分组筛选面板按此聚合
        Index(value = ["conflict_cluster_key"]),
        Index(value = ["batch_id"])
    ],
    foreignKeys = [
        ForeignKey(
            entity = ImportBatch::class,
            parentColumns = ["id"],
            childColumns = ["batch_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ScheduleEvent(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    // ---------------- 去重 ----------------
    /**
     * sha1(title|startTime|location|groupTag)，见 [com.unischedule.data.util.Fingerprint]。
     * 唯一索引，重复导入同一文件不会产生重复记录。
     */
    @ColumnInfo(name = "fingerprint")
    val fingerprint: String,

    /**
     * 冲突簇键 —— 标识「一组需要用户二选一的平行选项」。
     *
     * 由 Phase 2 的 ConflictDetector 计算：先按「同一周次同一时刻共现」求连通分量，
     * 再对分量内全部 optionId 排序哈希（见 [com.unischedule.data.util.Fingerprint.conflictClusterKey]）。
     *
     * 为什么不能用 (星期,节次) 当槽位：真实数据显示「周一 7-8 节」跨周次依次是
     * 预防医学→物理诊断学→医学心理学→医学统计学，它们从不同时出现，
     * 是先后接替而非平行选项，按槽位判定会逼用户在 5 门都要上的课里选一个。
     *
     * 无冲突的事件此列为 null。
     */
    @ColumnInfo(name = "conflict_cluster_key")
    val conflictClusterKey: String? = null,

    /**
     * 冲突簇内的选项数（如病理学 3 组、体育课 11 选 1）。
     * 冗余存储，便于 Phase 3 的「选分组」页面直接展示，无需再聚合查询。
     */
    @ColumnInfo(name = "conflict_option_count")
    val conflictOptionCount: Int? = null,

    // ---------------- 课程主体 ----------------
    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "course_code")
    val courseCode: String? = null,

    /** 课程类别：理论 / 小课 / 实验 */
    @ColumnInfo(name = "course_category")
    val courseCategory: String? = null,

    /** 授课方式原文：线下 / 线上线下混合 / 考试 */
    @ColumnInfo(name = "teaching_mode")
    val teachingMode: String? = null,

    /** 由 teachingMode 推断，供代码分支使用 */
    @ColumnInfo(name = "event_type")
    val eventType: EventType = EventType.NORMAL,

    /** 教学内容 */
    @ColumnInfo(name = "content")
    val content: String? = null,

    // ---------------- 时间 ----------------
    /** 绝对开始时刻（epoch millis）。闹铃与日历导出的权威来源 */
    @ColumnInfo(name = "start_time")
    val startTime: Long,

    /** 绝对结束时刻（epoch millis） */
    @ColumnInfo(name = "end_time")
    val endTime: Long,

    /**
     * IANA 时区 ID，如 "Asia/Shanghai"。
     * 存下来是为了跨时区旅行或系统时区变更后仍能正确还原事件。
     */
    @ColumnInfo(name = "time_zone")
    val timeZone: String,

    /** 节次起，如「5-7」→ 5。用于课表网格纵向定位 */
    @ColumnInfo(name = "period_start")
    val periodStart: Int? = null,

    /** 节次止，如「5-7」→ 7 */
    @ColumnInfo(name = "period_end")
    val periodEnd: Int? = null,

    /** 教学周次，如 1..20 */
    @ColumnInfo(name = "week_number")
    val weekNumber: Int? = null,

    /** 星期，1=周一 … 7=周日（ISO-8601） */
    @ColumnInfo(name = "day_of_week")
    val dayOfWeek: Int? = null,

    // ---------------- 人员 ----------------
    @ColumnInfo(name = "teacher")
    val teacher: String? = null,

    @ColumnInfo(name = "teacher_title")
    val teacherTitle: String? = null,

    // ---------------- 地点 ----------------
    @ColumnInfo(name = "location")
    val location: String? = null,

    // ---------------- 分组 ----------------
    /** 分组名称，如「第6组」。参与指纹计算 */
    @ColumnInfo(name = "group_tag")
    val groupTag: String? = null,

    /** 分组总数 */
    @ColumnInfo(name = "group_count")
    val groupCount: Int? = null,

    /** 合班信息，如「临床五年一大班,影像,麻醉」 */
    @ColumnInfo(name = "class_group")
    val classGroup: String? = null,

    // ---------------- 其它元数据 ----------------
    @ColumnInfo(name = "credit_hours")
    val creditHours: Int? = null,

    @ColumnInfo(name = "language")
    val language: String? = null,

    @ColumnInfo(name = "department")
    val department: String? = null,

    @ColumnInfo(name = "class_name")
    val className: String? = null,

    @ColumnInfo(name = "student_count")
    val studentCount: Int? = null,

    @ColumnInfo(name = "remark")
    val remark: String? = null,

    // ---------------- 用户态 ----------------
    /**
     * 用户为这门课指定的颜色（ARGB）。null = 由 Phase 4 按课程名 hash 自动取色。
     * 这是「分组全导入 + 分色显示」方案的基础。
     */
    @ColumnInfo(name = "color_override")
    val colorOverride: Int? = null,

    /** 是否启用闹铃（Phase 6） */
    @ColumnInfo(name = "reminder_enabled")
    val reminderEnabled: Boolean = true,

    /** 提前多少分钟提醒（Phase 6）。考试默认更早 */
    @ColumnInfo(name = "reminder_minutes_before")
    val reminderMinutesBefore: Int = 15,

    /** 导出到系统日历后的事件 ID（Phase 5） */
    @ColumnInfo(name = "calendar_event_id")
    val calendarEventId: Long? = null,

    /** 系统日历侧的最后修改时间，用于增量同步冲突判定（Phase 5） */
    @ColumnInfo(name = "calendar_dirty_ts")
    val calendarDirtyTs: Long? = null,

    /** 属于哪一次导入。删除批次时级联删除 */
    @ColumnInfo(name = "batch_id")
    val batchId: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    /** 课表网格占用的行数（如 5-7 节占 3 行） */
    val periodSpan: Int
        get() = when {
            periodStart == null || periodEnd == null -> 1
            else -> (periodEnd - periodStart + 1).coerceAtLeast(1)
        }

    /** 时长（分钟） */
    val durationMinutes: Int
        get() = ((endTime - startTime) / 60_000L).toInt()
}
