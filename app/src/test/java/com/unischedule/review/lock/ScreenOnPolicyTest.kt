package com.unischedule.review.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「突然亮屏」修复的规则锁定。
 *
 * 核心不变式：**屏幕灭着就永远不允许挂 fullScreenIntent**，
 * 否则系统会替我们把屏幕点亮，哪怕这只是一条 2 小时周期通知。
 */
class ScreenOnPolicyTest {

    @Test
    fun `黑屏时即使锁屏且强制整页也不允许全屏意图`() {
        assertFalse(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = true,
                canUseFullScreenIntent = true,
                screenOn = false,
                forceFullScreen = true,
                keyguardLocked = true
            )
        )
    }

    @Test
    fun `周期任务在黑屏锁屏状态下只发普通通知`() {
        assertFalse(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = true,
                canUseFullScreenIntent = true,
                screenOn = false,
                forceFullScreen = false,
                keyguardLocked = true
            )
        )
    }

    @Test
    fun `亮屏且锁屏时允许整页弹出`() {
        assertTrue(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = true,
                canUseFullScreenIntent = true,
                screenOn = true,
                forceFullScreen = false,
                keyguardLocked = true
            )
        )
    }

    @Test
    fun `亮屏触发强制整页时允许弹出即便系统报未锁屏`() {
        assertTrue(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = true,
                canUseFullScreenIntent = true,
                screenOn = true,
                forceFullScreen = true,
                keyguardLocked = false
            )
        )
    }

    @Test
    fun `增强路径关闭时永不整页弹出`() {
        assertFalse(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = false,
                canUseFullScreenIntent = true,
                screenOn = true,
                forceFullScreen = true,
                keyguardLocked = true
            )
        )
    }

    @Test
    fun `系统没有全屏意图权限时退化成普通通知`() {
        assertFalse(
            ReviewLockNotifier.screenOnPolicy(
                enhanced = true,
                canUseFullScreenIntent = false,
                screenOn = true,
                forceFullScreen = true,
                keyguardLocked = true
            )
        )
    }
}
