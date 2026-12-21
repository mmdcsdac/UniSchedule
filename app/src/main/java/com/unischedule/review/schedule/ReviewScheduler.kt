package com.unischedule.review.schedule

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * 出题时需要的外部上下文（全部由调用方查好传进来）。
 *
 * 之所以不直接读数据库，是为了让调度算法能在 JVM 单测里把「今天有课 / 明天有课 /
 * 三天后考试」这些条件精确构造出来 —— 权重算错是这类功能最隐蔽的 bug：
 * 不报错，只是永远优先出同一门课。
 */
data class ScheduleContext(
    val today: LocalDate,
    /** 今天有课的课程名（取自课程表 schedule_event.title） */
    val todayCourses: Set<String> = emptySet(),
    /** 明天有课的课程名 */
    val tomorrowCourses: Set<String> = emptySet(),
    /** 课程名 → 考试日期 */
    val examDates: Map<String, LocalDate> = emptyMap(),
    /**
     * 考试加权曲线（可在设置里调）。
     * 默认值就是「≤3 天 3.0 / 4–7 天 2.5 / 8–14 天 2.0」。
     */
    val examWeights: ExamWeights = ExamWeights()
)

/** 调度输入的题目摘要（与实体解耦，纯数据） */
data class ScheduleCandidate(
    val id: String,
    val course: String,
    /** 下次复习日期；null 视为「今天到期」 */
    val nextReviewAt: LocalDate?,
    val difficulty: Int = 1,
    /**
     * 知识体系：第几课时（可选）。
     * 复习时用来「按课时铺开」，预习时用来取「紧接着的那一节」。
     */
    val lessonIndex: Int? = null,
    /**
     * 是不是知识卡（简答）。
     *
     * 只用于排序：**选择题全部排在知识卡之前** —— 用户想要的节奏是
     * 「今天的选择题做完，再来看简答」，而不是两种题型在序列里穿插。
     */
    val isCard: Boolean = false
)

/** 带打分的候选，便于调试面板 / 单测断言各因子 */
data class ScoredCandidate(
    val candidate: ScheduleCandidate,
    val baseScore: Double,
    val courseWeight: Double,
    val examWeight: Double
) {
    val finalScore: Double get() = baseScore * courseWeight * examWeight
}

/**
 * 三重加权出题（需求 4）。
 *
 * ```
 * base_score   = 今天 ≥ next_review_at ? (今天 - next_review_at)天 + 1 : 0.1
 * course_weight = 今天有课 2.0 / 明天有课 1.5 / 否则 1.0
 * exam_weight   = 剩余 ≤3 天 3.0 / 4–7 天 2.5 / 8–14 天 2.0 / 其它 1.0
 * final_score  = 三者相乘
 * ```
 *
 * ## 两处刻意的取舍
 *
 * 1. **考试日期已过 → ×0.1**（不是「≤3 天」分支的 ×3.0，也不是中性 1.0）。
 *    字面规则里负天数也属于「≤3」，会让考完的课永久翻三倍，
 *    实际表现是「怎么老是出这门」。而给中性的 1.0 又只是「不优先」——
 *    考完的课本来就该往后放，所以压到比无考试（1.0）更低的 0.1。
 *    常量 [PAST_EXAM_WEIGHT] 单独提出来，想调只改这一行。
 *
 * 2. **同分排序**：final_score 相同（新导入的题全是 1.0）时按
 *    「难度高 → id 字典序」排，保证每次开练顺序稳定、可复现；
 *    若用随机打散，同一份题每次抽到的 20 题都不一样，用户会觉得统计没规律。
 */
object ReviewScheduler {

    /** 今天有课的加权 */
    const val WEIGHT_COURSE_TODAY = 2.0

    /** 明天有课的加权 */
    const val WEIGHT_COURSE_TOMORROW = 1.5

    /** 无课加权 */
    const val WEIGHT_COURSE_NONE = 1.0

    /** 考试剩余 ≤3 天 */
    const val WEIGHT_EXAM_URGENT = 3.0

    /** 4–7 天 */
    const val WEIGHT_EXAM_NEAR = 2.5

    /** 8–14 天：考前两周就开始明显加权，而不是等到最后一周 */
    const val WEIGHT_EXAM_SOON = 2.0

    /** 无考试日期 */
    const val WEIGHT_EXAM_NONE = 1.0

    /**
     * 考试已过时的加权（见类注释的取舍 1）。
     * 0.1 = 比无考试更低：考完的课往后排，但**不是 0**（仍会偶尔出现，避免整门课消失）。
     */
    const val PAST_EXAM_WEIGHT = 0.1

    /** 未到期题目的基础分 */
    const val BASE_NOT_DUE = 0.1

    /** 到期一天加多少 */
    const val BASE_DUE_GAIN = 1.0

    /**
     * C：答错过的题额外加的基础分。
     *
     * 2.0 ≈ 多放两天，够压过「今天到期」的同类题；
     * 又不会压过「今天有课（×2.0）」这种强信号，避免错题永远霸屏。
     */
    const val WRONG_BOOST = 2.0

    // ==================== 各因子 ====================

    fun baseScore(nextReviewAt: LocalDate?, today: LocalDate): Double {
        if (nextReviewAt == null) return BASE_DUE_GAIN // 没有调度记录的题视作今天到期
        val days = ChronoUnit.DAYS.between(nextReviewAt, today)
        return if (days >= 0) days.toDouble() + BASE_DUE_GAIN else BASE_NOT_DUE
    }

    fun courseWeight(course: String, context: ScheduleContext): Double = when {
        course in context.todayCourses -> WEIGHT_COURSE_TODAY
        course in context.tomorrowCourses -> WEIGHT_COURSE_TOMORROW
        else -> WEIGHT_COURSE_NONE
    }

    fun examWeight(course: String, context: ScheduleContext): Double {
        val examDate = context.examDates[course] ?: return context.examWeights.none
        // 负数 = 已经考完，走曲线的 past 档
        val daysLeft = ChronoUnit.DAYS.between(context.today, examDate)
        return context.examWeights.weightFor(daysLeft)
    }

    fun score(candidate: ScheduleCandidate, context: ScheduleContext): ScoredCandidate =
        ScoredCandidate(
            candidate = candidate,
            baseScore = baseScore(candidate.nextReviewAt, context.today),
            courseWeight = courseWeight(candidate.course, context),
            examWeight = examWeight(candidate.course, context)
        )

    // ==================== 排序 ====================

    /**
     * 按 final_score 降序取前 [limit] 题。
     *
     * 全部候选都参与（需求：待出题池为所有题目，未到期的只是基础分低到 0.1），
     * 这样哪怕今天没有到期题，用户点「开始练习」也能练到东西。
     *
     * @param recentIds 最近展示过的题，**按时间倒序**（最新在前）。
     *
     * 轮转规则分三级 —— 光「排除」不够：题库很小（比如只有 2 道到期题）时，
     * 排除列表两下就被占满，随后每次都回退到同一道，用户看到的还是「老是这题」：
     *  1. 没看过的最新题池（`recentIds` 全排除）
     *  2. 池空了 → 只避开**最近的一道**（`recentIds.first()`），其余按分数排
     *  3. 还是空（只有一道题）→ 只能用全部候选
     */
    fun rank(
        candidates: List<ScheduleCandidate>,
        context: ScheduleContext,
        limit: Int,
        recentIds: List<String> = emptyList(),
        /**
         * 轮转种子。
         *
         * 同分时的排序不再按 id 固定，而是按 `hash(id + seed)` 打散 ——
         * 每次开始练习（换一个 seed）题序都会变，不需要靠「记住出过哪些」来制造变化。
         * 同一套练习内 seed 不变，所以顺序稳定、可复现。
         */
        seed: Long = 0L,
        /**
         * C：错题回炉。这些题（最近答错的）基础分 +[WRONG_BOOST]，
         * 所以在锁屏和日常练习里都会优先再出现，直到答对。
         */
        priorityIds: Set<String> = emptySet()
    ): List<ScoredCandidate> {
        if (limit <= 0) return emptyList()

        val unseen = if (recentIds.isEmpty()) {
            candidates
        } else {
            candidates.filter { it.id !in recentIds }
        }
        val pool = when {
            unseen.isNotEmpty() -> unseen
            // 只剩「刚看过的那一道」→ 换成除了它以外的（两道题就能真正交替）
            recentIds.isNotEmpty() && candidates.count { it.id != recentIds.first() } > 0 ->
                candidates.filter { it.id != recentIds.first() }
            else -> candidates
        }

        val scored = pool.map { candidate ->
            val base = score(candidate, context)
            // 错题回炉：答错过的题加一点基础分，保证它排在同类前面
            if (candidate.id in priorityIds) {
                base.copy(baseScore = base.baseScore + WRONG_BOOST)
            } else {
                base
            }
        }
        // 第一关键字是题型：选择题在前、知识卡（简答）在后。
        // 用户要的节奏是「先做完今天的选择题，再来看简答」，而不是两种题型穿插。
        return scored.sortedWith(rankingComparator(seed)).take(limit)
    }

    /**
     * 排序：题型 → 分数 → 难度 → 随机（由 seed 决定）。
     *
     * 最后一级以前是 id 字典序，导致「同样的分数永远同样的顺序」，
     * 835 道同分题每次都是同一批；换成 seed 散列后，每次练习自然轮转。
     */
    fun rankingComparator(seed: Long): Comparator<ScoredCandidate> =
        Comparator { a, b ->
            val byType = (if (a.candidate.isCard) 1 else 0) - (if (b.candidate.isCard) 1 else 0)
            if (byType != 0) return@Comparator byType

            val byScore = b.finalScore.compareTo(a.finalScore)
            if (byScore != 0) return@Comparator byScore

            val byDifficulty = b.candidate.difficulty - a.candidate.difficulty
            if (byDifficulty != 0) return@Comparator byDifficulty

            tieKey(a.candidate.id, seed).compareTo(tieKey(b.candidate.id, seed))
        }

    /**
     * 同分打散用的键：与 seed 绑定的稳定哈希。
     *
     * 注意 seed 必须放在**前面**：FNV-1a 对末尾字节的改动只影响低位，
     * 把 seed 放末尾会让 1 和 2 生成几乎相同的顺序（试过，确实一模一样）。
     */
    private fun tieKey(id: String, seed: Long): Long =
        OptionShuffler.stableSeed("$seed:$id")

    /** 只要一题（锁屏路径用）。[recentIds] 同上，用于轮转时避开刚出现的题 */
    fun topOne(
        candidates: List<ScheduleCandidate>,
        context: ScheduleContext,
        recentIds: List<String> = emptyList()
    ): ScoredCandidate? =
        rank(candidates, context, 1, recentIds).firstOrNull()

    // ==================== 配比（别让今天有课全包） ====================

    /** 今天有课的题最多占多少（其余留给预习与复习） */
    const val SHARE_TODAY = 0.6

    /** 明天有课（预习）的题占多少 */
    const val SHARE_TOMORROW = 0.2

    /** 其它课程（复习）占多少 */
    const val SHARE_OTHER = 0.2

    /**
     * 按「今天 / 明天 / 其它」配比抽取，而不是让今天的课把 N 题全占了。
     *
     * 为什么需要：`course_weight` 只是 ×2.0，只要今天的课有足够多的到期题，
     * 排序就会把它们全排在前面 —— 一次 5 题全是今天的课，预习（明天要上的）
     * 和复习（前几天学的）一点机会都没有。
     *
     * 规则：
     *  1. 配额 60% / 20% / 20%（最大余数法分配，尽量精确）；
     *  2. 只要池子里有货、且 limit ≥ 3，每类**至少 1 题**；
     *  3. 按配额**交错**输出（不是先塞满今天再给其它），前三题天然是一天一类，
     *     后面按比例铺开；分数高的仍然在前（今天的题先出现）。
     */
    fun mixByCourse(
        ranked: List<ScoredCandidate>,
        context: ScheduleContext,
        limit: Int,
        shareToday: Double = SHARE_TODAY,
        shareTomorrow: Double = SHARE_TOMORROW,
        shareOther: Double = SHARE_OTHER
    ): List<ScoredCandidate> {
        if (ranked.isEmpty() || limit <= 0) return emptyList()
        if (ranked.size <= limit) return ranked

        val groups = listOf(
            ranked.filter { it.candidate.course in context.todayCourses },
            ranked.filter {
                it.candidate.course !in context.todayCourses &&
                    it.candidate.course in context.tomorrowCourses
            },
            ranked.filter {
                it.candidate.course !in context.todayCourses &&
                    it.candidate.course !in context.tomorrowCourses
            }
        )
        val weights = doubleArrayOf(shareToday, shareTomorrow, shareOther)

        // 体系化：
        //  - 预习：取「紧接着的那一节」（课时序号小的优先）
        //  - 复习：先按课程铺开（每门课至少轮到一次），课程内再按课时铺开
        // 不这么做的话，「其它」这一档只有 4 个名额、却有几百道题竞争，
        // 某门课（比如即将考试的医学统计学）可能整场都不出现。
        val orderedGroups = listOf(
            spreadByCourse(groups[0]),
            spreadByCourse(
                groups[1].sortedWith(
                    compareBy({ it.candidate.lessonIndex ?: Int.MAX_VALUE })
                )
            ),
            spreadByCourse(spreadByLesson(groups[2]))
        )

        // ---- 配额：按权重用最大余数法分配，再保证「有货的类至少 1 题」 ----
        val quota = IntArray(3)
        val available = (0..2).filter { orderedGroups[it].isNotEmpty() }
        if (available.isNotEmpty()) {
            val totalWeight = available.sumOf { weights[it] }
            val exact = DoubleArray(3)
            available.forEach { exact[it] = limit * weights[it] / totalWeight }
            var base = IntArray(3) { exact[it].toInt() }
            var rest = limit - base.sum()
            (0..2).sortedByDescending { exact[it] - base[it] }.forEach { i ->
                if (rest > 0 && orderedGroups[i].isNotEmpty()) {
                    base[i]++
                    rest--
                }
            }
            // 小份量（如 3 题）时防止某一类被算成 0：从配额最多的类匀 1 个过来
            if (limit >= 3) {
                available.forEach { i ->
                    if (base[i] == 0) {
                        val donor = available
                            .filter { base[it] > 1 }
                            .maxByOrNull { base[it] }
                        if (donor != null) {
                            base[donor]--
                            base[i]++
                        }
                    }
                }
            }
            for (i in 0..2) quota[i] = base[i]
        }
        // 超出池子容量的配额要吐出来，再补给还有货的类
        for (i in 0..2) if (quota[i] > orderedGroups[i].size) quota[i] = orderedGroups[i].size
        var overflow = limit - quota.sum()
        var guard = 0
        while (overflow > 0 && guard++ < 10) {
            var progressed = false
            for (i in 0..2) {
                if (overflow <= 0) break
                if (quota[i] < orderedGroups[i].size) {
                    quota[i]++
                    overflow--
                    progressed = true
                }
            }
            if (!progressed) break
        }

        // ---- 按配额交错取题 ----
        val taken = IntArray(3)
        val totalQuota = quota.sum()
        val result = ArrayList<ScoredCandidate>(minOf(limit, totalQuota))
        while (result.size < limit && result.size < totalQuota) {
            var best = -1
            var bestGap = Double.NEGATIVE_INFINITY
            for (i in 0..2) {
                if (taken[i] >= quota[i] || taken[i] >= orderedGroups[i].size) continue
                // 目标累计数 vs 已取数，缺口最大者先取 → 自然交错
                val target = (result.size + 1).toDouble() * quota[i] / totalQuota
                val gap = target - taken[i]
                if (gap > bestGap) {
                    bestGap = gap
                    best = i
                }
            }
            if (best < 0) break
            result += orderedGroups[best][taken[best]++]
        }

        // 池子凑不满 limit 时，用剩下没被选中的题按原排名补齐
        if (result.size < limit) {
            val pickedIds = result.map { it.candidate.id }.toHashSet()
            for (c in ranked) {
                if (result.size >= limit) break
                if (pickedIds.add(c.candidate.id)) result += c
            }
        }
        return result
    }

    /**
     * 给知识卡（简答题）留席位，避免题库里明明有卡却一道都出不来。
     *
     * 根因：[rankingComparator] 把卡排在选择题之后，[mixByCourse] 之后只取前 limit 题。
     * 当选择题数量 ≥ limit 时，卡永远落在被截断的尾部 —— 用户会以为「简答题出题方式有误」。
     * 这里用排名靠后的卡替换掉末尾的选择题，保持「先选择、后简答」的节奏。
     *
     * 池子里没有卡时原样返回，不强行改变题量。
     */
    fun reserveCardSlots(
        ranked: List<ScoredCandidate>,
        limit: Int,
        minCards: Int = 1
    ): List<ScoredCandidate> {
        if (limit <= 0 || ranked.isEmpty() || minCards <= 0) return ranked.take(limit)
        val head = ranked.take(limit)
        val have = head.count { it.candidate.isCard }
        if (have >= minCards) return head

        val spare = ranked.drop(limit).filter { it.candidate.isCard }
        if (spare.isEmpty()) return head

        val result = head.toMutableList()
        // 从末尾往前替换末尾的选择题，卡留在末尾，不打乱前面的作答节奏
        val nonCardFromEnd = result.indices.filter { !result[it].candidate.isCard }.asReversed()
        spare.take(minCards - have).forEachIndexed { i, card ->
            if (i < nonCardFromEnd.size) result[nonCardFromEnd[i]] = card
        }
        return result
    }

    /**
     * 按课程铺开：轮流从每门课取一道。
     *
     * 目的是**覆盖**：一次练习里每门有货的课至少轮到一次，
     * 而不是被某一门（题目多、分数高）全部占满。
     * 传入列表本身应已按「分数/课时」排好，课程内的顺序沿用。
     */
    private fun spreadByCourse(items: List<ScoredCandidate>): List<ScoredCandidate> {
        if (items.size <= 1) return items

        val byCourse = LinkedHashMap<String, MutableList<ScoredCandidate>>()
        items.forEach { item ->
            byCourse.getOrPut(item.candidate.course) { mutableListOf() }.add(item)
        }
        if (byCourse.size <= 1) return items

        val keys = byCourse.keys.toList()
        val result = ArrayList<ScoredCandidate>(items.size)
        var round = 0
        while (result.size < items.size) {
            var added = false
            for (key in keys) {
                val bucket = byCourse.getValue(key)
                if (round < bucket.size) {
                    result += bucket[round]
                    added = true
                }
            }
            if (!added) break
            round++
        }
        return result
    }

    /**
     * 复习题「按课时铺开」：同一课时的题不要扎堆，轮流从各课时里取。
     *
     * 这样一次练习会覆盖「第 3 课时、第 7 课时、第 12 课时……」而不是
     * 同一个知识点的五六道题连着上，符合「体系化复习」的预期。
     * 没标 `lessonIndex` 的题归到同一桶，顺序不变。
     */
    private fun spreadByLesson(items: List<ScoredCandidate>): List<ScoredCandidate> {
        if (items.size <= 1) return items

        val buckets = LinkedHashMap<Int?, MutableList<ScoredCandidate>>()
        items.forEach { item ->
            buckets.getOrPut(item.candidate.lessonIndex) { mutableListOf() }.add(item)
        }
        if (buckets.size <= 1) return items

        val keys = buckets.keys.toList()
        val result = ArrayList<ScoredCandidate>(items.size)
        var round = 0
        while (result.size < items.size) {
            var added = false
            for (key in keys) {
                val bucket = buckets.getValue(key)
                if (round < bucket.size) {
                    result += bucket[round]
                    added = true
                }
            }
            if (!added) break
            round++
        }
        return result
    }
}
