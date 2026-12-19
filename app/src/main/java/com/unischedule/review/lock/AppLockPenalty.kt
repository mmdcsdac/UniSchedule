package com.unischedule.review.lock

/**
 * 答错惩罚的判定（纯函数）。
 *
 * 规则很简单，但**必须可测**：算错一次就会把用户锁在应用外面。
 */
object AppLockPenalty {

    /** 惩罚剩余毫秒（0 = 没有惩罚或已结束） */
    fun remainingMs(until: Long, now: Long): Long =
        if (until <= 0L) 0L else (until - now).coerceAtLeast(0L)

    fun isActive(until: Long, now: Long): Boolean = remainingMs(until, now) > 0

    /** 倒计时文案：`4:32` */
    fun format(remainingMs: Long): String {
        val total = (remainingMs / 1000).coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    /**
     * A：连错累加 —— 同一应用连续答错，锁定时长翻倍。
     *
     * @param baseMinutes 基础时长（设置里那个 5 分钟）
     * @param strikes 这个应用已经连错几次（1 = 第一次）
     * @param capMinutes 上限，避免一路翻到一天
     */
    fun escalatedMinutes(
        baseMinutes: Int,
        strikes: Int,
        capMinutes: Int = MAX_MINUTES
    ): Int {
        val n = strikes.coerceAtLeast(1).coerceAtMost(6) // 最多翻 5 次
        val minutes = baseMinutes.toLong() * (1L shl (n - 1))
        return minutes.coerceAtMost(capMinutes.toLong()).toInt().coerceAtLeast(1)
    }

    /** 上限：60 分钟 */
    const val MAX_MINUTES = 60
}
