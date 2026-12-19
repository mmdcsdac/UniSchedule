package com.unischedule.data.model

/**
 * 事件类型。
 *
 * 来源：样例课表的「授课方式」列。值为 `考试` 的行会被标成 [EXAM]，
 * Phase 4 用红色角标区分，Phase 6 的闹铃提前量也更大（考试不能迟到）。
 *
 * 注意这里只枚举「我们代码里要分支处理」的类型。
 * 其余学校特有字段（课程类别、语种、开课院系…）一律存原始字符串，
 * 这样才能做到「解析器与具体学校解耦」。
 */
enum class EventType {
    /** 普通上课 */
    NORMAL,

    /** 考试（授课方式=考试） */
    EXAM,

    /** 其它（预留：讲座、实习、调课等） */
    OTHER;

    companion object {
        /**
         * 从「授课方式」原文推断事件类型。
         * 用 contains 而非 equals，兼容「考试(闭卷)」这类写法。
         */
        fun fromTeachingMode(raw: String?): EventType {
            val v = raw?.trim().orEmpty()
            return when {
                v.isEmpty() -> NORMAL
                v.contains("考试") || v.contains("考核") -> EXAM
                else -> NORMAL
            }
        }
    }
}
