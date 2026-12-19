package com.unischedule.ui.review

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.databinding.ActivityReviewSettingsBinding
import com.unischedule.databinding.DialogExamWeightsBinding
import com.unischedule.review.schedule.ExamWeights
import com.unischedule.review.ReviewSettings
import com.unischedule.review.lock.AppLockMonitorService
import com.unischedule.review.lock.AppLockServiceStatus
import com.unischedule.review.lock.AppLockSettings
import com.unischedule.review.lock.UsageAccess
import com.unischedule.review.lock.ReviewLockNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 复习设置（需求 9）。
 *
 * 每次改动**立刻落盘**（没有「保存」按钮）：这些开关都是即时生效的，
 * 多一步保存只会让用户忘记点。滑块拖动时只在 `fromUser` 时写，避免程序化设置反过来触发监听。
 */
class ReviewSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewSettingsBinding

    private lateinit var settings: ReviewSettings

    /** 应用锁的设置与应用锁分开存，互不干扰 */
    private lateinit var appLockSettings: AppLockSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        settings = ReviewSettings(this)
        appLockSettings = AppLockSettings(this)
        bindValues()
        bindListeners()
        refreshFullScreenHint()
        refreshOverlayHint()
        refreshAccessibilityHint()
    }

    override fun onResume() {
        super.onResume()
        // 用户可能刚从系统设置里授权回来，回来时要立刻反映新状态
        refreshFullScreenHint()
        refreshOverlayHint()
        refreshAccessibilityHint()
    }

    /**
     * 悬浮窗权限状态。
     *
     * `SYSTEM_ALERT_WINDOW` 在这里不是为了画悬浮窗，而是拿「后台启动 Activity」的豁免：
     * Android 10+ 默认禁止后台 startActivity，而这个权限在豁免名单里。
     * 有了它，亮屏广播就能直接把 [com.unischedule.ui.review.LockScreenReviewActivity]
     * 拉起来（实测 vivo 的锁屏窗口会把 fullScreenIntent 的页面压在下面，只有直接启动才行）。
     */
    private fun refreshOverlayHint() {
        val enabled = settings.lockEnhancedEnabled
        val granted = ReviewLockNotifier.canUseOverlay(this)
        binding.tvOverlayStatus.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.btnOverlaySettings.visibility =
            if (enabled && !granted) View.VISIBLE else View.GONE
        // ROM 说明只在「增强路径开着」时出现，避免设置页变成一堵字墙
        binding.tvRomNote.visibility = if (enabled) View.VISIBLE else View.GONE
        if (!enabled) return

        binding.tvOverlayStatus.text = getString(
            if (granted) R.string.review_setting_overlay_on else R.string.review_setting_overlay_off
        )
        binding.btnOverlaySettings.setOnClickListener { openOverlaySettings() }
    }

    private fun openOverlaySettings() {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        }.onFailure {
            // 个别 ROM 没有这个页面，退到应用详情页
            runCatching {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$packageName")
                    )
                )
            }
        }
    }

    /**
     * 「全屏通知」授权状态。
     *
     * Android 14+ 把 `USE_FULL_SCREEN_INTENT` 收紧成运行时能力：非闹钟/来电类应用默认被拒
     * （真机上 appops 里 `rejectTime` 会一直刷新）。而且**各家 ROM 对
     * `canUseFullScreenIntent()` 的实现并不一致**（vivo 上它可能返回 true，
     * 真正的投递却仍被拒），所以这里不做条件隐藏 ——
     * 只要开了锁屏复习，就一直显示这句说明 + 直达系统开关的按钮。
     * 宁可多一行提示，也不要让用户以为「开了就一定会弹整页」。
     */
    private fun refreshFullScreenHint() {
        val visible = settings.lockEnhancedEnabled
        binding.tvFullScreenStatus.visibility = if (visible) View.VISIBLE else View.GONE
        binding.btnFullScreenSettings.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return

        binding.tvFullScreenStatus.text = getString(R.string.review_setting_fullscreen_off)
        binding.btnFullScreenSettings.setOnClickListener { openFullScreenSettings() }
    }

    private fun openFullScreenSettings() {
        val opened = runCatching {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    android.net.Uri.parse("package:$packageName")
                )
            } else {
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        }.isSuccess

        if (!opened) {
            // 个别 ROM 没有这个页面，退到本应用的通知设置
            runCatching {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun bindValues() {
        val size = settings.sessionSize
        binding.tvSizeValue.text = getString(R.string.review_setting_size_value, size)
        // 滑块步长 5；存量值可能是任意整数，取最近的刻度显示（不反写设置）
        binding.sliderSize.value = ((size / 5f).roundToInt() * 5).toFloat().coerceIn(5f, 100f)

        binding.switchShuffle.isChecked = settings.shuffleOptions
        binding.switchFixedSeed.isChecked = settings.fixedSeed
        binding.switchLockBasic.isChecked = settings.lockReviewEnabled
        binding.switchLockEnhanced.isChecked = settings.lockEnhancedEnabled
        binding.switchLockDelay.isChecked = settings.lockDelayEnabled
        // 关掉基础路径时，增强路径没有意义（两者共用同一套调度与通知入口）
        binding.switchLockEnhanced.isEnabled = settings.lockReviewEnabled
    }

    private fun bindListeners() {
        binding.sliderSize.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            applySize(value.roundToInt())
        }
        binding.btnSizeMinus.setOnClickListener { applySize(settings.sessionSize - 5) }
        binding.btnSizePlus.setOnClickListener { applySize(settings.sessionSize + 5) }

        binding.switchShuffle.setOnCheckedChangeListener { _, checked ->
            settings.shuffleOptions = checked
        }
        binding.switchFixedSeed.setOnCheckedChangeListener { _, checked ->
            settings.fixedSeed = checked
        }
        binding.switchLockBasic.setOnCheckedChangeListener { _, checked ->
            settings.lockReviewEnabled = checked
            binding.switchLockEnhanced.isEnabled = checked
            if (!checked) {
                // 关掉基础路径 → 撤回正在展示的复习通知，避免「关了还弹」
                ReviewLockNotifier.cancel(this)
            } else {
                postLockNotification(showToast = false)
            }
        }
        binding.switchLockEnhanced.setOnCheckedChangeListener { _, checked ->
            settings.lockEnhancedEnabled = checked
            refreshFullScreenHint()
            refreshOverlayHint()
            if (checked && settings.lockReviewEnabled) postLockNotification(showToast = false)
        }

        binding.switchLockDelay.setOnCheckedChangeListener { _, checked ->
            settings.lockDelayEnabled = checked
            binding.tvLockDelaySeconds.isEnabled = checked
        }

        // 延迟秒数：点一下循环 1 / 2 / 3 / 5 / 8 秒
        binding.tvLockDelaySeconds.text = getString(
            R.string.review_setting_lock_delay_seconds, settings.lockDelaySeconds
        )
        binding.tvLockDelaySeconds.setOnClickListener {
            settings.lockDelaySeconds = when (settings.lockDelaySeconds) {
                1 -> 2
                2 -> 3
                3 -> 5
                5 -> 8
                else -> 1
            }
            binding.tvLockDelaySeconds.text = getString(
                R.string.review_setting_lock_delay_seconds, settings.lockDelaySeconds
            )
        }

        binding.btnTestLock.setOnClickListener { postLockNotification(showToast = true) }

        // ---- 应用锁 ----
        binding.switchAppLock.isChecked = appLockSettings.enabled
        binding.switchAppLockStrict.isChecked = appLockSettings.strict
        binding.switchAppLockStrict.isEnabled = appLockSettings.enabled

        binding.switchAppLock.setOnCheckedChangeListener { _, checked ->
            appLockSettings.enabled = checked
            binding.switchAppLockStrict.isEnabled = checked
            // 开启/关闭守门进程（前台服务）
            AppLockMonitorService.sync(this)
            if (checked && !AppLockServiceStatus.isReady(this)) {
                Toast.makeText(this, R.string.app_lock_need_setup, Toast.LENGTH_LONG).show()
            }
        }
        binding.switchAppLockStrict.setOnCheckedChangeListener { _, checked ->
            appLockSettings.strict = checked
        }
        binding.btnManageLockedApps.setOnClickListener {
            startActivity(Intent(this, AppLockAppsActivity::class.java))
        }
        binding.btnEnableAccessibility.setOnClickListener {
            AppLockServiceStatus.openOverlaySettings(this)
        }

        // ---- 按用量拦截 ----
        binding.switchUsageGate.isChecked = appLockSettings.usageGateEnabled
        binding.switchUsageGate.setOnCheckedChangeListener { _, checked ->
            appLockSettings.usageGateEnabled = checked
            refreshUsageHint()
        }
        binding.tvUsageStatus.setOnClickListener {
            // 点一下循环切换阈值：1 → 10 → 60 → 1 秒
            appLockSettings.usageGateSeconds = when (appLockSettings.usageGateSeconds) {
                1 -> 10
                10 -> 60
                else -> 1
            }
            refreshUsageHint()
        }
        binding.btnUsageAccess.setOnClickListener {
            UsageAccess.openSettings(this)
        }

        binding.btnExamWeights.setOnClickListener { showExamWeightsDialog() }

        // ---- 答错惩罚 ----
        binding.switchPenalty.isChecked = appLockSettings.penaltyEnabled
        binding.tvPenaltyMinutes.text = getString(
            R.string.app_lock_setting_penalty_minutes, appLockSettings.penaltyMinutes
        )
        binding.switchPenalty.setOnCheckedChangeListener { _, checked ->
            appLockSettings.penaltyEnabled = checked
            binding.tvPenaltyMinutes.isEnabled = checked
        }
        binding.tvPenaltyMinutes.setOnClickListener {
            // 循环：1 → 3 → 5 → 10 → 15 → 1 分钟
            appLockSettings.penaltyMinutes = when (appLockSettings.penaltyMinutes) {
                1 -> 3
                3 -> 5
                5 -> 10
                10 -> 15
                else -> 1
            }
            binding.tvPenaltyMinutes.text = getString(
                R.string.app_lock_setting_penalty_minutes, appLockSettings.penaltyMinutes
            )
        }

        // ---- B：连对解锁 ----
        binding.switchStreak.isChecked = appLockSettings.streakUnlockEnabled
        binding.tvStreakRequired.text = getString(
            R.string.app_lock_setting_streak_required, appLockSettings.streakRequired
        )
        binding.switchStreak.setOnCheckedChangeListener { _, checked ->
            appLockSettings.streakUnlockEnabled = checked
            binding.tvStreakRequired.isEnabled = checked
        }
        binding.tvStreakRequired.setOnClickListener {
            appLockSettings.streakRequired = when (appLockSettings.streakRequired) {
                1 -> 2
                2 -> 3
                else -> 1
            }
            binding.tvStreakRequired.text = getString(
                R.string.app_lock_setting_streak_required, appLockSettings.streakRequired
            )
        }

        // ---- 定时清空惩罚 ----
        binding.btnClearPenalty.setOnClickListener {
            appLockSettings.clearAllPenalties()
            Toast.makeText(this, R.string.app_lock_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 考试加权曲线：三档可调（步进 0.5，范围 0.5–5.0）。
     *
     * 「离考试越近越重」这件事本身是共识，但斜率因人而异：
     * 考前两周才开始冲的人可以把「两周内」调高，「3 天内」几乎不变；
     * 长期均匀推进的人则可以把三档都调平。
     */
    private fun showExamWeightsDialog() {
        val dialogBinding = DialogExamWeightsBinding.inflate(layoutInflater)
        var urgent = settings.examWeightUrgent
        var near = settings.examWeightNear
        var soon = settings.examWeightSoon

        fun render() {
            dialogBinding.tvUrgent.text = getString(R.string.exam_weight_value, urgent)
            dialogBinding.tvNear.text = getString(R.string.exam_weight_value, near)
            dialogBinding.tvSoon.text = getString(R.string.exam_weight_value, soon)
            dialogBinding.tvPreview.text = getString(
                R.string.exam_weight_preview, urgent, near, soon
            )
        }
        render()

        val step = ExamWeights.STEP
        dialogBinding.btnUrgentPlus.setOnClickListener {
            urgent = ExamWeights.clamp(urgent + step); render()
        }
        dialogBinding.btnUrgentMinus.setOnClickListener {
            urgent = ExamWeights.clamp(urgent - step); render()
        }
        dialogBinding.btnNearPlus.setOnClickListener {
            near = ExamWeights.clamp(near + step); render()
        }
        dialogBinding.btnNearMinus.setOnClickListener {
            near = ExamWeights.clamp(near - step); render()
        }
        dialogBinding.btnSoonPlus.setOnClickListener {
            soon = ExamWeights.clamp(soon + step); render()
        }
        dialogBinding.btnSoonMinus.setOnClickListener {
            soon = ExamWeights.clamp(soon - step); render()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.exam_weight_entry)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                settings.examWeightUrgent = urgent
                settings.examWeightNear = near
                settings.examWeightSoon = soon
                Toast.makeText(this, R.string.review_progress_saved, Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(R.string.exam_weight_reset) { _, _ ->
                settings.resetExamWeights()
                Toast.makeText(this, R.string.review_progress_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** 使用情况访问的授权状态 + 当前阈值 */
    private fun refreshUsageHint() {
        val granted = UsageAccess.isGranted(this)
        binding.tvUsageStatus.text = if (granted) {
            getString(R.string.app_lock_usage_status_on, appLockSettings.usageGateSeconds)
        } else {
            getString(R.string.app_lock_usage_status_off)
        }
        binding.btnUsageAccess.visibility = if (granted) View.GONE else View.VISIBLE
        binding.tvUsageStatus.isEnabled = appLockSettings.usageGateEnabled
    }
    /**
     * 应用锁的权限状态。
     *
     * 现在走「使用情况访问 + 悬浮窗」，**不再依赖无障碍**：
     * - 使用情况访问：判断当前前台是哪个应用；
     * - 悬浮窗：Android 10+ 后台启动 Activity 的豁免凭证。
     */
    private fun refreshAccessibilityHint() {
        val overlay = AppLockServiceStatus.canDrawOverlay(this)
        val usage = AppLockServiceStatus.hasUsageAccess(this)
        binding.tvAccessibilityStatus.text = when {
            overlay && usage -> getString(R.string.app_lock_setting_service_on)
            else -> getString(R.string.app_lock_setting_service_off)
        }
        binding.btnEnableAccessibility.visibility = if (overlay) View.GONE else View.VISIBLE
        refreshUsageHint()
    }

    private fun applySize(value: Int) {
        val clamped = value.coerceIn(5, 100)
        settings.sessionSize = clamped
        binding.tvSizeValue.text = getString(R.string.review_setting_size_value, clamped)
        val snapped = ((clamped / 5f).roundToInt() * 5).toFloat().coerceIn(5f, 100f)
        if (binding.sliderSize.value != snapped) binding.sliderSize.value = snapped
    }

    private fun postLockNotification(showToast: Boolean) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 用户主动点「立即发一条」时，直接以整页形式展示（他要看的就是这个）
                    ReviewLockNotifier.post(this@ReviewSettingsActivity, forceFullScreen = true)
                }.getOrDefault(ReviewLockNotifier.PostResult.FAILED)
            }
            if (!showToast) return@launch

            val messageRes = when (result) {
                ReviewLockNotifier.PostResult.POSTED ->
                    // 投递成功也分两种：能不能真的全屏盖在锁屏上，是系统说了算
                    if (ReviewLockNotifier.canUseFullScreenIntent(this@ReviewSettingsActivity)) {
                        R.string.review_setting_lock_posted
                    } else {
                        R.string.review_setting_lock_posted_no_fullscreen
                    }

                ReviewLockNotifier.PostResult.DISABLED -> R.string.review_lock_reason_disabled
                ReviewLockNotifier.PostResult.NO_PERMISSION -> R.string.review_lock_reason_permission
                ReviewLockNotifier.PostResult.EMPTY_BANK -> R.string.review_lock_reason_empty
                ReviewLockNotifier.PostResult.NONE_DUE -> R.string.review_lock_reason_none_due
                ReviewLockNotifier.PostResult.FAILED -> R.string.error_unexpected
            }
            Toast.makeText(this@ReviewSettingsActivity, messageRes, Toast.LENGTH_LONG).show()
        }
    }
}
