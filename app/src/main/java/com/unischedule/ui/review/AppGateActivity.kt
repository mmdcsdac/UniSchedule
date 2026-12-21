package com.unischedule.ui.review

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.unischedule.R
import com.unischedule.databinding.ActivityAppGateBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.lock.AppLockPenalty
import com.unischedule.review.lock.AppLockSettings
import com.unischedule.review.model.AnswerGrader
import com.unischedule.review.model.GradeResult
import com.unischedule.review.model.QuestionContent
import com.unischedule.review.model.QuestionType
import com.unischedule.review.model.ReviewSessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 应用锁拦截页：打开被锁的应用之前，先答一道题。
 *
 * ## 选题
 *
 * 和 App 内练习**同一套规则**：课程权重（今天/明天有课）、考试加权曲线、
 * 知识体系边界（学过的 + 马上要学的）、题型排序，最后按分数取第一道。
 * 所以锁屏上出现的题不是随机的，而是「此刻最该复习的那道」。
 *
 * ## 答完
 *
 * - 显示判分 + **逐项解析** + **整体解释**；
 * - 答对：「继续使用 XX」按钮，点一下回到目标应用；
 * - 答错（惩罚模式开）：这个应用锁定 N 分钟，倒计时结束前不能继续。
 */
class AppGateActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAppGateBinding
    private val repository by lazy { ReviewRepository.of(this) }
    private val settings by lazy { AppLockSettings(this) }
    private val handler = Handler(Looper.getMainLooper())

    private var item: ReviewSessionItem? = null
    private val boxes = mutableListOf<MaterialCheckBox>()
    private var submitting = false
    private var isPassed = false
    private var targetPackage: String = ""

    private val countdown = object : Runnable {
        override fun run() {
            renderPenalty()
            if (AppLockPenalty.isActive(penaltyUntil, System.currentTimeMillis())) {
                handler.postDelayed(this, 1000)
            }
        }
    }

    private var penaltyUntil = 0L

    /** 连对解锁模式下，答完后需要「再答一题」而不是放行 */
    private var retryMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppGateBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE).orEmpty()
        val label = appLabelOf(targetPackage)
        binding.tvTarget.text = getString(R.string.app_lock_gate_title, label)

        binding.btnSkip.visibility = if (settings.strict) View.GONE else View.VISIBLE
        // 「先跳过」= 放弃这次打开：回桌面，而不是把后面的游戏放行。
        // 而且不标记通过 —— 下次再点这个应用还是会拦。
        binding.btnSkip.setOnClickListener { exitToHome() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    penaltyActive() -> exitToHome() // 惩罚中：回桌面，反正用不了这个应用
                    settings.strict && !isPassed -> Toast.makeText(
                        this@AppGateActivity,
                        R.string.app_lock_strict_hint,
                        Toast.LENGTH_SHORT
                    ).show()

                    !isPassed -> exitToHome() // 没答完就返回 = 放弃这次打开
                    else -> finish()
                }
            }
        })

        binding.btnSubmit.setOnClickListener { onSubmitClicked() }

        // 进来时可能已经处在惩罚期（刚答错过就想再打开）
        penaltyUntil = settings.penaltyUntil(targetPackage)
        if (penaltyActive()) {
            showPenaltyOnly()
        } else {
            loadQuestion()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(countdown)
        super.onDestroy()
    }

    private fun penaltyActive(): Boolean =
        AppLockPenalty.isActive(penaltyUntil, System.currentTimeMillis())

    private fun appLabelOf(pkg: String): String = runCatching {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("该应用")

    // ==================== 选题 ====================

    private fun loadQuestion() {
        lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                runCatching {
                    // 与 App 内练习同一套调度：权重 + 学习顺序 + 知识边界；
                    // seed 每次不同，否则「每次进来都是同一道题」
                    repository.buildSession(
                        limit = 1,
                        remember = false,
                        requireOptions = true, // 拦截页没有自评入口，只能出有选项的题
                        seed = System.currentTimeMillis()
                    )
                }.getOrDefault(emptyList())
            }
            val first = session.firstOrNull()
            if (first == null) {
                // 没有可复习的题：直接放行，别把人锁在外面
                allowAndExit()
                return@launch
            }
            item = first
            renderQuestion(first)
        }
    }

    private fun renderQuestion(session: ReviewSessionItem) {
        binding.tvStem.text = session.question.stem
        binding.tvResult.visibility = View.GONE
        binding.tvPenalty.visibility = View.GONE
        binding.container.removeAllViews()
        boxes.clear()

        val pad = (6 * resources.displayMetrics.density).toInt()
        session.presentedOptions.forEach { text ->
            val checkBox = MaterialCheckBox(this).apply {
                this.text = text
                setPadding(0, pad, 0, pad)
                setOnClickListener {
                    if (session.type == QuestionType.SINGLE) {
                        boxes.filter { it !== this }.forEach { it.isChecked = false }
                    }
                }
            }
            binding.container.addView(
                checkBox,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            boxes += checkBox
        }
    }

    // ==================== 提交 ====================

    private fun onSubmitClicked() {
        if (retryMode) {
            retryMode = false
            submitting = false
            binding.tvPenalty.visibility = View.GONE
            loadQuestion()
            return
        }
        if (isPassed || penaltyActive()) {
            // 按钮此时是「继续使用」
            allowAndExit()
            return
        }
        val session = item ?: return
        if (submitting) return
        val selected = boxes.mapIndexedNotNull { index, cb -> if (cb.isChecked) index else null }
        if (selected.isEmpty()) {
            Toast.makeText(this, R.string.review_select_first, Toast.LENGTH_SHORT).show()
            return
        }
        submitting = true

        val shown = selected.mapNotNull { session.presentedOptions.getOrNull(it) }
        val original = session.shuffled?.selectionsToOriginal(selected) ?: shown
        val grade = AnswerGrader.grade(session.type, session.correctAnswers, original)

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    repository.submitAnswer(
                        questionId = session.question.id,
                        userAnswer = original,
                        correct = grade.correct,
                        seed = session.seed,
                        source = SOURCE_APP_LOCK
                    )
                }
            }
            showResult(session, grade)
        }
    }

    /** 判分 + 逐项解析 + 整体解释 */
    private fun showResult(session: ReviewSessionItem, grade: GradeResult) {
        val correctColor = ContextCompat.getColor(this, R.color.review_correct)
        val wrongColor = ContextCompat.getColor(this, R.color.review_wrong)

        binding.tvResult.visibility = View.VISIBLE
        binding.tvResult.text = getString(
            if (grade.correct) R.string.review_result_correct else R.string.review_result_wrong
        )
        binding.tvResult.setTextColor(if (grade.correct) correctColor else wrongColor)

        // 单选错了给正确答案；多选题才谈漏选/多选
        if (!grade.correct && session.type == QuestionType.SINGLE) {
            binding.tvResult.append(
                "\n" + getString(
                    R.string.review_result_answer,
                    session.correctAnswers.joinToString("、")
                )
            )
        }

        boxes.forEach { it.isEnabled = false }
        binding.container.removeAllViews()

        val pad = (6 * resources.displayMetrics.density).toInt()
        val explanations = QuestionContent.explanations(session.question)
        session.presentedOptions.forEachIndexed { index, option ->
            val isCorrect = option in session.correctAnswers
            val isSelected = boxes.getOrNull(index)?.isChecked == true
            val body = explanations[option].orEmpty()
            val prefix = if (isCorrect) "✓ " else "✗ "
            val view = TextView(this).apply {
                text = prefix + option + if (body.isBlank()) "" else "\n$body"
                setTextColor(if (isCorrect) correctColor else wrongColor)
                textSize = 14f
                setPadding(0, pad, 0, pad)
                if (!isSelected && !isCorrect) setTextColor(
                    ContextCompat.getColor(this@AppGateActivity, R.color.brand_on_surface_variant)
                )
            }
            binding.container.addView(view)
        }

        // 整体解释（可选）
        val overall = session.question.overallExplanation
        if (!overall.isNullOrBlank()) {
            binding.container.addView(
                TextView(this).apply {
                    text = getString(R.string.review_overall_explanation, overall)
                    textSize = 13f
                    setPadding(0, pad * 2, 0, pad)
                }
            )
        }

        if (grade.correct) {
            // B：如果这个应用先前答错过，答对要累计「连对」进度
            if (settings.streakUnlockEnabled && settings.strikes(targetPackage) > 0) {
                onStreakStep()
            } else {
                settings.clearStrike(targetPackage)
                settings.setStreakProgress(targetPackage, 0)
                markPassed()
                showContinue()
            }
        } else if (settings.penaltyEnabled) {
            // A：连错累加（时长为 base × 2^(n-1)，上限 60 分钟）
            val strikes = settings.bumpStrike(targetPackage)
            if (settings.streakUnlockEnabled) {
                // B：连对解锁模式 —— 不倒计时，改为要求连续答对
                settings.setStreakProgress(targetPackage, 0)
                retryMode = true
                binding.tvPenalty.visibility = View.VISIBLE
                binding.tvPenalty.text = getString(
                    R.string.app_lock_streak_hint,
                    settings.streakRequired,
                    appLabelOf(targetPackage)
                )
                binding.btnSubmit.text = getString(R.string.app_lock_retry)
                binding.btnSubmit.isEnabled = true
            } else {
                val minutes = AppLockPenalty.escalatedMinutes(settings.penaltyMinutes, strikes)
                penaltyUntil = settings.startPenalty(targetPackage, minutes)
                showPenaltyOnly(strikes)
                handler.post(countdown)
            }
        } else {
            markPassed()
            showContinue()
        }
    }

    /** B：答对但还没攒够连对次数 */
    private fun onStreakStep() {
        val progress = settings.streakProgress(targetPackage) + 1
        val required = settings.streakRequired
        settings.setStreakProgress(targetPackage, progress)
        if (progress >= required) {
            settings.clearStrike(targetPackage)
            settings.setStreakProgress(targetPackage, 0)
            markPassed()
            binding.tvPenalty.visibility = View.GONE
            showContinue()
        } else {
            retryMode = true
            binding.tvPenalty.visibility = View.VISIBLE
            binding.tvPenalty.text = getString(
                R.string.app_lock_streak_hint,
                required - progress,
                appLabelOf(targetPackage)
            )
            binding.btnSubmit.text = getString(R.string.app_lock_retry)
            binding.btnSubmit.isEnabled = true
        }
    }

    private fun showContinue() {
        binding.btnSubmit.text = getString(R.string.app_lock_continue, appLabelOf(targetPackage))
        binding.btnSubmit.isEnabled = true
    }

    // ==================== 惩罚 ====================

    private fun showPenaltyOnly(strikes: Int = settings.strikes(targetPackage)) {
        val remaining = AppLockPenalty.remainingMs(penaltyUntil, System.currentTimeMillis())
        binding.tvPenalty.visibility = View.VISIBLE
        binding.tvPenalty.text = if (strikes > 1) {
            getString(
                R.string.app_lock_escalated,
                appLabelOf(targetPackage),
                AppLockPenalty.format(remaining),
                strikes
            )
        } else {
            getString(
                R.string.app_lock_penalty,
                appLabelOf(targetPackage),
                AppLockPenalty.format(remaining)
            )
        }
        binding.container.removeAllViews()
        binding.btnSubmit.text = getString(R.string.app_lock_continue, appLabelOf(targetPackage))
        binding.btnSubmit.isEnabled = !AppLockPenalty.isActive(penaltyUntil, System.currentTimeMillis())
    }

    private fun renderPenalty() {
        val now = System.currentTimeMillis()
        val remaining = AppLockPenalty.remainingMs(penaltyUntil, now)
        if (remaining > 0) {
            binding.tvPenalty.text = getString(
                R.string.app_lock_penalty,
                appLabelOf(targetPackage),
                AppLockPenalty.format(remaining)
            )
            binding.btnSubmit.isEnabled = false
        } else {
            binding.tvPenalty.visibility = View.GONE
            settings.clearPenalty(targetPackage)
            markPassed()
            binding.btnSubmit.isEnabled = true
            binding.btnSubmit.text = getString(
                R.string.app_lock_continue, appLabelOf(targetPackage)
            )
        }
    }

    // ==================== 放行 ====================

    private fun markPassed() {
        isPassed = true
        if (targetPackage.isNotEmpty()) settings.markPassed(targetPackage)
    }

    /**
     * 放弃这次打开：回到桌面。
     *
     * 不能直接 `finish()` —— 拦截页下面是用户刚点开的那个应用（比如游戏），
     * finish 之后它会露出来，等于「跳过 = 放行」。回桌面才是真的没进去。
     */
    private fun exitToHome() {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(home) }
        finish()
    }

    private fun allowAndExit() {
        markPassed()
        finish()
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"
        const val SOURCE_APP_LOCK = "app_lock"
    }
}
