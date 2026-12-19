package com.unischedule.ui.calendar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.databinding.ActivityCalendarSyncBinding
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 日历同步页：课表 ⇄ 系统日历 双向。
 *
 * - 导出：把没导过的课写入系统日历（可选目标日历）
 * - 导入：把系统日历里的日程读进课表（勾选日历 → 预览 → 确认）
 *
 * 权限按需申请：进入页面不动权限，点了导出才要 WRITE，
 * 加载日历列表才要 READ —— 用户不用的方向不该吓到用户。
 */
class CalendarSyncActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCalendarSyncBinding

    private val viewModel: CalendarSyncViewModel by viewModels()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val dateFmt = DateTimeFormatter.ofPattern("yyyy年M月d日")

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        when {
            grants[Manifest.permission.READ_CALENDAR] == true ||
                grants[Manifest.permission.WRITE_CALENDAR] == true -> {
                // 授权回来：把卡片放回来，并重新拉日历列表
                ensureCalendarPermission()
                viewModel.reloadCalendars()
            }
            else -> toast(getString(R.string.cal_sync_permission_denied))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCalendarSyncBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.btnExport.setOnClickListener { onExportClick() }
        binding.btnImport.setOnClickListener { onImportClick() }

        observe()
        ensureCalendarPermission()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------- 权限 ----------------

    /**
     * 按当前权限状态决定显示哪一面。
     *
     * onCreate 时调用（无权限 → 只显示授权按钮），
     * 授权回调里也要再调一次 —— 把藏起来的卡片放回来。
     */
    private fun ensureCalendarPermission() {
        val missing = buildList {
            if (ContextCompat.checkSelfPermission(this@CalendarSyncActivity, Manifest.permission.READ_CALENDAR)
                != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.READ_CALENDAR)
            if (ContextCompat.checkSelfPermission(this@CalendarSyncActivity, Manifest.permission.WRITE_CALENDAR)
                != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.WRITE_CALENDAR)
        }
        val granted = missing.isEmpty()
        binding.tvNoPermission.visibility = if (granted) View.GONE else View.VISIBLE
        binding.cardExport.visibility = if (granted) View.VISIBLE else View.GONE
        binding.cardImport.visibility = if (granted) View.VISIBLE else View.GONE
        binding.btnGrantPermission.setOnClickListener {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    // ---------------- 状态渲染 ----------------

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.calendars.collect { calendars ->
                    if (calendars != null) {
                        renderCalendarList(calendars)
                        renderExportTarget(calendars)
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.range.collect { range ->
                    binding.tvImportRange.text = range?.let {
                        getString(
                            R.string.cal_sync_import_range,
                            fmt(it.first), fmt(it.second)
                        )
                    } ?: ""
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.busy.collect { busy ->
                    binding.btnExport.isEnabled = !busy
                    binding.btnImport.isEnabled = !busy
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.message.collect { msg ->
                    if (msg != null) {
                        toast(msg)
                        viewModel.consumeMessage()
                    }
                }
            }
        }
        // 预览构建完成 → 弹确认。构建是异步的，不能从按钮回调里直接弹
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.importPreview.collect { preview ->
                    if (preview != null && pendingImportConfirm) {
                        pendingImportConfirm = false
                        showImportConfirm(preview)
                    }
                }
            }
        }
    }

    /** 用户点了「预览并导入」、正在等异步预览结果 */
    private var pendingImportConfirm = false

    private fun renderExportTarget(calendars: List<com.unischedule.data.calendar.CalendarInfo>) {
        val names = calendars.map { it.displayName.ifBlank { it.accountName ?: "日历 ${it.id}" } }
        binding.spinnerExportTarget.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, names
        )
        // 默认选第一个（listCalendars 已按名字排序）
        if (binding.spinnerExportTarget.selectedItemPosition < 0 && names.isNotEmpty()) {
            binding.spinnerExportTarget.setSelection(0)
        }
    }

    /** 日历勾选列表：代码构建 —— 日历数量少，用不上 RecyclerView */
    private fun renderCalendarList(calendars: List<com.unischedule.data.calendar.CalendarInfo>) {
        binding.calendarList.removeAllViews()
        viewModel.ensureSelectionDefault()

        calendars.forEach { cal ->
            val check = CheckBox(this).apply {
                // 先设值再接监听：列表重建时 isChecked 的恢复会触发一次
                // onCheckedChange，若监听已接上就会把选择状态翻回去
                text = cal.displayName.ifBlank { cal.accountName ?: "日历 ${cal.id}" }
                isChecked = cal.id in viewModel.selectedCalendarIds
                textSize = 14f
                setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
            }
            check.setOnCheckedChangeListener { _, _ ->
                viewModel.toggleCalendar(cal.id)
            }
            binding.calendarList.addView(check)

            // 事件数副标签放在勾选框下方，一眼看出哪些日历值得勾
            binding.calendarList.addView(
                TextView(this).apply {
                    text = getString(R.string.cal_sync_events_in_range, cal.eventCount)
                    textSize = 12f
                    setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    val lp = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(32)
                        bottomMargin = dp(6)
                    }
                    layoutParams = lp
                }
            )
        }
    }

    // ---------------- 导出 ----------------

    private fun onExportClick() {
        val calendars = viewModel.calendars.value.orEmpty()
        if (calendars.isEmpty()) {
            toast(getString(R.string.cal_sync_export_no_calendar))
            return
        }
        val position = binding.spinnerExportTarget.selectedItemPosition
            .coerceAtLeast(0)
        val target = calendars.getOrNull(position) ?: return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cal_sync_export_title)
            .setMessage(getString(R.string.cal_sync_export_confirm, target.displayName))
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                viewModel.exportTo(target.id)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ---------------- 导入 ----------------

    private fun onImportClick() {
        val preview = viewModel.importPreview.value
        if (preview == null) {
            // 异步构建预览；完成后由 importPreview 的观察者弹确认框
            pendingImportConfirm = true
            viewModel.buildImportPreview()
        } else {
            // 已有预览（用户改勾选前点过）：直接弹确认
            showImportConfirm(preview)
        }
    }

    private fun showImportConfirm(preview: ImportPreview) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cal_sync_import_title)
            .setMessage(
                getString(R.string.cal_sync_import_confirm, preview.total, preview.fresh.size, preview.skipped)
            )
            .setPositiveButton(R.string.action_confirm) { _, _ -> viewModel.confirmImport() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ---------------- 工具 ----------------

    private fun fmt(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(zone).format(dateFmt)

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }
}
