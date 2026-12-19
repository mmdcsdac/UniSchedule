package com.unischedule.review.schedule

import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * 一道题的 SM-2 调度状态。
 *
 * 与实体上的四个字段一一对应；做成独立 data class 是为了让算法能脱离 Room 单测，
 * 也让「更新前后」能在同一次事务里比较。
 */
data class Sm2State(
    val repetitions: Int = 0,
    val easeFactor: Double = 2.5,
    val intervalDays: Int = 0,
    val nextReviewAt: LocalDate
)

/**
 * SM-2 间隔重复（纯函数）。
 *
 * ## 规则（需求 5）
 *
 * - **正确**：repetitions++，interval 依次 1 天 → 6 天 → `interval × ease_factor`
 * - **错误**：repetitions 归零，interval = 1 天
 * - ease_factor 按 SM-2 公式调整，**下限 1.3**
 * - next_review_at = 今天 + interval_days
 *
 * ## 质量分 q 的取值
 *
 * SM-2 原公式 `EF' = EF + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))` 需要 0~5 的 q。
 * 本 App 的交互只有「对 / 错」两态，所以：
 *  - 答对 → q = 5（EF +0.1）
 *  - 答错 → q = 2（EF −0.32）
 *
 * 答错也调 EF 是有意为之：需求写「ease_factor 按 SM-2 公式调整」，
 * 只在对的时候加减 EF 会让难的题永远保持 2.5，间隔越滚越大、越背越痛苦。
 *
 * ## 多选部分正确
 *
 * 按**错误**处理（需求 5），但解析里会标注选对/漏选/多选，见
 * [com.unischedule.review.model.AnswerGrader]。
 */
object Sm2 {

    const val MIN_EASE_FACTOR = 1.3
    const val INITIAL_EASE_FACTOR = 2.5

    /** 答对时用的质量分 */
    const val QUALITY_CORRECT = 5

    /** 答错时用的质量分 */
    const val QUALITY_WRONG = 2

    /**
     * 答完一题后的新状态。
     *
     * @param state    答题前的状态
     * @param correct  是否完全答对
     * @param today    今天（本地日期）。测试里注入固定日期，避免依赖真实时钟
     */
    fun update(state: Sm2State, correct: Boolean, today: LocalDate): Sm2State {
        val quality = if (correct) QUALITY_CORRECT else QUALITY_WRONG
        val newEase = adjustEase(state.easeFactor, quality)

        return if (correct) {
            val newReps = state.repetitions + 1
            val newInterval = when (newReps) {
                1 -> 1
                2 -> 6
                // 第 3 次起：上一次的间隔 × 新的 EF。
                // 用新 EF 而不是旧 EF，是因为 SM-2 原文就是先调 EF 再算间隔；
                // 旧间隔可能为 0（手滑连对），coerceAtLeast(1) 兜住。
                else -> (state.intervalDays.coerceAtLeast(1) * newEase).roundToInt().coerceAtLeast(1)
            }
            Sm2State(
                repetitions = newReps,
                easeFactor = newEase,
                intervalDays = newInterval,
                nextReviewAt = today.plusDays(newInterval.toLong())
            )
        } else {
            // 答错：重新开始，明天再来
            Sm2State(
                repetitions = 0,
                easeFactor = newEase,
                intervalDays = 1,
                nextReviewAt = today.plusDays(1)
            )
        }
    }

    /** 纯 SM-2 公式，下限 1.3 */
    fun adjustEase(easeFactor: Double, quality: Int): Double {
        val delta = 0.1 - (5 - quality) * (0.08 + (5 - quality) * 0.02)
        return (easeFactor + delta).coerceAtLeast(MIN_EASE_FACTOR)
    }
}
