package com.unischedule.review.schedule

import java.time.temporal.ChronoUnit

/**
 * 考试加权曲线：**离考试还有多久 → 这门课的权重**。
 *
 * 默认曲线（可在设置里改任意一档）：
 *
 * | 剩余 | 权重 |
 * | --- | --- |
 * | ≤ 3 天 | 3.0 |
 * | 4–7 天 | 2.5 |
 * | 8–14 天 | 2.0 |
 * | > 14 天 / 没设考试 | 1.0 |
 * | 已考完 | 0.1 |
 *
 * 为什么要可调：不同人的复习节奏差别很大 ——
 * 有人考前两周才开始猛攻，有人一整个学期均匀推进。
 * 把它做成数据（而不是常量），设置页就能直接改。
 */
data class ExamWeights(
    /** ≤3 天 */
    val urgent: Double = DEFAULT_URGENT,
    /** 4–7 天 */
    val near: Double = DEFAULT_NEAR,
    /** 8–14 天 */
    val soon: Double = DEFAULT_SOON,
    /** 没有考试日期 */
    val none: Double = DEFAULT_NONE,
    /** 已经考完 */
    val past: Double = DEFAULT_PAST
) {

    init {
        require(urgent in RANGE && near in RANGE && soon in RANGE) {
            "考试权重必须在 $MIN..$MAX 之间"
        }
    }

    /** 按「距离考试还有几天」取权重；负数表示已考完 */
    fun weightFor(daysLeft: Long): Double = when {
        daysLeft < 0 -> past
        daysLeft <= URGENT_DAYS -> urgent
        daysLeft <= NEAR_DAYS -> near
        daysLeft <= SOON_DAYS -> soon
        else -> none
    }

    fun weightFor(today: java.time.LocalDate, examDate: java.time.LocalDate): Double =
        weightFor(ChronoUnit.DAYS.between(today, examDate))

    companion object {
        const val DEFAULT_URGENT = 3.0
        const val DEFAULT_NEAR = 2.5
        const val DEFAULT_SOON = 2.0
        const val DEFAULT_NONE = 1.0
        const val DEFAULT_PAST = 0.1

        const val URGENT_DAYS = 3L
        const val NEAR_DAYS = 7L
        const val SOON_DAYS = 14L

        const val MIN = 0.5
        const val MAX = 5.0
        const val STEP = 0.5

        val RANGE = MIN..MAX

        /** 把用户输入夹到合法区间，并按 0.5 对齐 */
        fun clamp(value: Double): Double {
            val snapped = Math.round(value / STEP) * STEP
            return snapped.coerceIn(MIN, MAX)
        }
    }
}
