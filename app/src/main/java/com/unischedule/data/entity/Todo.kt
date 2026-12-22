package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 待办事项（作业、考试、阅读等）。
 *
 * ## 为什么 reminderMode 存字符串
 *
 * Room 直接存枚举需要额外的 TypeConverter；而这里只有三个取值，
 * 字符串可读性更好（数据库里一眼看懂），改枚举名时也有 `fromName` 兜底。
 */
@Entity(
    tableName = "todo",
    indices = [
        Index(value = ["done"]),
        Index(value = ["due_at"]),
        Index(value = ["category"])
    ]
)
data class Todo(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "title")
    val title: String,

    /** 分类名，见 [TodoCategory]。自定义分类也存这里 */
    @ColumnInfo(name = "category")
    val category: String = TodoCategory.HOMEWORK,

    /** 日程起始时刻（epoch millis）。只有「日程」分类才有值；在课表上画成时间段 */
    @ColumnInfo(name = "start_at")
    val startAt: Long? = null,

    /** 截止时刻（epoch millis）。日程分类时表示结束时刻；其它分类表示截止时间，在课表上画截止线 */
    @ColumnInfo(name = "due_at")
    val dueAt: Long? = null,

    /** 提醒方式，见 [TodoReminderMode] */
    @ColumnInfo(name = "reminder_mode")
    val reminderMode: String = TodoReminderMode.NONE.name,

    /** 自定义提醒时刻（仅 [TodoReminderMode.CUSTOM] 用） */
    @ColumnInfo(name = "custom_remind_at")
    val customRemindAt: Long? = null,

    /** 已安排的下一次空闲提醒时刻，供重排时比对（避免每次都重建闹钟） */
    @ColumnInfo(name = "scheduled_free_at")
    val scheduledFreeAt: Long? = null,

    @ColumnInfo(name = "done")
    val done: Boolean = false,

    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
) {
    val reminder: TodoReminderMode
        get() = TodoReminderMode.fromName(reminderMode)
}

/** 待办分类。颜色在 UI 层按名字取，存在这里会与主题脱节 */
object TodoCategory {
    const val HOMEWORK = "作业"
    const val EXAM = "考试"
    const val READING = "阅读"
    /** 日程：有起止时间，直接显示在课表上 */
    const val SCHEDULE = "日程"
    const val OTHER = "其它"

    val ALL = listOf(HOMEWORK, EXAM, READING, SCHEDULE, OTHER)
}

/** 待办的提醒方式 */
enum class TodoReminderMode {
    /** 自定义时间提醒 */
    CUSTOM,

    /** 空闲时间提醒：在没课的时间段里挑一个最近的时刻提醒 */
    FREE_TIME,

    /** 不提醒 */
    NONE;

    companion object {
        fun fromName(name: String?): TodoReminderMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NONE
    }
}
