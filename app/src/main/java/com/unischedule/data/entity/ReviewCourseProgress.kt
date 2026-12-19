package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 某门课「学到哪儿了」——知识体系与出题边界。
 *
 * ## 为什么按课程名当主键
 *
 * 与 [ReviewExamDate] 同样的关联方式：课程名逐字关联。
 * 课表调整（换教材、课程改名）时，用户可以在进度页把旧课程的进度「继承」给新课，
 * 而不是重新从第 1 课时数起。
 *
 * ## 三个数字的含义
 *
 * - [learnedUnits]：已经学过的课时数（第 N 课时 = 序号 N）
 * - [totalUnits]：这门课一共多少课时（可为 0 = 未知，只影响显示）
 * - [offsetUnits]：「整体提前/延后」的课时数。
 *   老师临时把进度往前赶（或自己预习超前）时不必改题库，只要把这个值调大。
 *   有效边界 = learnedUnits + offsetUnits，可出题范围 = 边界 + 1（马上要学的）。
 */
@Entity(tableName = "review_course_progress")
data class ReviewCourseProgress(

    /** 课程名，与课表 / 题库里的 course 逐字一致 */
    @PrimaryKey
    @ColumnInfo(name = "course")
    val course: String,

    @ColumnInfo(name = "learned_units")
    val learnedUnits: Int = 0,

    @ColumnInfo(name = "total_units")
    val totalUnits: Int = 0,

    /** 正数 = 整体提前（多放进来几课时），负数 = 延后 */
    @ColumnInfo(name = "offset_units")
    val offsetUnits: Int = 0,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    /** 有效已学边界 */
    val effectiveLearned: Int get() = (learnedUnits + offsetUnits).coerceAtLeast(0)
}
