package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 某门课的考试日期。
 *
 * 需求里这是独立表（不与课程表合并）：考试日期是「用户自己填的一次性信息」，
 * 而课程表是导入数据，两者生命周期不同 —— 重导课表不该把用户填的考试日期冲掉。
 *
 * 关联方式是**课程名称**（与 [ReviewQuestion.course] 逐字比较），
 * 所以课程表里改了课名，这里要用户重新填一次；这是需求指定的关联方式，
 * 不引入 id 映射表。
 */
@Entity(tableName = "review_exam_date")
data class ReviewExamDate(

    /** 课程名，与课程表 / 题库中的 course 一致 */
    @PrimaryKey
    @ColumnInfo(name = "course")
    val course: String,

    /** 考试日期，"yyyy-MM-dd" */
    @ColumnInfo(name = "exam_date")
    val examDate: String
)
