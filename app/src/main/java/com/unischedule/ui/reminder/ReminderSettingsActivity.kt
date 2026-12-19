package com.unischedule.ui.reminder

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.databinding.ActivityReminderSettingsBinding
import com.unischedule.reminder.ReminderMode
import com.unischedule.reminder.ReminderScheduler
import com.unischedule.reminder.ReminderStore
import kotlinx.coroutines.launch

/**
 * 上课提醒设置：四种模式 + 自定义提前时间 + 测试提醒。
 *
 * 改动即生效（选完立刻重排闹钟），没有「保存」按钮 ——
 * 设置类页面最忌讳改了以为生效、其实忘了按保存。
 */
class ReminderSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReminderSettingsBinding
    private lateinit var store: ReminderStore

    /** 每种模式对应的单选钮 */
    private val modeButtons = LinkedHashMap<ReminderMode, RadioButton>()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 拒绝也照样保存模式 —— 只是看不到通知，下次进来再提示 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReminderSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        store = ReminderStore(this)

        buildModeRadioGroup()
        buildLeadSpinner()
        render()

        binding.radioModes.setOnCheckedChangeListener { _, checkedId ->
            val mode = modeButtons.entries.firstOrNull { it.value.id == checkedId }?.key
                ?: return@setOnCheckedChangeListener
            onModeChanged(mode)
        }

        binding.btnTest.setOnClickListener { sendTestNotification() }
    }

    override fun onResume() {
        super.onResume()
        // 从系统设置页返回时状态会变，每次回来重画一遍
        renderGuardRows()
    }

    /**
     * 「让闹钟真的响起来」三行状态。
     *
     * 这三项是「通知横幅」与「真的闹钟」之间的分水岭：
     *  - 通知权限：没有就完全看不见
     *  - 电池优化豁免：没有的话 Doze 会把闹钟推迟到维护窗口，上课提醒晚十几分钟
     *  - 全屏响铃：Android 14 起默认只给闹钟/通话类应用，不申请就只剩横幅
     *
     * 每行都可点，直接跳到对应的系统设置页。
     */
    private fun renderGuardRows() {
        val rows = binding.guardRows
        rows.removeAllViews()

        val pm = packageManager
        val notificationsOn = NotificationManagerCompat.from(this).areNotificationsEnabled()

        val ignoringBattery = runCatching {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                .isIgnoringBatteryOptimizations(packageName)
        }.getOrDefault(false)

        val fullScreenOk = if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
                    .canUseFullScreenIntent()
            }.getOrDefault(false)
        } else {
            true // API 34 以下没有这个限制
        }

        addGuardRow(
            title = getString(R.string.guard_notification),
            desc = getString(R.string.guard_notification_desc),
            ok = notificationsOn
        ) {
            if (Build.VERSION.SDK_INT >= 33) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openAppNotificationSettings()
            }
        }

        addGuardRow(
            title = getString(R.string.guard_battery),
            desc = getString(R.string.guard_battery_desc),
            ok = ignoringBattery
        ) {
            requestIgnoreBatteryOptimizations()
        }

        addGuardRow(
            title = getString(R.string.guard_fullscreen),
            desc = getString(R.string.guard_fullscreen_desc),
            ok = fullScreenOk
        ) {
            openFullScreenIntentSettings()
        }

        // 精确闹钟：Android 12+ 的关键权限。拿不到就退化成非精确闹钟，
        // 在省电策略下会被推迟很久 —— 这是「打开 App 才看到通知」的头号原因
        val exactOk = com.unischedule.reminder.AlarmCompat.canScheduleExactAlarms(this)
        addGuardRow(
            title = getString(R.string.guard_exact),
            desc = getString(R.string.guard_exact_desc),
            ok = exactOk
        ) {
            openExactAlarmSettings()
        }

        // 诊断：把「排了几条、下一条什么时候」摆出来，
        // 用户不必靠等（或者不响）来判断
        addDiagnosticRow()
    }

    private fun addDiagnosticRow() {
        // 诊断文案是异步算出来的（要查库），先放占位再回填
        val diag = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(14), 0, 0)
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        binding.guardRows.addView(diag)
        lifecycleScope.launch {
            val (count, next) = ReminderScheduler.pendingSummary(this@ReminderSettingsActivity)
            val nextText = next?.let { when (val d = it - System.currentTimeMillis()) {
                // 显示"还有多久"而不是光一个时刻：用户判断"到底排上没有"
                // 靠的是"下一次是不是马上就要到了"，绝对时刻还得自己心算
                in 0..86_400_000L -> "${(d / 60_000L).coerceAtLeast(0)} 分钟后"
                else -> java.time.Instant.ofEpochMilli(it)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm"))
            } } ?: getString(R.string.guard_none_scheduled)
            diag.text = getString(R.string.guard_diag, count, nextText)
        }

        // 排程档位：被降级了必须让用户看见，否则"不打开 App 就不响"无从解释。
        //
        // 这一行不能用 lastTier 直接显示：那一轮重排可能是几天前跑的，
        // 期间用户可能已经改过精确闹钟权限。所以以**当前权限状态**为准，
        // lastTier 仅作为"权限看起来没问题、实际仍被 ROM 拒"的补充证据。
        val tierRow = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
        }
        binding.guardRows.addView(tierRow)
        lifecycleScope.launch {
            val exactOk = com.unischedule.reminder.AlarmCompat.canScheduleExactAlarms(this@ReminderSettingsActivity)
            val observed = ReminderScheduler.lastTier

            val text = when {
                // 权限现在没有 → 排出来的一定是非精确档，直接按最坏情况显示
                !exactOk -> getString(R.string.guard_tier_inexact)
                // 权限有、但上一轮实测掉档 → 说明本机 ROM 拒了系统闹钟接口
                observed == com.unischedule.reminder.AlarmTier.EXACT_ALLOW_IDLE ->
                    getString(R.string.guard_tier_exact_idle)
                observed == com.unischedule.reminder.AlarmTier.INEXACT ->
                    getString(R.string.guard_tier_inexact)
                else -> getString(R.string.guard_tier_alarm_clock)
            }
            val degraded = !exactOk ||
                observed == com.unischedule.reminder.AlarmTier.INEXACT
            tierRow.text = text
            tierRow.setTextColor(
                if (degraded) 0xFFC62828.toInt()
                else resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
            )
        }

        // 事件落盘诊断：闹钟上次响的时刻 / 响铃服务是否被系统拒绝 / 渠道状态
        val fireLog = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        binding.guardRows.addView(fireLog)
        lifecycleScope.launch {
            fireLog.text = buildFireLogText()
        }

        // 真闹钟自测：1 分钟后用**完全相同的路径**（setAlarmClock → AlarmReceiver）
        // 响一次。它响不响，直接区分「排程逻辑有问题」和「系统在拦你」
        binding.guardRows.addView(
            com.google.android.material.button.MaterialButton(this).apply {
                text = getString(R.string.guard_test_alarm)
                textSize = 13f
                setOnClickListener { scheduleTestAlarm() }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )

        binding.guardRows.addView(TextView(this).apply {
            text = getString(R.string.guard_rom_hint)
            textSize = 11f
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
    }

    /** 排一个 1 分钟后的真闹钟，走与课程提醒完全相同的代码路径 */
    private fun scheduleTestAlarm() {
        val fireAt = System.currentTimeMillis() + 60_000L
        val intent = Intent(this, com.unischedule.reminder.AlarmReceiver::class.java).apply {
            putExtra(com.unischedule.reminder.AlarmReceiver.EXTRA_TITLE, getString(R.string.guard_test_alarm_title))
            putExtra(com.unischedule.reminder.AlarmReceiver.EXTRA_START_TIME, fireAt)
            putExtra(com.unischedule.reminder.AlarmReceiver.EXTRA_LOCATION, "")
            putExtra(com.unischedule.reminder.AlarmReceiver.EXTRA_LEAD_MINUTES, 0)
        }
        val pi = PendingIntent.getBroadcast(
            this, TEST_ALARM_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
        // 与真实提醒走同一个 AlarmSetter：档位降级只在真正的排程路径上发生，
        // 自测若自己写一套 setAlarmClock，就会"自测通过、真提醒不响"（误导）
        val tier = com.unischedule.reminder.AlarmSetter.schedule(
            alarmManager = am,
            spec = com.unischedule.reminder.ReminderPolicy.ReminderSpec(
                eventId = 0L,
                title = getString(R.string.guard_test_alarm_title),
                startTime = fireAt,
                location = null,
                fireAt = fireAt,
                leadMinutes = 0
            ),
            pi = pi,
            iconIntent = null
        )
        toast(getString(R.string.guard_test_alarm_scheduled) + " · " + tier.name)
    }

    /** 从落盘日志组装诊断文案 —— 用户不装 ADB 也能看懂问题出在哪一环 */
    private fun buildFireLogText(): String {
        val sb = StringBuilder()
        val log = getSharedPreferences("alarm_fire_log", MODE_PRIVATE)

        val lastFire = log.getLong(com.unischedule.reminder.AlarmReceiver.KEY_LAST_FIRE, 0L)
        sb.append("上次闹钟触发：").append(
            if (lastFire > 0) {
                java.time.Instant.ofEpochMilli(lastFire)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm:ss"))
            } else {
                getString(R.string.guard_never_fired)
            }
        )

        val fgsError = log.getString(com.unischedule.reminder.AlarmReceiver.KEY_LAST_FGS_ERROR, null)
        if (fgsError != null) {
            sb.append("\n").append(getString(R.string.guard_fgs_blocked, fgsError))
        }

        // 通知渠道的真实状态：重要性被降级或铃声被摘掉都会在这里现形
        val channel = runCatching {
            (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
                .getNotificationChannel(UniScheduleApp.CHANNEL_CLASS_REMINDER)
        }.getOrNull()
        if (channel != null) {
            sb.append("\n渠道级别：").append(
                when (channel.importance) {
                    android.app.NotificationManager.IMPORTANCE_HIGH -> "高（会响铃+横幅）"
                    android.app.NotificationManager.IMPORTANCE_DEFAULT -> "中（可能不响）"
                    android.app.NotificationManager.IMPORTANCE_LOW -> "低（静默）"
                    android.app.NotificationManager.IMPORTANCE_MIN -> "最低（静默）"
                    else -> "已关闭"
                }
            )
            sb.append(" · 铃声：").append(
                if (channel.sound != null) "已设置" else "无（这就是不响的原因）"
            )
        }
        return sb.toString()
    }

    private fun openExactAlarmSettings() {
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
        }.onFailure { openAppNotificationSettings() }
    }

    private fun addGuardRow(title: String, desc: String, ok: Boolean, onFix: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
        })
        textCol.addView(TextView(this).apply {
            text = desc
            textSize = 11f
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
        })
        row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (ok) {
            row.addView(TextView(this).apply {
                text = getString(R.string.guard_ok)
                textSize = 13f
                setTextColor(0xFF2E7D32.toInt())
            })
        } else {
            row.addView(com.google.android.material.button.MaterialButton(this).apply {
                text = getString(R.string.guard_enable)
                textSize = 12f
                minWidth = 0
                setOnClickListener { onFix() }
            })
        }
        binding.guardRows.addView(row)
    }

    private fun openAppNotificationSettings() {
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    /** 直接弹系统的「是否允许忽略电池优化」对话框，比让用户自己去翻设置快得多 */
    private fun requestIgnoreBatteryOptimizations() {
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
        }.onFailure {
            // 个别 ROM 没有这个 action，退回电池优化列表页
            runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun openFullScreenIntentSettings() {
        if (Build.VERSION.SDK_INT < 34) return
        runCatching {
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                    .setData(android.net.Uri.parse("package:$packageName"))
            )
        }.onFailure { openAppNotificationSettings() }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun buildModeRadioGroup() {
        val group = binding.radioModes
        group.removeAllViews()

        addModeButton(group, ReminderMode.NONE,
            R.string.reminder_mode_none, R.string.reminder_mode_none_desc)
        addModeButton(group, ReminderMode.FIRST_OF_SESSION,
            R.string.reminder_mode_first, R.string.reminder_mode_first_desc)
        addModeButton(group, ReminderMode.EVERY_CLASS,
            R.string.reminder_mode_every, R.string.reminder_mode_every_desc)
        addModeButton(group, ReminderMode.CUSTOM,
            R.string.reminder_mode_custom, R.string.reminder_mode_custom_desc)
    }

    private fun addModeButton(
        group: RadioGroup,
        mode: ReminderMode,
        titleRes: Int,
        descRes: Int
    ) {
        // 两行样式：主标签 + 说明小字，全部用代码构建（与步骤条同理，四份 XML 不如一份循环）
        val radio = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(titleRes)
            textSize = 15f
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, dp(10), 0, 0)
            buttonTintList = android.content.res.ColorStateList.valueOf(
                resolveAttr(com.google.android.material.R.attr.colorPrimary)
            )
        }
        val desc = android.widget.TextView(this).apply {
            text = getString(descRes)
            textSize = 12f
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(dp(36), 0, 0, dp(10))
        }
        group.addView(radio)
        group.addView(desc)
        modeButtons[mode] = radio
    }

    private fun buildLeadSpinner() {
        val minutes = intArrayOf(5, 10, 15, 20, 30, 45, 60)
        binding.spinnerLead.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            minutes.map { getString(R.string.reminder_minutes_fmt, it) }
        )
        binding.spinnerLead.setSelection(minutes.indexOf(store.leadMinutes).coerceAtLeast(0))

        // Spinner 的首次回调**不是用户操作**：setSelection 的效果会在第一次布局时
        // 才通过 onItemSelected 发出来。不区分的话，每次进这个页面都会白跑一次
        // 全量重排（旧版 cancelAll 还会因此创建几千个 PendingIntent，直接把手机拖垮）。
        var userPicked = false
        binding.spinnerLead.onItemSelectedListener = object :
            android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long
            ) {
                if (!userPicked) {
                    userPicked = true
                    return
                }
                store.leadMinutes = minutes[pos]
                // 全局提前时间影响「第一节课」与「每节课」两种模式，改了就重排
                if (store.mode != ReminderMode.NONE && store.mode != ReminderMode.CUSTOM) {
                    applySettings()
                }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private fun render() {
        modeButtons.getValue(store.mode).isChecked = true
        renderLeadRow(store.mode)
    }

    /** 提前时间行：全局模式显示下拉；自定义模式换成说明文字 */
    private fun renderLeadRow(mode: ReminderMode) {
        binding.leadRow.visibility = when (mode) {
            ReminderMode.NONE -> View.GONE
            ReminderMode.FIRST_OF_SESSION, ReminderMode.EVERY_CLASS -> View.VISIBLE
            ReminderMode.CUSTOM -> View.GONE
        }
        binding.tvCustomNote.visibility =
            if (mode == ReminderMode.CUSTOM) View.VISIBLE else View.GONE
    }

    private fun onModeChanged(mode: ReminderMode) {
        store.mode = mode
        renderLeadRow(mode)

        // 非「不加闹铃」时需要通知权限；没有就申请（拒绝不阻断，模式照样存）
        if (mode != ReminderMode.NONE &&
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        applySettings()
    }

    /** 重排闹钟并告知结果 */
    private fun applySettings() {
        lifecycleScope.launch {
            val count = ReminderScheduler.reschedule(applicationContext)
            toast(
                if (store.mode == ReminderMode.NONE) {
                    getString(R.string.reminder_all_off)
                } else {
                    getString(R.string.reminder_scheduled, count)
                }
            )
        }
    }

    /**
     * 发一条即时测试通知 —— 让用户当场确认通知渠道、权限、横幅都正常。
     *
     * **用真实的提前时间渲染正文**（而不是一句固定的「这是测试」）：
     * 用户点一下就确切知道「15 分钟」这条提醒长什么样，
     * 也能一眼看出当前选的提前时间是不是自己想要的。
     */
    private fun sendTestNotification() {
        val app = application as UniScheduleApp
        val lead = when (store.mode) {
            ReminderMode.NONE -> null
            ReminderMode.CUSTOM -> null // 自定义模式逐课设置，这里没有「统一值」可展示
            else -> store.leadMinutes
        }
        val body = if (lead != null) {
            getString(
                R.string.reminder_notification_body_lead,
                TEST_TIME, getString(R.string.reminder_lead_minutes, lead), TEST_LOCATION
            )
        } else {
            getString(R.string.reminder_test_body)
        }

        val notification = androidx.core.app.NotificationCompat.Builder(this, UniScheduleApp.CHANNEL_CLASS_REMINDER)
            .setSmallIcon(R.drawable.ic_nav_timetable)
            .setContentTitle(getString(R.string.reminder_test_title))
            .setContentText(body)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            NotificationManagerCompat.from(this).notify(2002, notification)
        } else {
            toast(getString(R.string.reminder_need_notification_permission))
        }
    }

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    private companion object {
        /** 测试通知里的示例时间与地点，与真实提醒用同一套文案模板 */
        const val TEST_TIME = "10:10"
        const val TEST_LOCATION = " · 2号教学楼20小(5层)"

        /** 自测闹钟的 requestCode，避开课程提醒（0~4095）与待办（5000+）的段 */
        const val TEST_ALARM_CODE = 9001
    }
}
