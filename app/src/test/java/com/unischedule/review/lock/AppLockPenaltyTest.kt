package com.unischedule.review.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 答错惩罚：剩余时间、是否生效、倒计时文案 */
class AppLockPenaltyTest {

    @Test
    fun `没有惩罚时剩余为0`() {
        assertEquals(0L, AppLockPenalty.remainingMs(0L, 1_000_000L))
        assertFalse(AppLockPenalty.isActive(0L, 1_000_000L))
    }

    @Test
    fun `惩罚中剩余时间正确`() {
        val now = 1_000_000L
        val until = now + 5 * 60_000L
        assertEquals(300_000L, AppLockPenalty.remainingMs(until, now))
        assertTrue(AppLockPenalty.isActive(until, now))
    }

    @Test
    fun `到点后不再生效 也不会返回负数`() {
        val now = 1_000_000L
        val until = now - 1L
        assertEquals(0L, AppLockPenalty.remainingMs(until, now))
        assertFalse(AppLockPenalty.isActive(until, now))
    }

    @Test
    fun `倒计时文案`() {
        assertEquals("5:00", AppLockPenalty.format(300_000L))
        assertEquals("0:59", AppLockPenalty.format(59_000L))
        assertEquals("0:00", AppLockPenalty.format(0L))
        assertEquals("0:00", AppLockPenalty.format(-5L))
    }
}
