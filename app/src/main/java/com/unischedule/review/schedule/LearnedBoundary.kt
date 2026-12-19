package com.unischedule.review.schedule

/**
 * 知识体系边界：这题「学过 / 马上要学」吗？
 *
 * 纯函数，便于单测；真正的进度数据由 Repository 从
 * [com.unischedule.data.entity.ReviewCourseProgress] 读出来传进来。
 *
 * 规则（三条，按顺序）：
 *  1. 题没标课时序号 → 不限制（老题库必须照常出，否则用户以为导入失败）
 *  2. 该课程没设进度 → 不限制（还没配置就什么都不出，等于功能坏了）
 *  3. 否则：`lessonIndex ≤ 已学 + 提前量 + lookahead`
 */
object LearnedBoundary {

    /**
     * 往后多看几课时。
     *
     * 1 = 「马上要学的那一节」：能提前一天看到下一课时的题，
     * 又不至于把整学期没学的内容全推出来。调大就多放几节，调 0 就是纯复习。
     */
    const val LOOKAHEAD_UNITS = 1

    fun isEligible(
        lessonIndex: Int?,
        hasProgress: Boolean,
        effectiveLearned: Int,
        lookahead: Int = LOOKAHEAD_UNITS
    ): Boolean {
        if (lessonIndex == null) return true
        if (!hasProgress) return true
        // 先夹住「有效已学」（整体延后到负数时按 0 算），再加「马上要学」的余量。
        // 顺序不能反：先加再夹会把 -4 夹成 0，导致连第 1 课时都出不来。
        val boundary = effectiveLearned.coerceAtLeast(0) + lookahead.coerceAtLeast(0)
        return lessonIndex <= boundary
    }
}
