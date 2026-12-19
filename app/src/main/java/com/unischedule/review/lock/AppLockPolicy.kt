package com.unischedule.review.lock

/**
 * 应用锁的判定逻辑（纯函数，便于单测）。
 *
 * 「要不要拦」= 开关打开 + 目标在名单里 + 不是自己 + 冷却已过。
 */
object AppLockPolicy {

    /**
     * @param packageName 当前切到前台的应用包名
     * @param lockedPackages 用户勾选的应用
     * @param ownPackage 本应用包名（自己不能拦自己，否则点「开始复习」就死循环）
     * @param lastPassedAt 上次答完的时间戳（0 = 从没答过）
     * @param now 当前时间
     * @param cooldownMs 冷却时长（0 = 每次都拦）
     */
    fun shouldGate(
        packageName: String?,
        lockedPackages: Set<String>,
        ownPackage: String,
        enabled: Boolean,
        lastPassedAt: Long,
        now: Long,
        cooldownMs: Long
    ): Boolean {
        if (!enabled) return false
        if (packageName.isNullOrBlank()) return false
        if (packageName == ownPackage) return false
        // 系统界面（状态栏、输入法、权限弹窗）不拦
        if (isSystemUi(packageName)) return false
        if (packageName !in lockedPackages) return false
        if (lastPassedAt <= 0L) return true
        if (now < lastPassedAt) return true
        return now - lastPassedAt >= cooldownMs
    }

    /** 这些包名属于系统/输入法/桌面，拦了会让人没法操作 */
    fun isSystemUi(packageName: String): Boolean {
        if (packageName.startsWith("com.android.systemui")) return true
        if (packageName.startsWith("com.android.inputmethod")) return true
        if (packageName.contains("inputmethod")) return true
        if (packageName == "android") return true
        return false
    }
}
