package com.unischedule.ui.importwizard

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.commitNow
import com.unischedule.R
import com.unischedule.databinding.ActivityImportWizardBinding

/**
 * 导入向导宿主：选文件 → 列映射 → 预览 → 完成。
 *
 * ## 为什么用 Fragment 显式替换，而不是 ViewPager2
 *
 * 向导的页面**不应该能滑动切换**。用户滑到一半松手、或在第 2 步
 * 不小心滑到第 3 步，都会让「上一步/下一步」的按钮状态与当前页对不上，
 * 而第 3 步（预览）依赖第 2 步刚确认的映射，滑过去看到的是过期结果。
 * 页面切换只由按钮驱动，状态永远确定。
 *
 * 全部用 [commitNow] 而不是 `commit`：后者的执行是异步的（post 到主线程
 * 队列），于是「刚 replace 完立刻 findFragmentById」会拿到旧 Fragment，
 * 判断分支就会走错。容器就是一个 FrameLayout，同步提交的开销可以忽略。
 *
 * ## 状态放在哪
 *
 * 解析结果、映射、分组选择全在 [ImportViewModel]（Activity 作用域），
 * 所以「上一步」回去改映射时数据不会重来一遍。
 * 本 Activity 只持有 [currentStep] 这一个纯 UI 状态 ——
 * 它跟着 savedInstanceState 走，不参与业务。
 */
class ImportWizardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityImportWizardBinding

    private val viewModel: ImportViewModel by viewModels()

    private lateinit var statusView: WizardStatusView

    /** 当前显示到第几步。纯 UI 状态，业务数据都在 ViewModel 里 */
    private var currentStep: ImportStep = ImportStep.PICK_FILE

    /** 解析失败时状态页顶掉了内容页，此时只留「上一步」这一个出口 */
    private var showingFailure = false

    /**
     * 「解析完就该跳到这一步」。
     *
     * 存在的理由：从列映射点「下一步」要先重新解析（映射变了，
     * 事件得整表重算），而重解析是异步的 —— 得先记下目的地，
     * 等 Ready 回来了再跳，否则解析完成后会停在原地。
     */
    private var pendingStep: ImportStep? = null

    /** 已消费过 Intent 里的文件 Uri，避免返回第一步时被重复触发导入 */
    private var incomingConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityImportWizardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        // 状态页与内容页共用同一个容器：加得更早，所以 Fragment 的视图
        // 总在它上面。展示失败页时会把 Fragment 摘掉，不存在两层同时可点。
        statusView = WizardStatusView(this)
        binding.stepContainer.addView(
            statusView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        binding.btnPrev.setOnClickListener { goPrev() }
        binding.btnNext.setOnClickListener { goNext() }

        currentStep = savedInstanceState?.getString(KEY_STEP)
            ?.let { name -> ImportStep.entries.firstOrNull { it.name == name } }
            ?: ImportStep.PICK_FILE

        viewModel.state.observe(this) { render(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_STEP, currentStep.name)
    }

    override fun onSupportNavigateUp(): Boolean {
        // 已经在第二步之后了，返回键先回上一步更符合直觉；
        // 只有停在第一步、或已经导入完成时才真的退出。
        if (currentStep.previous != null && viewModel.state.value is WizardState.Ready) {
            goPrev()
        } else {
            finish()
        }
        return true
    }

    @Deprecated("SDK 33 起由 onNewIntent(intent) 承担，这里保留以兼容 minSdk 26")
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    // ---------------- 外部入口 ----------------

    /**
     * 取出「从文件应用打开 / 从别的应用分享进来」携带的 Uri。
     *
     * 取一次就作废：否则用户点「上一步」回到选择页时会被再触发一遍导入。
     */
    fun consumeIncomingUri(): Uri? {
        if (incomingConsumed) return null
        val uri = intent?.data ?: return null
        incomingConsumed = true
        return uri
    }

    /** 第四步的「查看课程表」。课表页靠 Room 的 Flow 自动刷新，这里只需退出 */
    fun finishAndReturnToTimetable() {
        setResult(RESULT_OK)
        finish()
    }

    // ---------------- 状态渲染 ----------------

    private fun render(state: WizardState) {
        when (state) {
            // Idle 意味着一点数据都没有（首次进入，或进程被杀后重建）。
            // 此时无论恢复出来的 currentStep 是什么，都必须退回第一步 ——
            // 否则会显示一个没有数据的预览页。
            is WizardState.Idle -> {
                pendingStep = null
                showStep(ImportStep.PICK_FILE)
            }

            is WizardState.Loading -> {
                detachStep()
                statusView.showLoading(state.message)
                hideBottomBar()
            }

            is WizardState.Importing -> {
                detachStep()
                statusView.showLoading(getString(R.string.loading_importing))
                hideBottomBar()
            }

            is WizardState.Failed -> renderFailure(state)

            is WizardState.Ready -> {
                showingFailure = false
                statusView.visibility = View.GONE
                // 刚解析完还停在第 1 步 → 自动进入列映射页；
                // 否则回到当前步（可能是改了映射后重解析，目的地记在 pendingStep）
                val target = if (currentStep == ImportStep.PICK_FILE) {
                    ImportStep.MAPPING
                } else {
                    pendingStep ?: currentStep
                }
                pendingStep = null
                showStep(target)
            }

            is WizardState.Done -> {
                showingFailure = false
                statusView.visibility = View.GONE
                showStep(ImportStep.RESULT)
            }
        }
    }

    private fun renderFailure(state: WizardState.Failed) {
        // 失败发生在第一步（文件根本打不开）时，不该摆一个错误页堵住去路 ——
        // 用户唯一的出路就是再选一个文件。直接把选择页放回来，错误改用提示条讲。
        if (currentStep == ImportStep.PICK_FILE) {
            showingFailure = false
            showStep(ImportStep.PICK_FILE)
            toast(state.message)
            return
        }

        showingFailure = true
        detachStep()
        // 文件还没打开成功时「重试」没意义 —— 源都是空的。此时只留「上一步」。
        val retryable = viewModel.hasSource()
        statusView.showError(state.message, state.detail) { viewModel.retry() }
        if (!retryable) statusView.hideRetry()
        renderButtons()
    }

    /** 让状态页盖在上面时，把底下的步骤 Fragment 摘掉，避免它响应触摸 */
    private fun detachStep() {
        statusView.visibility = View.VISIBLE
        supportFragmentManager.fragments.forEach {
            supportFragmentManager.commitNow { remove(it) }
        }
    }

    // ---------------- 步骤切换 ----------------

    private fun showStep(step: ImportStep) {
        currentStep = step
        if (!showingFailure) statusView.visibility = View.GONE
        binding.stepIndicator.render(step)

        val existing = supportFragmentManager.findFragmentById(R.id.stepContainer)
        val wanted = fragmentFor(step)
        if (existing == null || existing::class != wanted::class) {
            supportFragmentManager.commitNow {
                setReorderingAllowed(true)
                replace(R.id.stepContainer, wanted, step.name)
            }
        } else {
            renderStepContent()
        }
        renderButtons()
    }

    private fun fragmentFor(step: ImportStep): Fragment = when (step) {
        ImportStep.PICK_FILE -> PickFileFragment()
        ImportStep.MAPPING -> MappingFragment()
        ImportStep.PREVIEW -> PreviewFragment()
        ImportStep.RESULT -> ResultFragment()
    }

    /** 步骤内容重绘。切回上一步再进来时，让页面按最新状态刷新一次 */
    private fun renderStepContent() {
        when (val fragment = supportFragmentManager.findFragmentById(R.id.stepContainer)) {
            is MappingFragment -> fragment.render()
            is PreviewFragment -> fragment.render()
            is ResultFragment -> fragment.render()
        }
    }

    private fun hideBottomBar() {
        binding.bottomBar.visibility = View.GONE
    }

    private fun renderButtons() {
        // 第一步只需要选文件，最后一步有自己的按钮，都不需要底部条
        if (currentStep == ImportStep.PICK_FILE || currentStep == ImportStep.RESULT) {
            hideBottomBar()
            return
        }
        binding.bottomBar.visibility = View.VISIBLE

        // 失败时只能往回走：此刻「下一步」按下去也只会被 goNext 里的
        // 空状态判断挡掉，留一个点了没反应的按钮比没有按钮更糟。
        binding.btnNext.visibility = if (showingFailure) View.GONE else View.VISIBLE
        binding.btnPrev.visibility =
            if (currentStep.previous == null) View.INVISIBLE else View.VISIBLE
        binding.btnNext.text = when (currentStep) {
            ImportStep.PREVIEW -> getString(R.string.action_import)
            else -> getString(R.string.action_next)
        }
    }

    private fun goPrev() {
        val prev = currentStep.previous ?: return
        pendingStep = null
        showingFailure = false
        showStep(prev)
    }

    private fun goNext() {
        when (currentStep) {
            ImportStep.PICK_FILE -> Unit

            ImportStep.MAPPING -> {
                val ready = viewModel.state.value as? WizardState.Ready ?: return
                viewModel.mappingProblem(ready.mapping)?.let { problem ->
                    toast(problem)
                    return
                }
                // 映射可能被改过 → 整表重解析，解析完再跳预览
                pendingStep = ImportStep.PREVIEW
                viewModel.reparse(ready.mapping)
            }

            ImportStep.PREVIEW -> viewModel.import()

            ImportStep.RESULT -> Unit
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val KEY_STEP = "wizard_step"
    }
}
