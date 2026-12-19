package com.unischedule.review.lock

/**
 * 已废弃：早期版本用「无障碍服务」监听窗口切换。
 *
 * 现在改为 [AppLockMonitorService]（使用情况访问 + 前台服务轮询），
 * 不再需要无障碍权限。
 *
 * 这个类保留只是为了让旧安装「升级后不崩」——它没有在清单里注册，
 * 系统不会启动它。新代码不要再引用。
 */
@Deprecated("改用 AppLockMonitorService（不需要无障碍权限）")
internal object LegacyAccessibilityNotice {
    const val MESSAGE = "应用锁已改为使用情况访问 + 前台服务实现，不再需要无障碍权限。"
}
