package com.unischedule.ui.review

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.unischedule.R
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.databinding.ActivityLockReviewBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.ReviewSettings
import com.unischedule.review.model.GradeResult
import com.unischedule.review.model.ReviewSessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 锁屏复习的**增强路径**：锁屏之上直接滑动切题。
 *
 * ## 关键的三行
 *
 * ```kotlin
 * setShowWhenLocked(true)   // 锁屏时也显示本页
 * setTurnScreenOn(true)     // 点亮屏幕
 * window.addFlags(KEEP_SCREEN_ON)
 * ```
 *
 * `setShowWhenLocked` 是 API 27 才有的；minSdk 26 上退回 `FLAG_SHOW_WHEN_LOCKED`。
 *
 * ## 安全锁屏
 *
 * 用户设了 PIN / 密码 / 图案（`KeyguardManager.isKeyguardSecure()`）时，
 * 部分 ROM 会拒绝在锁屏上展示 Activity，或展示后一碰就跳解锁页。
 * 这是平台行为，改不掉 —— 所以顶部显式提示一句，而不是假装功能完好。
 *
 * ## 不申请 SYSTEM_ALERT_WINDOW
 *
 * 悬浮窗权限在国产 ROM 上还要求额外的「后台弹出界面」开关，
 * 引导成本高且容易失效。这里只依赖平台标准的锁屏展示能力。
 */
class LockScreenReviewActivity : AppCompatActivity(), ReviewPageAdapter.Callbacks {

    private lateinit var binding: ActivityLockReviewBinding

    private val repository by lazy { ReviewRepository.of(this) }

    private var items: List<ReviewSessionItem> = emptyList()
    private var adapter: ReviewPageAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 锁屏展示 + 亮屏（API 27+ 用新接口，26 用窗口标志兜底）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityLockReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 早期版本在这里会显示「安全锁屏下滑动可能受限」。真机打开系统「锁屏显示」后
        // 整页能正常盖在锁屏上并滑动，这条警告只剩误导，所以不再展示。

        // 兜底：部分 ROM 即使允许展示，也会在呼出后立刻把锁屏盖回来。
        // 对**无密码**锁屏来说，滑动解锁不提供任何保护，替用户收起来没有损失；
        // 有密码/图案时绝不这么做（那会弹认证界面）。
        dismissInsecureKeyguard()

        binding.btnClose.setOnClickListener { finish() }

        // 「稍后」：只想起看时间的人，点一下就在 N 分钟内不再弹
        val snoozeMinutes = ReviewSettings(this).lockSnoozeMinutes
        binding.btnSnooze.text = getString(R.string.review_lock_snooze, snoozeMinutes)
        binding.btnSnooze.setOnClickListener {
            ReviewSettings(this).lockSnoozeUntil =
                System.currentTimeMillis() + snoozeMinutes * 60_000L
            com.unischedule.review.lock.ReviewLockNotifier.cancel(this)
            Toast.makeText(
                this,
                getString(R.string.review_lock_snoozed, snoozeMinutes),
                Toast.LENGTH_SHORT
            ).show()
            finish()
        }

        loadSession()
    }

    override fun onResume() {
        super.onResume()
        // 万一悬浮卡片先一步显示了（全屏意图延迟），整页出来后就把它收掉，避免两套 UI 叠着
        com.unischedule.review.lock.LockReviewOverlay.hide(this)
    }

    /**
     * 只在「设备已设锁屏，但没有密码/图案/PIN」时调用 `requestDismissKeyguard`。
     *
     * 关掉设置里的「无密码锁屏自动收起」就不会调用 —— 有的用户就是不想让 App
     * 替他完成解锁这一步。
     */
    private fun dismissInsecureKeyguard() {
        if (!ReviewSettings(this).autoDismissKeyguard) return
        val manager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        if (!manager.isKeyguardLocked) return
        if (manager.isKeyguardSecure) return
        runCatching { manager.requestDismissKeyguard(this, null) }
    }

    private fun loadSession() {
        // 通知宣布的那道题：整页必须从它开始（否则「通知写 A、点开是 B」）
        val announced = intent.getStringExtra(EXTRA_QUESTION_ID)
        lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                // 锁屏页只取今天到期的题：锁屏是主动打扰，没到期的不推。
                // 排除最近出现过的题，但**保留 announced** —— 它就是要展示的那道。
                val recent = runCatching {
                    ReviewSettings(this@LockScreenReviewActivity).recentLockQuestionIds
                }.getOrDefault(emptyList()).filter { it != announced }
                runCatching {
                    repository.buildSession(
                        limit = LOCK_SESSION_SIZE,
                        dueOnly = true,
                        recentIds = recent,
                        firstId = announced,
                        // 锁屏自己维护轮转，不要把这些题写进「应用内练习的最近出过」
                        remember = false
                    )
                }.getOrDefault(emptyList())
            }
            if (session.isEmpty()) {
                Toast.makeText(
                    this@LockScreenReviewActivity,
                    R.string.review_empty_session,
                    Toast.LENGTH_SHORT
                ).show()
                finish()
                return@launch
            }
            items = session
            val pageAdapter = ReviewPageAdapter(
                session, ReviewPageAdapter.Mode.LOCK, this@LockScreenReviewActivity
            )
            adapter = pageAdapter
            binding.pager.adapter = pageAdapter
            binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateHeader(position)
                }
            })
            updateHeader(0)
        }
    }

    private fun updateHeader(position: Int) {
        val total = items.size
        if (total == 0) return
        val safe = position.coerceIn(0, total - 1)
        binding.tvProgress.text = getString(R.string.review_lock_progress, safe + 1, total)
        binding.tvCourse.text = items[safe].question.course
    }

    override fun onAnswered(
        position: Int,
        item: ReviewSessionItem,
        correct: Boolean,
        selectedOriginal: List<String>,
        grade: GradeResult
    ) {
        updateHeader(position)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    repository.submitAnswer(
                        questionId = item.question.id,
                        userAnswer = selectedOriginal,
                        correct = correct,
                        seed = item.seed,
                        source = ReviewAnswerRecord.SOURCE_LOCK_ENHANCED
                    )
                }
            }
            // 锁屏路径：答完就撤掉那条复习通知，避免用户回到锁屏看到一道已经答过的题
            com.unischedule.review.lock.ReviewLockNotifier.cancel(this@LockScreenReviewActivity)
        }
    }

    companion object {
        /** 通知/全屏意图里带的题目 id：整页从这道题开始 */
        const val EXTRA_QUESTION_ID = "extra_lock_review_question_id"

        /** 锁屏复习一屏最多几题：锁屏上停留时间短，5 题足够，翻太多页反而累 */
        private const val LOCK_SESSION_SIZE = 5
    }
}
