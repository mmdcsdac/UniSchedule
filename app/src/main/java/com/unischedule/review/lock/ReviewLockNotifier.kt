package com.unischedule.review.lock

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.review.ReviewRepository
import com.unischedule.review.ReviewSettings
import com.unischedule.ui.MainActivity
import com.unischedule.ui.review.LockScreenReviewActivity

/**
 * 锁屏复习的投递器：**锁屏上直接弹出可操作的复习页**，通知作为兜底。
 *
 * ## 两条路径
 *
 * - 增强路径（默认开）：通知挂 `fullScreenIntent` → 手机处于锁屏时，
 *   [LockScreenReviewActivity] 直接盖在锁屏上（可左右滑动切题、点选答案）。
 *   这条路径必须用**高重要性**渠道（[UniScheduleApp.CHANNEL_REVIEW_LOCK]，静音），
 *   低重要性渠道上的 fullScreenIntent 只会变成一条横幅。
 * - 基础路径：通知 RemoteViews 一屏两选，点选即答。锁屏被系统限制、
 *   full-screen 权限没给、或用户没锁屏时，都退到这条。
 *
 * ## 平台限制（要如实说明）
 *
 * Android 14+ 对 `USE_FULL_SCREEN_INTENT` 收紧了：非闹钟/来电类应用可能拿不到，
 * vivo 还额外有「后台弹出界面」开关。拿不到时不会报错，只会降级成通知 ——
 * 所以设置页有这个能力的状态提示，而不是假装全屏一定成功。
 *
 * ## 为什么不在每次亮屏时都弹
 *
 * 那会变成骚扰。这里只在两个时机投递：WorkManager 周期（默认 2 小时一次）
 * 和用户在设置页点「立即发一条」。
 */
object ReviewLockNotifier {

    /** 与其他通知错开的 id（上课 1002 / 响铃 1001 / 待办 2003） */
    const val NOTIFICATION_ID = 3001

    const val EXTRA_QUESTION_ID = "extra_review_question_id"
    const val EXTRA_CHOICE = "extra_review_choice"
    const val EXTRA_CORRECT_INDEX = "extra_review_correct_index"
    const val EXTRA_SELECTED_TEXT = "extra_review_selected_text"
    const val EXTRA_SEED = "extra_review_seed"

    /** 投递结果 —— 设置页按这个给出**准确**的原因，而不是笼统一句「没有可用题库」 */
    enum class PostResult {
        /** 已投递（锁屏时全屏弹出，否则通知） */
        POSTED,

        /** 锁屏复习开关关着 */
        DISABLED,

        /** 没有通知权限（API 33+） */
        NO_PERMISSION,

        /** 题库里没有能出锁屏题的题目（空库 / 全是知识卡） */
        EMPTY_BANK,

        /** 有题，但今天都还没到期 */
        NONE_DUE,

        /** 其他异常（构建 RemoteViews / notify 失败） */
        FAILED
    }

    /**
     * @param forceFullScreen 明确要求「这次要以整页形式弹出」。
     *        亮屏触发和设置页的测试按钮都传 true —— 它们本身就代表「用户此刻会看屏幕」。
     */
    suspend fun post(context: Context, forceFullScreen: Boolean = false): PostResult {
        val appContext = context.applicationContext
        val settings = ReviewSettings(appContext)
        if (!settings.lockReviewEnabled) return PostResult.DISABLED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return PostResult.NO_PERMISSION
        }

        // 排除最近出现过的题：不然「不答、直接关掉」下一次亮屏还是同一道。
        val recentBefore = settings.recentLockQuestionIds
        android.util.Log.i(TAG, "投递前 排除=$recentBefore")
        val prompt = when (
            val state = ReviewRepository.of(appContext).lockPromptState(
                recentIds = recentBefore
            )
        ) {
            LockPromptState.EmptyBank -> return PostResult.EMPTY_BANK
            LockPromptState.NoneDue -> return PostResult.NONE_DUE
            is LockPromptState.Ready -> state.prompt
        }

        return try {
            notify(appContext, settings, prompt, forceFullScreen)
            // 记住这一道，下次轮转时避开
            settings.rememberLockQuestion(prompt.questionId)
            android.util.Log.i(
                TAG,
                "投递成功 questionId=${prompt.questionId} 排除=${settings.recentLockQuestionIds}"
            )
            PostResult.POSTED
        } catch (e: Exception) {
            android.util.Log.e(TAG, "锁屏复习通知投递失败", e)
            PostResult.FAILED
        }
    }

    fun cancel(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context.applicationContext).cancel(NOTIFICATION_ID)
        }
    }

    // ==================== 构建 ====================

    private fun notify(
        context: Context,
        settings: ReviewSettings,
        prompt: LockPrompt,
        forceFullScreen: Boolean
    ) {
        val enhanced = settings.lockEnhancedEnabled
        // 只有「用户此刻正在看屏幕」才整页弹出。
        // 关键：必须查 PowerManager.isInteractive（屏幕真的亮着），**不能**只靠
        // isKeyguardLocked —— 屏幕熄灭时 keyguard 也是 locked，旧写法让 2 小时周期任务
        // 在黑屏状态下挂上 fullScreenIntent，系统直接把屏幕点亮，就是「突然亮屏弹卡」的根因。
        // 周期任务屏幕没亮 → 只发普通通知，绝不点亮屏幕。
        val fullScreen = screenOnPolicy(
            enhanced = enhanced,
            canUseFullScreenIntent = canUseFullScreenIntent(context),
            screenOn = isScreenOn(context),
            forceFullScreen = forceFullScreen,
            keyguardLocked = isKeyguardLocked(context)
        )

        // 把「通知里宣布的这道题」带进整页，保证点开看到的是同一道
        val reviewIntent = activityIntent(context, prompt.questionId)
        // 点通知主体：增强开就进锁屏复习页；否则回主页（基础路径只要点选项就够了）
        val contentIntent = if (enhanced) reviewIntent else homeIntent(context)

        val views = RemoteViews(context.packageName, R.layout.notification_review_lock).apply {
            setTextViewText(
                R.id.tvNotifCourse,
                context.getString(R.string.review_lock_course, prompt.course)
            )
            setTextViewText(R.id.tvNotifStem, prompt.stem)
            setTextViewText(
                R.id.tvNotifOptionA,
                context.getString(R.string.review_lock_option, "A", prompt.optionA)
            )
            setTextViewText(
                R.id.tvNotifOptionB,
                context.getString(R.string.review_lock_option, "B", prompt.optionB)
            )
            setTextViewText(
                R.id.tvNotifHint,
                context.getString(
                    if (enhanced) R.string.review_lock_hint_open else R.string.review_lock_hint
                )
            )

            setOnClickPendingIntent(R.id.tvNotifOptionA, answerIntent(context, prompt, 0))
            setOnClickPendingIntent(R.id.tvNotifOptionB, answerIntent(context, prompt, 1))
            setOnClickPendingIntent(R.id.tvNotifHint, contentIntent)
        }

        val builder = NotificationCompat.Builder(
            context,
            if (enhanced) UniScheduleApp.CHANNEL_REVIEW_LOCK else UniScheduleApp.CHANNEL_SYNC
        )
            .setSmallIcon(R.drawable.ic_schedule)
            .setContentTitle(context.getString(R.string.review_lock_title))
            .setContentText(prompt.stem)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .setPriority(
                if (enhanced) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW
            )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setOngoing(false)
            .setAutoCancel(false)
            // **不能设 onlyAlertOnce**：同一 id 的重复通知若「只提醒一次」，
            // 系统不会再触发 fullScreenIntent —— 表现就是「第一次弹了，之后亮屏都不弹」。
            .setOnlyAlertOnce(false)
            // 锁屏上要能看见题干与选项：默认 VISIBILITY_PRIVATE 在部分 ROM 上会遮住内容
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(contentIntent)

        if (fullScreen) {
            // 关键的一行：锁屏时系统直接把复习页盖在锁屏上，用户不用先点通知
            builder.setFullScreenIntent(reviewIntent, true)
        }

        // 先撤掉上一条再发：同 id 的「更新」不会重新触发全屏意图，
        // 只有先 cancel 再 notify，系统才当成一条新通知处理。
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build())
    }

    /**
     * 锁屏复习页的 PendingIntent。
     *
     * `FLAG_ACTIVITY_NEW_TASK` 必须加：从通知/服务（非 Activity 上下文）拉起 Activity 时需要。
     * 题目 id 一并带过去 —— 整页要展示的正是通知上写的那道题。
     */
    private fun activityIntent(context: Context, questionId: String?): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_REVIEW_PAGE,
            Intent(context, LockScreenReviewActivity::class.java)
                .putExtra(LockScreenReviewActivity.EXTRA_QUESTION_ID, questionId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun homeIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_CONTENT,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /**
     * 选项点击 → 广播给 [LockAnswerReceiver]。
     *
     * requestCode 必须按「题目 + 选项」区分：两个选项若共用一个 requestCode，
     * 后建的 PendingIntent 会把前一个覆盖掉，用户永远只能点到 B。
     */
    private fun answerIntent(context: Context, prompt: LockPrompt, choice: Int): PendingIntent {
        val selectedText = if (choice == 0) prompt.optionA else prompt.optionB
        val intent = Intent(context, LockAnswerReceiver::class.java).apply {
            putExtra(EXTRA_QUESTION_ID, prompt.questionId)
            putExtra(EXTRA_CHOICE, choice)
            putExtra(EXTRA_CORRECT_INDEX, prompt.correctIndex)
            putExtra(EXTRA_SELECTED_TEXT, selectedText)
            putExtra(EXTRA_SEED, prompt.seed)
        }
        val requestCode = (prompt.questionId.hashCode() * 2) + choice
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ==================== 平台能力 ====================

    /** 现在是不是锁屏状态（决定要不要挂 fullScreenIntent，避免用户正在用手机时被整页盖住） */
    fun isKeyguardLocked(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        manager.isKeyguardLocked
    }.getOrDefault(false)

    /** 屏幕是否真的亮着。fullScreenIntent 会点亮屏幕，所以黑屏时必须只发普通通知。 */
    fun isScreenOn(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        manager.isInteractive
    }.getOrDefault(false)

    /**
     * 是否允许挂 fullScreenIntent 的纯函数判定，供单测直接验证真值表。
     * 屏幕灭 = 永远不允许，无论是不是锁屏、是不是强制整页。
     */
    internal fun screenOnPolicy(
        enhanced: Boolean,
        canUseFullScreenIntent: Boolean,
        screenOn: Boolean,
        forceFullScreen: Boolean,
        keyguardLocked: Boolean
    ): Boolean = enhanced && canUseFullScreenIntent && screenOn &&
        (forceFullScreen || keyguardLocked)

    /**
     * 有没有「悬浮窗」权限（`SYSTEM_ALERT_WINDOW`，特殊权限，需用户手动开）。
     *
     * 它的作用不是真的画一个悬浮窗，而是拿到**后台启动 Activity 的豁免**：
     * Android 10+ 禁止后台 startActivity，但这个权限在豁免名单里。
     * 拿到之后，亮屏广播就能直接把锁屏复习页拉起来，不用再依赖 fullScreenIntent
     * （后者会被 vivo 的锁屏窗口压在下面）。
     */
    fun canUseOverlay(context: Context): Boolean = runCatching {
        android.provider.Settings.canDrawOverlays(context)
    }.getOrDefault(false)

    /**
     * 能不能用全屏意图（API 34+ 才可查询）。
     *
     * 低版本没有这个限制，直接返回 true；34+ 由系统按「闹钟/来电」类别授予，
     * 拿不到就退化成通知横幅 —— 不报错，也不假装成功。
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.canUseFullScreenIntent()
        }.getOrDefault(false)
    }

    private const val REQUEST_REVIEW_PAGE = 7200
    private const val REQUEST_CONTENT = 7100
    private const val TAG = "ReviewLockNotifier"
}
