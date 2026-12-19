package com.unischedule.review.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用锁判定：什么时候该拦、什么时候必须放行。
 *
 * 这些用例的重点是「别把人锁在手机外面」：
 * 关掉开关、没勾选、是自己、是系统界面、刚答过，都必须放行。
 */
class AppLockPolicyTest {

    private val locked = setOf("com.tencent.mm", "com.zhihu.android")
    private val own = "com.unischedule"

    private fun gate(
        pkg: String?,
        enabled: Boolean = true,
        lastPassedAt: Long = 0L,
        now: Long = 1_000_000L,
        cooldownMs: Long = 600_000L,
        lockedPackages: Set<String> = locked
    ) = AppLockPolicy.shouldGate(
        packageName = pkg,
        lockedPackages = lockedPackages,
        ownPackage = own,
        enabled = enabled,
        lastPassedAt = lastPassedAt,
        now = now,
        cooldownMs = cooldownMs
    )

    @Test
    fun `勾选的应用会拦`() {
        assertTrue(gate("com.tencent.mm"))
    }

    @Test
    fun `没勾选的应用不拦`() {
        assertFalse(gate("com.taobao.taobao"))
    }

    @Test
    fun `总开关关掉就不拦`() {
        assertFalse(gate("com.tencent.mm", enabled = false))
    }

    @Test
    fun `不拦自己 否则会死循环`() {
        assertFalse(gate(own, lockedPackages = setOf(own)))
    }

    @Test
    fun `系统界面不拦`() {
        assertFalse(gate("com.android.systemui"))
        assertFalse(gate("com.android.inputmethod.latin"))
        assertFalse(gate("android"))
    }

    @Test
    fun `刚答过 冷却期内放行`() {
        assertFalse(gate("com.tencent.mm", lastPassedAt = 1_000_000L - 60_000L))
    }

    @Test
    fun `冷却期过了 再拦`() {
        assertTrue(gate("com.tencent.mm", lastPassedAt = 1_000_000L - 700_000L))
    }

    @Test
    fun `冷却设为0时每次都拦`() {
        assertTrue(
            gate("com.tencent.mm", lastPassedAt = 1_000_000L - 1L, cooldownMs = 0L)
        )
    }

    @Test
    fun `空白包名不拦`() {
        assertFalse(gate(null))
        assertFalse(gate(""))
    }

    @Test
    fun `时间倒退也要拦 而不是放行`() {
        assertTrue(gate("com.tencent.mm", lastPassedAt = 2_000_000L))
    }
}
