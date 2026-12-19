package com.unischedule.review.lock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.unischedule.R
import com.unischedule.ui.review.AppGateActivity

/**
 * 应用锁的守门进程：**不用无障碍**。
 *
 * ## 怎么知道「现在在用哪个应用」
 *
 * 每秒查一次 `UsageStatsManager` 的事件流，取最近一次 `ACTIVITY_RESUMED`
 * （见 [UsageAccess.currentForegroundPackage]）。需要用户授予
 * 「使用情况访问」权限 —— 一次性手动授权，不需要无障碍。
 *
 * ## 怎么拦住
 *
 * 前台是被锁应用、且用量增量达到阈值时，拉起 [AppGateActivity]。
 * 从后台启动 Activity 需要「显示在其他应用上层」权限（Android 10+ 的豁免名单），
 * 所以 [AppLockSettings]-侧会提示用户去开悬浮窗。
 *
 * ## 代价
 *
 * 常驻前台服务 + 1 秒轮询会耗一点电（实测远小于 1%/小时）。
 * 系统允许我们这么做的前提是有可见通知——所以它一直在通知栏里。
 */
class AppLockMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastForeground: String? = null
    private var lastLaunchAt = 0L

    private val poll = object : Runnable {
        override fun run() {
            val next = runCatching { tick() }.getOrDefault(IDLE_INTERVAL_MS)
            handler.postDelayed(this, next)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIFICATION_ID, buildNotification())
        handler.postDelayed(poll, POLL_INTERVAL_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AppLockSettings(this).enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    /**
     * 一轮轮询；返回下一次的间隔。
     *
     * 省电策略：
     * - 屏幕熄灭 → 5 秒一次（甚至可以直接不查，这里保守一点）；
     * - 前台不是被锁应用 → 3 秒一次（不需要精确到秒）；
     * - 前台是被锁应用 → 1 秒一次（要抓住「用满 1 秒」这个阈值）。
     */
    private fun tick(): Long {
        val settings = AppLockSettings(this)
        if (!settings.enabled) {
            stopSelf()
            return IDLE_INTERVAL_MS
        }
        if (!isInteractive()) {
            // 熄屏相当于「离开」：再亮屏回到同一个应用要重新拦
            lastForeground = null
            return SCREEN_OFF_INTERVAL_MS
        }
        if (!UsageAccess.isGranted(this)) return IDLE_INTERVAL_MS

        val pkg = UsageAccess.currentForegroundPackage(this) ?: return IDLE_INTERVAL_MS
        if (pkg == packageName) return IDLE_INTERVAL_MS // 自己（拦截页/主界面）
        if (pkg !in settings.lockedPackages) {
            lastForeground = pkg
            return IDLE_INTERVAL_MS
        }

        val now = System.currentTimeMillis()
        val cooldownMs = settings.cooldownMinutes * 60_000L

        // 刚从一个应用切到另一个：用「打开事件」路径判定（不看增量）
        val switched = pkg != lastForeground
        lastForeground = pkg

        val shouldGate = if (!settings.usageGateEnabled) {
            switched && AppLockPolicy.shouldGate(
                packageName = pkg,
                lockedPackages = settings.lockedPackages,
                ownPackage = packageName,
                enabled = settings.enabled,
                lastPassedAt = settings.lastPassedAt(pkg),
                now = now,
                cooldownMs = cooldownMs
            )
        } else {
            // **只在「重新进入」时拦**：一直待在这个应用里（比如打游戏）不打扰。
            // 之前的版本每 10 分钟冷却一到就重新判定，玩着玩着会突然弹出来。
            if (!switched) return ACTIVE_INTERVAL_MS

            val current = UsageAccess.todayForegroundMs(this, pkg) ?: return ACTIVE_INTERVAL_MS
            UsageGatePolicy.shouldGate(
                currentMs = current,
                lastSeenMs = settings.lastSeenMs(pkg),
                // 冷却只认「真的答对过」的时间：被拦了但跳过/返回，不该享受冷却，
                // 否则点一次跳过就能自由进出 10 分钟。
                lastGatedAt = settings.lastPassedAt(pkg),
                now = now,
                thresholdSeconds = settings.usageGateSeconds,
                cooldownMs = cooldownMs
            ).also { gate ->
                if (gate) {
                    // 置 0：下次再进来（哪怕只隔几秒）也要重新拦
                    settings.setLastSeenMs(pkg, 0L)
                    settings.markGated(pkg, now)
                }
            }
        }

        if (shouldGate && now - lastLaunchAt >= LAUNCH_DEBOUNCE_MS) {
            lastLaunchAt = now
            launchGate(pkg)
        }
        return ACTIVE_INTERVAL_MS
    }

    private fun isInteractive(): Boolean = runCatching {
        val pm = getSystemService(PowerManager::class.java)
        pm?.isInteractive ?: true
    }.getOrDefault(true)

    private fun launchGate(pkg: String) {
        runCatching {
            startActivity(
                Intent(this, AppGateActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(AppGateActivity.EXTRA_TARGET_PACKAGE, pkg)
            )
        }.onFailure { Log.w(TAG, "拉起复习页失败（可能缺悬浮窗权限）：$pkg", it) }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_MONITOR,
                getString(R.string.app_lock_monitor_channel),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = getString(R.string.app_lock_monitor_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
        return Notification.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_schedule)
            .setContentTitle(getString(R.string.app_lock_monitor_title))
            .setContentText(getString(R.string.app_lock_monitor_text))
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "AppLockMonitor"
        private const val CHANNEL_MONITOR = "unischedule.app_lock"
        private const val NOTIFICATION_ID = 0x5EED
        private const val POLL_INTERVAL_MS = 1_000L

        /** 前台被锁应用：每秒一次（要抓「用满 1 秒」） */
        private const val ACTIVE_INTERVAL_MS = 1_000L

        /** 前台不是被锁应用：3 秒一次就够 */
        private const val IDLE_INTERVAL_MS = 3_000L

        /** 屏幕熄灭：基本不查 */
        private const val SCREEN_OFF_INTERVAL_MS = 5_000L

        private const val LAUNCH_DEBOUNCE_MS = 1_500L

        /** 按当前开关状态启动 / 停止守门进程 */
        fun sync(context: Context) {
            val enabled = AppLockSettings(context).enabled
            val intent = Intent(context, AppLockMonitorService::class.java)
            if (enabled) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                }
            } else {
                context.stopService(intent)
            }
        }
    }
}
