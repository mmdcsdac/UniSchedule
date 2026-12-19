package com.unischedule.review.lock

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import java.time.LocalDate
import java.time.ZoneId

/**
 * 「使用情况访问」的封装：读每个应用今天用了多久。
 *
 * ## 为什么需要它
 *
 * 光靠无障碍的窗口切换，只能知道「切到了哪个应用」，不知道「你已经在里面待了多久」；
 * 有了 UsageStats，才能做「这次打开又用了 1 秒 → 该复习了」这种按用量的规则。
 *
 * ## 限制
 *
 * - 必须由用户手动授予「使用情况访问」权限（无法用运行时权限弹窗申请）；
 * - 只能**事后查询**，没有实时回调 —— 所以调用方需要自己轮询；
 * - 部分 ROM 会延迟几分钟才写入统计，所以判定要留容错（见 [UsageGatePolicy]）。
 */
object UsageAccess {

    fun isGranted(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = runCatching {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }.getOrDefault(AppOpsManager.MODE_ERRORED)
        if (mode == AppOpsManager.MODE_ALLOWED) return true

        // 有些 ROM 的 appops 读数不可靠，再看一眼系统设置里是否列了本应用
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_usage_access_apps"
        ).orEmpty()
        return flat.contains(context.packageName)
    }

    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /**
     * 当前前台应用（最近一次 ACTIVITY_RESUMED 的包名）。
     *
     * 没有实时回调，只能回看最近一小段时间的事件；[lookbackMs] 太短会漏
     * （有的 ROM 写入延迟），太长会把「刚切走的应用」当成前台。
     */
    fun currentForegroundPackage(context: Context, lookbackMs: Long = 10_000L): String? {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return null
        val now = System.currentTimeMillis()
        val events = runCatching { manager.queryEvents(now - lookbackMs, now) }.getOrNull()
            ?: return null
        val event = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED &&
                event.packageName != null
            ) {
                last = event.packageName
            }
        }
        return last
    }

    /**
     * 今天所有应用的前台时长（毫秒）。
     *
     * 列表页要显示每行「今天已用 x 分钟」，逐个应用查会重复扫一遍事件流，
     * 这里一次扫完、聚合成 map。
     */
    fun todayUsageByPackage(context: Context): Map<String, Long> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return emptyMap()
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val events = runCatching { manager.queryEvents(start, now) }.getOrNull()
            ?: return emptyMap()

        val event = UsageEvents.Event()
        val totals = HashMap<String, Long>()
        val resumedAt = HashMap<String, Long>()

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> resumedAt[pkg] = event.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val since = resumedAt.remove(pkg) ?: continue
                    if (event.timeStamp >= since) {
                        totals[pkg] = (totals[pkg] ?: 0L) + (event.timeStamp - since)
                    }
                }
            }
        }
        resumedAt.forEach { (pkg, since) ->
            totals[pkg] = (totals[pkg] ?: 0L) + (now - since).coerceAtLeast(0)
        }
        return totals
    }

    /** 把毫秒格式化成「1 小时 5 分」/「3 分」/「12 秒」 */
    fun formatDuration(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        return when {
            seconds >= 3600 -> "${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分"
            seconds >= 60 -> "${seconds / 60} 分"
            else -> "$seconds 秒"
        }
    }

    /** 今天 0 点到现在，[packageName] 的前台累计时长（毫秒）；读不到返回 null */    fun todayForegroundMs(context: Context, packageName: String): Long? {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return null

        val zone = ZoneId.systemDefault()
        val start = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()

        // queryUsageStats 在部分机型上按天聚合、精度只有分钟级，
        // 这里用 queryEvents 自己累加 RESUMED→PAUSED 的区间，精度到毫秒。
        val events = runCatching { manager.queryEvents(start, now) }.getOrNull() ?: return null
        val event = UsageEvents.Event()
        var lastResume = -1L
        var total = 0L

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.packageName != packageName) continue
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> lastResume = event.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    if (lastResume > 0 && event.timeStamp >= lastResume) {
                        total += event.timeStamp - lastResume
                        lastResume = -1L
                    }
                }
            }
        }
        // 还在前台：算到现在
        if (lastResume > 0) total += (now - lastResume).coerceAtLeast(0)

        return total
    }
}
