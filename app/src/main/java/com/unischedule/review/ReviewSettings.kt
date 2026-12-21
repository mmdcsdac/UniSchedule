package com.unischedule.review

import android.content.Context
import com.unischedule.review.json.LiteJson
import com.unischedule.review.schedule.ExamWeights

/**
 * 「随手复习」的设置项（需求 9）。
 *
 * 用 SharedPreferences 而不是 PreferenceFragment：项目里
 * [com.unischedule.ui.theme.ThemeStore] 也是这么做的，风格一致，
 * 且这些值要被 Repository / 通知栏读取，用普通类更好拿。
 */
class ReviewSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 每次练习题量，默认 20，限制 1..100 */
    var sessionSize: Int
        get() = prefs.getInt(KEY_SESSION_SIZE, DEFAULT_SESSION_SIZE).coerceIn(1, MAX_SESSION_SIZE)
        set(value) = prefs.edit()
            .putInt(KEY_SESSION_SIZE, value.coerceIn(1, MAX_SESSION_SIZE))
            .apply()

    /** 是否随机化选项，默认开 */
    var shuffleOptions: Boolean
        get() = prefs.getBoolean(KEY_SHUFFLE, true)
        set(value) = prefs.edit().putBoolean(KEY_SHUFFLE, value).apply()

    /** 是否固定洗牌种子，默认关（关 = 每次进入都重排） */
    var fixedSeed: Boolean
        get() = prefs.getBoolean(KEY_FIXED_SEED, false)
        set(value) = prefs.edit().putBoolean(KEY_FIXED_SEED, value).apply()

    // ---- 考试加权曲线（离考试越近，权重越大；三档可调） ----

    /** ≤3 天 */
    var examWeightUrgent: Double
        get() = prefs.getFloat(KEY_EXAM_URGENT, ExamWeights.DEFAULT_URGENT.toFloat()).toDouble()
        set(value) = prefs.edit()
            .putFloat(KEY_EXAM_URGENT, ExamWeights.clamp(value).toFloat()).apply()

    /** 4–7 天 */
    var examWeightNear: Double
        get() = prefs.getFloat(KEY_EXAM_NEAR, ExamWeights.DEFAULT_NEAR.toFloat()).toDouble()
        set(value) = prefs.edit()
            .putFloat(KEY_EXAM_NEAR, ExamWeights.clamp(value).toFloat()).apply()

    /** 8–14 天 */
    var examWeightSoon: Double
        get() = prefs.getFloat(KEY_EXAM_SOON, ExamWeights.DEFAULT_SOON.toFloat()).toDouble()
        set(value) = prefs.edit()
            .putFloat(KEY_EXAM_SOON, ExamWeights.clamp(value).toFloat()).apply()

    /**
     * 资料/题包的课程名 → 课表课程名。看板导出时课程名常带括号、后缀，
     * 和课表对不上就匹配不到当天课程与考试日期；确认一次后永久生效。
     */
    var courseAliases: Map<String, String>
        get() = LiteJson.decodeMapOrEmpty(prefs.getString(KEY_COURSE_ALIASES, null))
        set(value) = prefs.edit()
            .putString(KEY_COURSE_ALIASES, LiteJson.stringify(value)).apply()

    /** 调度时把题目课程名换算成课表课程名；没对应过就原样返回 */
    fun aliasFor(course: String): String = courseAliases[course] ?: course

    fun setCourseAlias(from: String, to: String) {
        if (from.isBlank() || to.isBlank() || from == to) return
        courseAliases = courseAliases + (from to to)
    }

    /** 恢复默认曲线 */
    fun resetExamWeights() {
        prefs.edit()
            .remove(KEY_EXAM_URGENT)
            .remove(KEY_EXAM_NEAR)
            .remove(KEY_EXAM_SOON)
            .apply()
    }

    /** 锁屏复习（通知栏基础路径），默认开 */
    var lockReviewEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCK_BASIC, true)
        set(value) = prefs.edit().putBoolean(KEY_LOCK_BASIC, value).apply()

    /**
     * 增强锁屏复习（锁屏上直接弹出可滑动的复习页），**默认开**。
     *
     * 最初按需求默认关闭，但真机验证后改了：只有通知的话，用户得先亮屏、下拉、
     * 再点一下才能开始复习 —— 那就不叫「随手」。现在锁屏时直接整页弹出，
     * 通知退回兜底（全屏权限拿不到 / 没锁屏时）。
     */
    var lockEnhancedEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCK_ENHANCED, true)
        set(value) = prefs.edit().putBoolean(KEY_LOCK_ENHANCED, value).apply()

    /**
     * 无密码锁屏时，是否允许复习页「自动收起锁屏」直接显示（默认开）。
     *
     * 背景：vivo 等 ROM 不允许第三方 Activity/悬浮窗盖在锁屏上（实测），
     * 页面会停在锁屏后面，用户还得自己滑一下。对**没有密码**的锁屏来说，
     * 这一滑不提供任何保护，所以默认替用户收起来；有密码时绝不这么做。
     */
    var autoDismissKeyguard: Boolean
        get() = prefs.getBoolean(KEY_AUTO_DISMISS_KEYGUARD, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_DISMISS_KEYGUARD, value).apply()

    /**
     * 亮屏后是否先等 4 秒再弹（默认**关**）。
     *
     * 开着的代价很直接：这 4 秒里用户通常已经解锁了，
     * 于是看起来像「解锁之后才弹」。关着 = 亮屏立刻弹，
     * 想「先看一眼时间再决定」的人可以打开它。
     */
    var lockDelayEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCK_DELAY, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCK_DELAY, value).apply()

    /** 亮屏后等几秒再弹（1–10 秒；开关关掉时忽略） */
    var lockDelaySeconds: Int
        get() = prefs.getInt(KEY_LOCK_DELAY_SECONDS, DEFAULT_LOCK_DELAY_SECONDS)
        set(value) = prefs.edit().putInt(KEY_LOCK_DELAY_SECONDS, value.coerceIn(1, 10)).apply()

    /** 锁屏页点「稍后」之后，这段时间内不再弹（epoch millis，0 = 没推迟） */
    var lockSnoozeUntil: Long
        get() = prefs.getLong(KEY_LOCK_SNOOZE_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_LOCK_SNOOZE_UNTIL, value).apply()

    /** 「稍后」按几分钟推迟（5/10/30 循环） */
    var lockSnoozeMinutes: Int
        get() = prefs.getInt(KEY_LOCK_SNOOZE_MINUTES, 10)
        set(value) = prefs.edit().putInt(KEY_LOCK_SNOOZE_MINUTES, value.coerceIn(5, 60)).apply()

    /**
     * 最近在锁屏上出现过的题目 id（最新在前，最多 2 个）。
     *
     * 用途只有一个：下一次选题时把它们排除掉，避免「不答、直接关掉」之后
     * 每次亮屏都还是同一道题。用 SharedPreferences 而不是数据库，
     * 是为了不依赖 DB 是否已初始化（亮屏广播可能在冷启动时到达）。
     */
    var recentLockQuestionIds: List<String>
        get() = prefs.getString(KEY_RECENT_LOCK, "")
            .orEmpty()
            .split(',')
            .filter { it.isNotBlank() }
        set(value) = prefs.edit()
            .putString(KEY_RECENT_LOCK, value.distinct().take(RECENT_LOCK_MAX).joinToString(","))
            .apply()

    /** 记下刚展示的题（最新在前，自动去重并截断） */
    fun rememberLockQuestion(questionId: String) {
        recentLockQuestionIds = listOf(questionId) + recentLockQuestionIds
    }

    /**
     * 应用内练习最近出过的题（最新在前）。
     *
     * 没有它，几百道同时到期的题会按「难度 → id」固定排序，
     * 每次开始练习都是同一批 —— 用户会觉得「就在那几道里打转」。
     */
    var recentSessionQuestionIds: List<String>
        get() = prefs.getString(KEY_RECENT_SESSION, "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        set(value) = prefs.edit()
            .putString(
                KEY_RECENT_SESSION,
                value.distinct().take(RECENT_SESSION_MAX).joinToString(",")
            )
            .apply()

    /** 记下一整套练习（按展示顺序），供下一次选题避开 */
    fun rememberSessionQuestions(questionIds: List<String>) {
        if (questionIds.isEmpty()) return
        recentSessionQuestionIds = questionIds + recentSessionQuestionIds
    }

    // ---- C：错题回炉 ----

    /**
     * 最近答错的题（最新在前，最多 [WRONG_BOOK_MAX] 道）。
     *
     * 调度时给它们加基础分（`ReviewScheduler.WRONG_BOOST`），
     * 所以锁屏和应用内练习都会优先再出一次 —— 直到答对为止。
     */
    var wrongQuestionIds: List<String>
        get() = prefs.getString(KEY_WRONG_BOOK, "")
            .orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        set(value) = prefs.edit()
            .putString(KEY_WRONG_BOOK, value.distinct().take(WRONG_BOOK_MAX).joinToString(","))
            .apply()

    /** 答错：进错题本（置顶） */
    fun markWrong(questionId: String) {
        wrongQuestionIds = listOf(questionId) + wrongQuestionIds.filter { it != questionId }
    }

    /** 答对：从错题本移除 */
    fun clearWrong(questionId: String) {
        val current = wrongQuestionIds
        if (questionId in current) wrongQuestionIds = current.filter { it != questionId }
    }

    /**
     * 本次展示该用哪个种子。
     *
     * 「固定种子」开启时用题目 id 的稳定哈希 —— 同一题永远同一顺序；
     * 关闭时返回 null，由调用方每次生成新种子。
     */
    fun seedFor(questionId: String): Long? =
        if (fixedSeed) com.unischedule.review.schedule.OptionShuffler.stableSeed(questionId) else null

    companion object {
        private const val PREFS_NAME = "review_settings"
        private const val KEY_SESSION_SIZE = "session_size"
        private const val KEY_SHUFFLE = "shuffle_options"
        private const val KEY_FIXED_SEED = "fixed_seed"
        private const val KEY_EXAM_URGENT = "exam_weight_urgent"
        private const val KEY_EXAM_NEAR = "exam_weight_near"
        private const val KEY_EXAM_SOON = "exam_weight_soon"
        private const val KEY_LOCK_BASIC = "lock_review_enabled"
        private const val KEY_LOCK_ENHANCED = "lock_review_enhanced"
        private const val KEY_AUTO_DISMISS_KEYGUARD = "auto_dismiss_keyguard"
        private const val KEY_LOCK_DELAY = "lock_appear_delay"
        private const val KEY_LOCK_DELAY_SECONDS = "lock_appear_delay_seconds"
        private const val KEY_LOCK_SNOOZE_UNTIL = "lock_snooze_until"
        private const val KEY_LOCK_SNOOZE_MINUTES = "lock_snooze_minutes"
        const val DEFAULT_LOCK_DELAY_SECONDS = 2
        private const val KEY_RECENT_LOCK = "recent_lock_questions"
        private const val KEY_RECENT_SESSION = "recent_session_questions"
        private const val KEY_WRONG_BOOK = "wrong_book"
        private const val KEY_COURSE_ALIASES = "course_aliases"

        /**
         * 只避开「刚看过的那一道」。
         *
         * 不必做到每次都不一样（用户明确说了不需要）：题库小时强制轮转反而会让
         * 同一道题很快再回来。只挡住「连续两次同一道」就够了。
         */
        const val RECENT_LOCK_MAX = 1

        /** 应用内练习记住多少道「刚出过的」：60 = 连续三套 20 题不撞题 */
        const val RECENT_SESSION_MAX = 60

        /** 错题本容量：够覆盖最近几天的错题，又不至于把整个题库都算成「错题」 */
        const val WRONG_BOOK_MAX = 200

        const val DEFAULT_SESSION_SIZE = 20
        const val MIN_SESSION_SIZE = 1
        const val MAX_SESSION_SIZE = 100
    }
}
