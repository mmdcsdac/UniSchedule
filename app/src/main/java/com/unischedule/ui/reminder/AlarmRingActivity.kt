package com.unischedule.ui.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.unischedule.R
import com.unischedule.databinding.ActivityAlarmRingBinding
import com.unischedule.reminder.AlarmReceiver
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 全屏响铃页 —— 上课提醒的「闹铃」形态。
 *
 * 通知到达时通过 fullScreenIntent 拉起本页（锁屏也能全屏展示），
 * 用系统闹铃音循环播放，直到用户关闭或稍后提醒。
 * 这就是第三方应用能达到的「最像系统闹钟」的体验 ——
 * 系统时钟 App 的闹铃没有公开 API，任何第三方都只能做到这个程度。
 */
class AlarmRingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlarmRingBinding
    private val title: String? get() = intent.getStringExtra(AlarmReceiver.EXTRA_TITLE)
    private val startTime: Long get() = intent.getLongExtra(AlarmReceiver.EXTRA_START_TIME, 0L)
    private val location: String? get() = intent.getStringExtra(AlarmReceiver.EXTRA_LOCATION)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 锁屏亮屏：闹铃必须在锁屏上直接可见可操作。
        // setShowWhenLocked / setTurnScreenOn 是 API 27 才有的方法，
        // 低版本上不调用（清单里对应的 Activity 属性会兜底）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        )

        binding = ActivityAlarmRingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val timeText = if (startTime > 0) {
            Instant.ofEpochMilli(startTime).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            ""
        }

        binding.tvRingTitle.text = getString(R.string.alarm_ring_title, title.orEmpty())
        binding.tvRingTime.text = timeText
        binding.tvRingLocation.text = location?.takeIf { it.isNotBlank() } ?: ""

        // 与通知栏一致：写清还有多久上课，数字与用户设置的提前时间相同
        val lead = intent.getIntExtra(AlarmReceiver.EXTRA_LEAD_MINUTES, -1)
        binding.tvRingLead.text = when {
            lead < 0 -> ""
            lead == 0 -> getString(R.string.reminder_lead_now)
            else -> getString(R.string.reminder_lead_minutes, lead)
        }
        binding.btnDismiss.setOnClickListener { dismiss() }
        binding.btnSnooze.setOnClickListener { snooze() }

        // 声音由 AlarmRingService 负责播放 —— 本页只做界面。
        // 两处都播会变成双重奏，而且服务那条路径才是「全屏页弹不出来时
        // 仍然有声音」的保证。
    }

    private fun dismiss() {
        // 声音现在由前台服务负责，关闭时一并停掉
        com.unischedule.reminder.AlarmRingService.stop(this)
        finish()
    }

    /** 5 分钟后再响一次：同样的内容重新排一个闹铃 */
    private fun snooze() {
        val delay = 5 * 60_000L
        val fireAt = System.currentTimeMillis() + delay
        val intent = Intent(this, AlarmReceiver::class.java).apply {
            putExtra(AlarmReceiver.EXTRA_TITLE, title)
            putExtra(AlarmReceiver.EXTRA_START_TIME, startTime)
            putExtra(AlarmReceiver.EXTRA_LOCATION, location)
            // 推迟 5 分钟后，提前量就变成 5 分钟 —— 文案要跟着变，
            // 否则会显示「还有 30 分钟」而实际只剩 5 分钟
            putExtra(AlarmReceiver.EXTRA_LEAD_MINUTES, (delay / 60_000L).toInt())
        }
        val pi = PendingIntent.getBroadcast(
            this, REQUEST_SNOOZE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        if (com.unischedule.reminder.AlarmCompat.canScheduleExactAlarms(this)) {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(fireAt, null), pi)
        } else {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi)
        }
        com.unischedule.reminder.AlarmRingService.stop(this)
        android.widget.Toast.makeText(
            this, getString(R.string.alarm_ring_snoozed, delay / 60_000), android.widget.Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    private companion object {
        const val REQUEST_SNOOZE = 2003
    }
}
