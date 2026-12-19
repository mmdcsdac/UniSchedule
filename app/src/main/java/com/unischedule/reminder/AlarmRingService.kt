package com.unischedule.reminder

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.unischedule.R
import com.unischedule.UniScheduleApp

/**
 * 响铃服务 —— 让闹钟**真的响起来**。
 *
 * ## 为什么必须有它
 *
 * 之前的实现是「发一条带 fullScreenIntent 的通知，由全屏页播声音」。
 * 问题在于 Android 14 起 `USE_FULL_SCREEN_INTENT` 默认只授予闹钟/通话类应用，
 * 没拿到时系统会把全屏意图**降级成普通横幅** —— 全屏页不启动，
 * 声音也就永远不响。用户看到的正是「只弹通知、没有闹铃」。
 *
 * 改成前台服务后，声音由服务自己播，**与全屏页是否能弹出解耦**：
 *  - 前台服务优先级高，国产 ROM 也不容易掐
 *  - 从精确闹钟（setAlarmClock）启动前台服务是 Android 12+ 明确允许的豁免
 *  - 全屏页只负责「好看、能点关闭」，弹不出来也照样有声音
 *
 * ## 声音
 *
 * 走 `USAGE_ALARM` 声道、循环播放系统闹铃音 —— 即使手机处于静音，
 * 闹铃声道通常仍然出声（这正是系统闹钟能叫醒人的原因）。
 */
class AlarmRingService : Service() {

    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRinging()
                return START_NOT_STICKY
            }
        }

        android.util.Log.i(TAG, "响铃服务启动: ${intent?.getStringExtra(AlarmReceiver.EXTRA_TITLE)}")

        val title = intent?.getStringExtra(AlarmReceiver.EXTRA_TITLE).orEmpty()
        val startTime = intent?.getLongExtra(AlarmReceiver.EXTRA_START_TIME, 0L) ?: 0L
        val location = intent?.getStringExtra(AlarmReceiver.EXTRA_LOCATION)
        val lead = intent?.getIntExtra(AlarmReceiver.EXTRA_LEAD_MINUTES, -1) ?: -1

        // 先 startForeground 再干活：Android 要求在收到 startForegroundService
        // 后 5 秒内调用，否则直接 ANR/崩溃
        startForeground(NOTIFICATION_ID, buildNotification(title, startTime, location, lead, intent))

        if (player == null) {
            acquireWakeLock()
            startSound()
        }

        // 全屏页能弹就弹（锁屏直接可见）；弹不出来也不影响声音
        runCatching {
            startActivity(
                Intent(this, com.unischedule.ui.reminder.AlarmRingActivity::class.java)
                    .putExtras(intent ?: Intent())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }

        return START_NOT_STICKY
    }

    private fun buildNotification(
        title: String,
        startTime: Long,
        location: String?,
        lead: Int,
        intent: Intent?
    ): Notification {
        val fullScreen = PendingIntent.getActivity(
            this, 100,
            Intent(this, com.unischedule.ui.reminder.AlarmRingActivity::class.java)
                .putExtras(intent ?: Intent())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 101,
            Intent(this, AlarmRingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, UniScheduleApp.CHANNEL_CLASS_REMINDER)
            .setSmallIcon(R.drawable.ic_nav_timetable)
            .setContentTitle(getString(R.string.reminder_notification_title, title))
            .setContentText(getString(R.string.alarm_ringing_text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreen)
            .setFullScreenIntent(fullScreen, true)
            .addAction(0, getString(R.string.alarm_ring_dismiss), stop)
            .build()
    }

    private fun startSound() {
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@AlarmRingService, alarmUri())
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
    }

    /** 逐级回退，保证一定有声音（精简 ROM 可能没有闹铃音）*/
    private fun alarmUri(): android.net.Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

    private fun acquireWakeLock() {
        wakeLock = runCatching {
            (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UniSchedule:alarm")
                .apply {
                    // 最多持有 5 分钟：用户一直不理会也不能永远占着
                    acquire(MAX_RING_MILLIS)
                }
        }.getOrNull()
    }

    private fun stopRinging() {
        runCatching {
            player?.stop()
            player?.release()
        }
        player = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        runCatching {
            player?.release()
        }
        player = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlarmRingService"

        /**
         * 响铃常驻通知的 id。**必须与 [AlarmReceiver.NOTIFICATION_ID] 错开** ——
         * 撞 id 会让后到的课堂提醒通知把"正在响铃"这条顶掉，
         * 用户看到的就是"响了一下就没了"。
         */
        const val NOTIFICATION_ID = 1001

        private const val MAX_RING_MILLIS = 5 * 60 * 1000L

        const val ACTION_STOP = "com.unischedule.action.STOP_RING"

        fun start(context: Context, source: Intent) {
            val intent = Intent(context, AlarmRingService::class.java).apply {
                putExtras(source)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    context.startForegroundService(intent)
                } catch (e: Exception) {
                    // 不能直接 catch ForegroundServiceStartNotAllowedException ——
                    // 它是 API 31 才有的类型，低版本上引用会引发验证问题。
                    // 用通用 Exception 兜住，行为一致：后台启动前台服务被拒。
                    // 此时通知渠道的闹铃音**仍然会响一声**（通知已发出），
                    // 只是没有循环响铃与全屏页。异常往上抛，由 AlarmReceiver 记入诊断。
                    android.util.Log.e(TAG, "后台启动前台服务被拒绝: ${e.javaClass.simpleName}: ${e.message}")
                    throw e
                }
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, AlarmRingService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
