package com.unischedule.review.lock

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.unischedule.R
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.review.ReviewRepository
import com.unischedule.ui.review.LockScreenReviewActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 锁屏复习的**悬浮窗**：亮屏瞬间在锁屏之上直接出现一道题。
 *
 * ## 为什么不是 Activity
 *
 * 实测（vivo V2408A / Android 16）：即使拿到 `SYSTEM_ALERT_WINDOW` 并在亮屏广播里
 * `startActivity`，logcat 显示页面 `Displayed`，但 `mCurrentFocus` 仍是
 * `com.android.systemui/NotificationShade` —— Activity 被锁屏窗口压在下面。
 * 而 `TYPE_APPLICATION_OVERLAY` 的窗口层级本来就在锁屏之上，这是它存在的意义。
 *
 * ## 生命周期
 *
 * - 只在「亮屏 + 有到期题 + 用户开了增强路径 + 有悬浮窗权限」时出现
 * - 答完 / 点「稍后」/ 60 秒超时 → 移除
 * - 答完立刻换成下一题（还在锁屏上，不跳走）
 *
 * 窗口用 `FLAG_NOT_FOCUSABLE`：不抢输入法、不挡住锁屏的解锁手势，
 * 只有卡片上的按钮可点。
 */
object LockReviewOverlay {

    private const val AUTO_HIDE_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())

    private var root: View? = null
    private var windowManager: WindowManager? = null
    private var hideTask: Runnable? = null

    /** 当前展示的题；答完用它换算判分 */
    private var current: LockPrompt? = null

    fun show(context: Context, prompt: LockPrompt) {
        val appContext = context.applicationContext
        if (!ReviewLockNotifier.canUseOverlay(appContext)) return
        runOnMain { showInternal(appContext, prompt) }
    }

    fun hide(context: Context) {
        val appContext = context.applicationContext
        runOnMain {
            hideTask?.let { main.removeCallbacks(it) }
            hideTask = null
            current = null
            val view = root ?: return@runOnMain
            runCatching { windowManager?.removeView(view) }
            root = null
            windowManager = null
        }
    }

    // ==================== 内部 ====================

    private fun showInternal(context: Context, prompt: LockPrompt) {
        hideTask?.let { main.removeCallbacks(it) }
        root?.let { runCatching { windowManager?.removeView(it) } }

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_lock_review, null)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP
            // 状态栏下方留白，避免压住时间/信号
            y = 0
        }

        view.findViewById<TextView>(R.id.tvOverlayCourse).text =
            context.getString(R.string.review_overlay_course, prompt.course)
        view.findViewById<TextView>(R.id.tvOverlayStem).text = prompt.stem
        view.findViewById<TextView>(R.id.tvOverlayOptionA).text =
            context.getString(R.string.review_lock_option, "A", prompt.optionA)
        view.findViewById<TextView>(R.id.tvOverlayOptionB).text =
            context.getString(R.string.review_lock_option, "B", prompt.optionB)

        view.findViewById<View>(R.id.tvOverlayOptionA).setOnClickListener {
            answer(context, prompt, choice = 0)
        }
        view.findViewById<View>(R.id.tvOverlayOptionB).setOnClickListener {
            answer(context, prompt, choice = 1)
        }
        view.findViewById<View>(R.id.tvOverlayMore).setOnClickListener {
            hide(context)
            runCatching {
                context.startActivity(
                    android.content.Intent(context, LockScreenReviewActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        view.findViewById<View>(R.id.tvOverlayClose).setOnClickListener { hide(context) }

        runCatching { wm.addView(view, params) }.onFailure {
            android.util.Log.e(TAG, "悬浮窗添加失败", it)
            return
        }

        root = view
        windowManager = wm
        current = prompt

        val task = Runnable { hide(context) }
        hideTask = task
        main.postDelayed(task, AUTO_HIDE_MS)
    }

    private fun answer(context: Context, prompt: LockPrompt, choice: Int) {
        val correct = prompt.isCorrect(choice)
        val selected = if (choice == 0) prompt.optionA else prompt.optionB
        current = null

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                ReviewRepository.of(context).submitAnswer(
                    questionId = prompt.questionId,
                    userAnswer = listOf(selected),
                    correct = correct,
                    seed = prompt.seed,
                    source = ReviewAnswerRecord.SOURCE_LOCK_ENHANCED
                )
            }

            // 还在锁屏上：直接换下一题，不打断
            val next = runCatching { ReviewRepository.of(context).lockPromptState() }
                .getOrNull()
            main.post {
                if (next is LockPromptState.Ready) {
                    showInternal(context, next.prompt)
                } else {
                    hide(context)
                }
            }
        }
    }

    /**
     * 窗口类型。
     *
     * API 26+ 用 `TYPE_APPLICATION_OVERLAY`（旧类型在 26 起被系统拒绝）；
     * 本项目 minSdk 26，所以这里其实只有一条分支，保留判断是为了让意图清楚。
     */
    private fun overlayWindowType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private const val TAG = "LockReviewOverlay"
}
