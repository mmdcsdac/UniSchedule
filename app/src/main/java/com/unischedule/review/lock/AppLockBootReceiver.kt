package com.unischedule.review.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 开机 / 升级后把守门进程拉起来。
 *
 * 前台服务不会自己复活，用户重启手机后如果不开这个接收器，应用锁就静默失效了。
 */
class AppLockBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        if (AppLockSettings(context).enabled) {
            AppLockMonitorService.sync(context)
        }
    }
}
