package com.unischedule.review.lock

/**
 * 「按用量拦截」的判定（纯函数）。
 *
 * 规则：从上次记录到现在的**用量增量**达到阈值，就拦一次。
 * 这样「打开就用 1 秒」和「用了 10 分钟」都能按同一条规则处理，
 * 只改阈值即可。
 *
 * 容错：部分 ROM 的用量统计会延迟写入，所以增量可能为负（统计回滚）
 * —— 负数按「没增长」处理，绝不能在回滚时放行。
 */
object UsageGatePolicy {

    /** 阈值下限：1 秒 */
    const val MIN_THRESHOLD_SECONDS = 1

    /** 阈值上限：1 小时（再大就没有「打开前拦一下」的意义了） */
    const val MAX_THRESHOLD_SECONDS = 3600

    /**
     * @param currentMs 该应用今天的累计前台时长
     * @param lastSeenMs 上次判定时记下的累计时长（0 = 第一次见）
     * @param lastGatedAt 上次真正拦截的时间戳（0 = 没拦过）
     * @param thresholdSeconds 增量阈值（秒）
     */
    fun shouldGate(
        currentMs: Long?,
        lastSeenMs: Long,
        lastGatedAt: Long,
        now: Long,
        thresholdSeconds: Int,
        cooldownMs: Long
    ): Boolean {
        // 读不到用量就不拦：宁可少拦，也不能因为权限没给就把人锁死
        if (currentMs == null) return false
        if (lastGatedAt > 0 && now - lastGatedAt < cooldownMs) return false

        val thresholdMs = thresholdSeconds.coerceIn(
            MIN_THRESHOLD_SECONDS, MAX_THRESHOLD_SECONDS
        ) * 1000L
        val delta = currentMs - lastSeenMs
        if (delta <= 0) return false
        return delta >= thresholdMs
    }
}
