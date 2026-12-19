package com.unischedule.review.stats

import java.time.LocalDate

/**
 * 统计用的「一条作答流水」（从实体映射来的纯数据）。
 */
data class AnswerLog(
    val questionId: String,
    val course: String,
    val isCorrect: Boolean,
    /** 本地日期（由 answered_at 的前 10 位解析） */
    val date: LocalDate
)

/**
 * 统计用的「一道题的当前状态」。
 * `lastCorrect` 为 null 表示「有调度记录但查不到流水」，按未掌握处理。
 */
data class QuestionState(
    val id: String,
    val course: String,
    val repetitions: Int,
    val lastCorrect: Boolean?
)

/** 近 N 天里某一天做了多少题（没做题的日子也会有一项，值为 0） */
data class DayCount(val date: LocalDate, val count: Int)

/** 某门课的正确率 */
data class CourseAccuracy(
    val course: String,
    val answered: Int,
    val correct: Int
) {
    /** 0..1；没做过题返回 0（UI 显示「—」） */
    val accuracy: Double get() = if (answered == 0) 0.0 else correct.toDouble() / answered
}

/** 某门课的掌握进度 */
data class CourseMastery(
    val course: String,
    val mastered: Int,
    val total: Int
) {
    /** 0..1 */
    val progress: Double get() = if (total == 0) 0.0 else mastered.toDouble() / total
}

/**
 * 成就提示位。
 *
 * 三个条件互相独立（可以同时成立），所以不是枚举而是三个布尔：
 * 「正确率 95% 且连续 8 天」既该显示「状态火热」，也该显示打卡徽章。
 */
data class StatsHints(
    /** 正确率 < 60% → 鼓励语 */
    val encourage: Boolean = false,
    /** 正确率 > 90% → 状态火热 */
    val onFire: Boolean = false,
    /** 连续打卡 ≥ 7 天 → 徽章 */
    val streakBadge: Boolean = false
) {
    val hasAny: Boolean get() = encourage || onFire || streakBadge
}

/**
 * 看板要的全部数字。
 */
data class ReviewStats(
    val totalAnswered: Int,
    val todayAnswered: Int,
    val streakDays: Int,
    /** 0..1 */
    val accuracy: Double,
    val perCourse: List<CourseAccuracy>,
    /** 已掌握题数：repetitions ≥ 3 且最近一次答对（且题目还在） */
    val mastered: Int,
    val totalQuestions: Int,
    val masteryByCourse: List<CourseMastery>,
    /** 最近 7 天（含今天），按日期升序 */
    val trend: List<DayCount>,
    val hints: StatsHints = StatsHints()
) {
    /** 掌握率 0..1 */
    val masteryRate: Double get() = if (totalQuestions == 0) 0.0 else mastered.toDouble() / totalQuestions
}

/**
 * 统计计算（纯函数，可 JVM 单测）。
 *
 * 口径（需求 6 + 8）：
 *  - 「总做题数 / 正确率」= **全部流水**，包括题目已被删除的历史记录
 *    （用户做过就是做过，删包不该让总题数变少）
 *  - 「已掌握题数」只算**题目还存在**的，且以最近一次作答的正误为准
 *  - 锁屏与 App 内作答共用同一张表，这里自然合并
 */
object ReviewStatsCalculator {

    const val TREND_DAYS = 7

    /** 正确率低于此值给鼓励语 */
    const val ACCURACY_LOW = 0.60

    /** 正确率高于此值给「状态火热」 */
    const val ACCURACY_HIGH = 0.90

    /** 连续打卡达到此天数给徽章 */
    const val STREAK_BADGE_DAYS = 7

    /** 「已掌握」要求的连续答对次数 */
    const val MASTERED_REPETITIONS = 3

    fun compute(
        logs: List<AnswerLog>,
        questions: List<QuestionState>,
        today: LocalDate,
        trendDays: Int = TREND_DAYS
    ): ReviewStats {
        val total = logs.size
        val correct = logs.count { it.isCorrect }
        val accuracy = if (total == 0) 0.0 else correct.toDouble() / total

        val byDay: Map<LocalDate, Int> = logs.groupingBy { it.date }.eachCount()

        val trend = (0 until trendDays).map { offset ->
            val date = today.minusDays((trendDays - 1 - offset).toLong())
            DayCount(date, byDay[date] ?: 0)
        }

        val perCourse = logs.groupBy { it.course }
            .map { (course, items) ->
                CourseAccuracy(
                    course = course,
                    answered = items.size,
                    correct = items.count { it.isCorrect }
                )
            }
            .sortedWith(compareByDescending<CourseAccuracy> { it.answered }.thenBy { it.course })

        // 已掌握：只统计题目还在的
        val masteredIds = questions
            .filter { it.repetitions >= MASTERED_REPETITIONS && it.lastCorrect == true }
            .map { it.id }
            .toSet()

        val masteryByCourse = questions.groupBy { it.course }
            .map { (course, items) ->
                CourseMastery(
                    course = course,
                    mastered = items.count { it.id in masteredIds },
                    total = items.size
                )
            }
            .sortedWith(compareByDescending<CourseMastery> { it.total }.thenBy { it.course })

        return ReviewStats(
            totalAnswered = total,
            todayAnswered = byDay[today] ?: 0,
            streakDays = streak(byDay.keys, today),
            accuracy = accuracy,
            perCourse = perCourse,
            mastered = masteredIds.size,
            totalQuestions = questions.size,
            masteryByCourse = masteryByCourse,
            trend = trend,
            hints = hints(accuracy, total, streak(byDay.keys, today))
        )
    }

    /**
     * 连续打卡天数。
     *
     * 「连续」的判定：从今天往前数；今天还没做题时**不立刻归零**，
     * 而是从昨天往前数 —— 否则用户早上打开 App 会看到「连续 0 天」，
     * 而他其实只是还没开始今天的学习。只要断了一整天（昨天也没做）才归零。
     */
    fun streak(answeredDays: Set<LocalDate>, today: LocalDate): Int {
        val anchor = when {
            today in answeredDays -> today
            today.minusDays(1) in answeredDays -> today.minusDays(1)
            else -> return 0
        }
        var days = 0
        var cursor = anchor
        while (cursor in answeredDays) {
            days++
            cursor = cursor.minusDays(1)
        }
        return days
    }

    fun hints(accuracy: Double, totalAnswered: Int, streakDays: Int): StatsHints =
        StatsHints(
            // 没做过题时不该出现「正确率太低」的鼓励语
            encourage = totalAnswered > 0 && accuracy < ACCURACY_LOW,
            onFire = totalAnswered > 0 && accuracy > ACCURACY_HIGH,
            streakBadge = streakDays >= STREAK_BADGE_DAYS
        )
}
