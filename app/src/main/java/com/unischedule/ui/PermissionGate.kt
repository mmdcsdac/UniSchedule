package com.unischedule.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R

/**
 * 权限申请的统一入口。
 *
 * ## 策略（用户明确要求）
 *
 * 1. **首次启动就申请**能直接申请的那部分（通知权限），别等用户配好课表才发现收不到提醒
 * 2. 需要跳系统设置的（电池优化、精确闹钟、全屏响铃）在首次启动时**用一次说明+入口**
 *    引导，此后每次进提醒设置页都会再检查一遍 —— 缺了就再提示
 *
 * 分开处理是因为两类权限的申请方式完全不同：前者是运行时对话框，
 * 后者只能跳系统设置页，一次全弹出来只会让用户懵。
 */
object PermissionGate {

    private const val PREFS = "permission_gate"
    private const val KEY_ASKED_ONCE = "asked_once"

    /** 首次启动时调用 */
    fun onFirstLaunch(activity: AppCompatActivity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED_ONCE, false)) return
        prefs.edit().putBoolean(KEY_ASKED_ONCE, true).apply()

        // 第一步：能直接弹的运行时权限先要了
        requestNotificationIfNeeded(activity)

        // 第二步：闹钟类权限只能跳设置，用一个说明框带用户过去
        if (hasAlarmGaps(activity)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.perm_intro_title)
                .setMessage(R.string.perm_intro_body)
                .setPositiveButton(R.string.perm_intro_go) { _, _ ->
                    activity.startActivity(
                        Intent(activity, com.unischedule.ui.reminder.ReminderSettingsActivity::class.java)
                    )
                }
                .setNegativeButton(R.string.perm_intro_later, null)
                .show()
        }
    }

    /** 缺通知权限就申请（API 33+ 才需要） */
    fun requestNotificationIfNeeded(activity: AppCompatActivity) {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return

        activity.registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { /* 拒绝也不阻断：设置页里随时能再开 */ }
            .launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * 是否还缺「让闹钟真的响」所需的系统设置。
     *
     * 只有这三项都齐了，锁屏下的闹铃才靠得住；缺任何一项都值得再提醒用户一次。
     */
    fun hasAlarmGaps(context: Context): Boolean {
        val notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val ignoringBattery = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
        val exactOk = com.unischedule.reminder.AlarmCompat.canScheduleExactAlarms(context)
        val fullScreenOk = if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE)
                    as android.app.NotificationManager).canUseFullScreenIntent()
            }.getOrDefault(false)
        } else {
            true
        }
        return !notificationsOn || !ignoringBattery || !exactOk || !fullScreenOk
    }

    /** 跳系统设置的三个入口，供设置页复用 */
    fun openNotificationSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openBatterySettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun openExactAlarmSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { openNotificationSettings(context) }
    }

    fun openFullScreenIntentSettings(context: Context) {
        if (Build.VERSION.SDK_INT < 34) return
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { openNotificationSettings(context) }
    }
}
