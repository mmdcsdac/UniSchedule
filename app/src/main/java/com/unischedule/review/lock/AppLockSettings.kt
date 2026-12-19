package com.unischedule.review.lock

import android.content.Context

/**
 * 应用锁的设置。
 *
 * 与 [com.unischedule.review.ReviewSettings] 一样走 SharedPreferences，
 * 用**另一个文件名**避免复习设置被频繁重写。
 *
 * 关键概念：
 * - [lockedPackages]：用户勾选「打开前要先复习」的应用
 * - [cooldownMinutes]：答完一题后，这个应用 N 分钟内不再拦（否则每切一次都弹）
 * - [strict]：严格模式 —— 不答完不能进（返回键无效）
 */
class AppLockSettings(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** 严格模式：必须答完才能进目标应用 */
    var strict: Boolean
        get() = prefs.getBoolean(KEY_STRICT, false)
        set(value) = prefs.edit().putBoolean(KEY_STRICT, value).apply()

    /** 通过后多久内不再拦（分钟） */
    var cooldownMinutes: Int
        get() = prefs.getInt(KEY_COOLDOWN, DEFAULT_COOLDOWN_MIN)
        set(value) = prefs.edit().putInt(KEY_COOLDOWN, value.coerceIn(0, 180)).apply()

    var lockedPackages: Set<String>
        get() = prefs.getStringSet(KEY_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_PACKAGES, value).apply()

    fun isLocked(packageName: String): Boolean = packageName in lockedPackages

    /** 按用量拦截：开关 */
    var usageGateEnabled: Boolean
        get() = prefs.getBoolean(KEY_USAGE_GATE, true)
        set(value) = prefs.edit().putBoolean(KEY_USAGE_GATE, value).apply()

    /** 用量增量阈值（秒）：用了这么多之后拦一次 */
    var usageGateSeconds: Int
        get() = prefs.getInt(KEY_USAGE_SECONDS, 1)
        set(value) = prefs.edit().putInt(KEY_USAGE_SECONDS, value.coerceIn(1, 3600)).apply()

    /** 上次判定时某个应用今天累计用了多久（毫秒） */
    fun lastSeenMs(packageName: String): Long =
        prefs.getLong(KEY_SEEN_PREFIX + packageName, 0L)

    fun setLastSeenMs(packageName: String, value: Long) {
        prefs.edit().putLong(KEY_SEEN_PREFIX + packageName, value).apply()
    }

    /** 上次真正拦截这个应用的时间 */
    fun lastGatedAt(packageName: String): Long =
        prefs.getLong(KEY_GATED_PREFIX + packageName, 0L)

    fun markGated(packageName: String, at: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_GATED_PREFIX + packageName, at).apply()
    }

    // ---- 惩罚：答错后锁定这个应用一段时间 ----

    /** 答错惩罚开关（默认开） */
    var penaltyEnabled: Boolean
        get() = prefs.getBoolean(KEY_PENALTY, true)
        set(value) = prefs.edit().putBoolean(KEY_PENALTY, value).apply()

    /** 答错后锁多少分钟（1–120） */
    var penaltyMinutes: Int
        get() = prefs.getInt(KEY_PENALTY_MINUTES, DEFAULT_PENALTY_MINUTES)
        set(value) = prefs.edit().putInt(KEY_PENALTY_MINUTES, value.coerceIn(1, 120)).apply()

    /** 这个应用被惩罚到什么时候（0 = 没有惩罚） */
    fun penaltyUntil(packageName: String): Long =
        prefs.getLong(KEY_PENALTY_UNTIL_PREFIX + packageName, 0L)

    fun startPenalty(packageName: String, minutes: Int = penaltyMinutes): Long {
        val until = System.currentTimeMillis() + minutes * 60_000L
        prefs.edit().putLong(KEY_PENALTY_UNTIL_PREFIX + packageName, until).apply()
        return until
    }

    fun clearPenalty(packageName: String) {
        prefs.edit()
            .remove(KEY_PENALTY_UNTIL_PREFIX + packageName)
            .remove(KEY_STRIKE_PREFIX + packageName)
            .apply()
    }

    // ---- A：连错累加 ----

    /** 这个应用连续答错了几次（答对清零） */
    fun strikes(packageName: String): Int = prefs.getInt(KEY_STRIKE_PREFIX + packageName, 0)

    fun bumpStrike(packageName: String): Int {
        val next = strikes(packageName) + 1
        prefs.edit().putInt(KEY_STRIKE_PREFIX + packageName, next).apply()
        return next
    }

    fun clearStrike(packageName: String) {
        prefs.edit().remove(KEY_STRIKE_PREFIX + packageName).apply()
    }

    /** 一键清空所有应用的锁定期与连错计数 */
    fun clearAllPenalties() {
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(KEY_PENALTY_UNTIL_PREFIX) || it.startsWith(KEY_STRIKE_PREFIX) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    // ---- B：连对解锁 ----

    /** 用「连续答对 N 题」代替倒计时 */
    var streakUnlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_STREAK_UNLOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_STREAK_UNLOCK, value).apply()

    /** 需要连续答对几题（1–3） */
    var streakRequired: Int
        get() = prefs.getInt(KEY_STREAK_REQUIRED, 2)
        set(value) = prefs.edit().putInt(KEY_STREAK_REQUIRED, value.coerceIn(1, 3)).apply()

    /** B：这个应用当前已经连续答对几题 */
    fun streakProgress(packageName: String): Int =
        prefs.getInt(KEY_STREAK_PROGRESS_PREFIX + packageName, 0)

    fun setStreakProgress(packageName: String, value: Int) {
        prefs.edit()
            .putInt(KEY_STREAK_PROGRESS_PREFIX + packageName, value.coerceAtLeast(0))
            .apply()
    }

    fun lastPassedAt(packageName: String): Long =
        prefs.getLong(KEY_PASSED_PREFIX + packageName, 0L)

    fun markPassed(packageName: String, at: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_PASSED_PREFIX + packageName, at).apply()
    }

    fun clearPassed(packageName: String) {
        prefs.edit().remove(KEY_PASSED_PREFIX + packageName).apply()
    }

    private companion object {
        const val PREFS = "app_lock"
        const val KEY_ENABLED = "enabled"
        const val KEY_STRICT = "strict"
        const val KEY_COOLDOWN = "cooldown_minutes"
        const val KEY_PACKAGES = "locked_packages"
        const val KEY_PASSED_PREFIX = "passed_"
        const val KEY_USAGE_GATE = "usage_gate_enabled"
        const val KEY_USAGE_SECONDS = "usage_gate_seconds"
        const val KEY_SEEN_PREFIX = "seen_"
        const val KEY_GATED_PREFIX = "gated_"
        const val KEY_PENALTY = "penalty_enabled"
        const val KEY_PENALTY_MINUTES = "penalty_minutes"
        const val KEY_PENALTY_UNTIL_PREFIX = "penalty_until_"
        const val KEY_STRIKE_PREFIX = "strike_"
        const val KEY_STREAK_UNLOCK = "streak_unlock"
        const val KEY_STREAK_REQUIRED = "streak_required"
        const val KEY_STREAK_PROGRESS_PREFIX = "streak_progress_"
        const val DEFAULT_PENALTY_MINUTES = 5
        const val DEFAULT_COOLDOWN_MIN = 10
    }
}
