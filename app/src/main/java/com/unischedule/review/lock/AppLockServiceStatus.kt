package com.unischedule.review.lock

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * 应用锁需要两样「用户手动给」的权限。
 *
 * 这里刻意**不使用无障碍服务**：改用「使用情况访问」判断前台应用，
 * 用「悬浮窗」换取后台拉起复习页的资格。
 */
object AppLockServiceStatus {

    /** 悬浮窗权限：同时也是 Android 10+ 后台启动 Activity 的豁免凭证 */
    fun canDrawOverlay(context: Context): Boolean = runCatching {
        Settings.canDrawOverlays(context)
    }.getOrDefault(false)

    /** 使用情况访问：决定「现在前台是哪个应用」 */
    fun hasUsageAccess(context: Context): Boolean = UsageAccess.isGranted(context)

    /** 两样都给了，应用锁才算完整 */
    fun isReady(context: Context): Boolean =
        canDrawOverlay(context) && hasUsageAccess(context)

    fun openOverlaySettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
