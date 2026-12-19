package com.unischedule.review.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「按用量拦截」的判定：
 * 用了超过阈值 → 拦；没给权限 / 统计回滚 / 冷却中 → 放行。
 */
class UsageGatePolicyTest {

    private fun gate(
        currentMs: Long?,
        lastSeenMs: Long = 0L,
        lastGatedAt: Long = 0L,
        now: Long = 1_000_000L,
        thresholdSeconds: Int = 1,
        cooldownMs: Long = 600_000L
    ) = UsageGatePolicy.shouldGate(
        currentMs = currentMs,
        lastSeenMs = lastSeenMs,
        lastGatedAt = lastGatedAt,
        now = now,
        thresholdSeconds = thresholdSeconds,
        cooldownMs = cooldownMs
    )

    @Test
    fun `第一次见就拦 因为累计值远大于阈值`() {
        assertTrue(gate(currentMs = 5_000L))
    }

    @Test
    fun `增长满 1 秒就拦`() {
        assertTrue(gate(currentMs = 2_000L, lastSeenMs = 1_000L))
    }

    @Test
    fun `只增长 999 毫秒 不拦`() {
        assertFalse(gate(currentMs = 1_999L, lastSeenMs = 1_000L))
    }

    @Test
    fun `阈值 10 秒时 增长 5 秒不拦`() {
        assertFalse(
            gate(currentMs = 6_000L, lastSeenMs = 1_000L, thresholdSeconds = 10)
        )
    }

    @Test
    fun `阈值 10 秒时 增长 10 秒就拦`() {
        assertTrue(
            gate(currentMs = 11_000L, lastSeenMs = 1_000L, thresholdSeconds = 10)
        )
    }

    @Test
    fun `读不到用量就放行`() {
        assertFalse(gate(currentMs = null))
    }

    @Test
    fun `冷却期内不拦`() {
        assertFalse(
            gate(currentMs = 60_000L, lastGatedAt = 1_000_000L - 60_000L)
        )
    }

    @Test
    fun `冷却过了继续按增量拦`() {
        assertTrue(
            gate(currentMs = 60_000L, lastSeenMs = 30_000L, lastGatedAt = 1_000_000L - 700_000L)
        )
    }

    @Test
    fun `统计回滚 增量为负 不拦`() {
        assertFalse(gate(currentMs = 500L, lastSeenMs = 5_000L))
    }

    @Test
    fun `阈值会被夹到合法区间`() {
        // 传 0 按 1 秒处理：增长 1 秒应拦
        assertTrue(gate(currentMs = 1_000L, thresholdSeconds = 0))
        // 传 999999 按 1 小时处理：1 分钟不拦
        assertFalse(gate(currentMs = 60_000L, thresholdSeconds = 999_999))
    }
}
