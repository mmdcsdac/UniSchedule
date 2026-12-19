package com.unischedule.ui.period

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.PeriodTable
import com.unischedule.data.entity.resolveActivePeriodTable
import com.unischedule.databinding.ActivityPeriodSettingsBinding
import com.unischedule.parser.PeriodTimeTable
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 作息时间设置：每节课的起止时间 + 生效日期范围。
 *
 * 高校作息随夏令时/冬令时变化（如夏季 08:00 上课、冬季 08:30）。
 * 为每种作息建一张表、填上起止日期，系统按日期自动选「当前生效」的表；
 * 解析缺时间的课表、从日历导入时，都用这张表**推算**每节课的起止时间。
 *
 * 页面上方是表选择/新建，中间是 12 节的起止时间，下方保存。
 * 改动只保存在内存草稿里，按「保存」才落库。
 */
class PeriodSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPeriodSettingsBinding

    private val database by lazy { (application as UniScheduleApp).database }
    private val zone: ZoneId = ZoneId.systemDefault()
    private val dateFmt = DateTimeFormatter.ofPattern("yyyy年M月d日")

    private var tables: List<PeriodTable> = emptyList()
    private var editing: PeriodTable? = null

    /** 草稿：节次 → 起止时间。null 起止 = 还没设过 */
    private val draft = LinkedHashMap<Int, Pair<LocalTime, LocalTime>>()
    private var draftFrom: Long? = null
    private var draftTo: Long? = null

    private lateinit var periodRows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPeriodSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        periodRows = binding.periodRows

        // 智能计算：改一节，后面整体平移。默认开 —— 这正是多数人想要的
        binding.switchSmart.isChecked = prefs().getBoolean(KEY_SMART, true)
        binding.switchSmart.setOnCheckedChangeListener { _, checked ->
            prefs().edit().putBoolean(KEY_SMART, checked).apply()
        }

        binding.btnNewTable.setOnClickListener { createNewTable() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
        binding.btnFrom.setOnClickListener { pickDate(isFrom = true) }
        binding.btnTo.setOnClickListener { pickDate(isFrom = false) }
        binding.btnClearRange.setOnClickListener {
            draftFrom = null
            draftTo = null
            renderRangeButtons()
        }

        // 每次保存成功都要重拉列表（新建表后 spinner 要能选到它）
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                database.periodTableDao().observeAll().collect { list ->
                    tables = list
                    renderTableSpinner()
                    if (editing == null && list.isNotEmpty()) selectTable(list.last())
                }
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------- 表选择 ----------------

    private fun renderTableSpinner() {
        binding.spinnerTable.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            tables.map { it.name }
        )
        val index = editing?.let { t -> tables.indexOfFirst { it.id == t.id } } ?: -1
        if (index >= 0) binding.spinnerTable.setSelection(index)

        binding.spinnerTable.onItemSelectedListener = object :
            android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long
            ) {
                tables.getOrNull(pos)?.let { selectTable(it) }
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        binding.tvActiveHint.text = resolveActivePeriodTable(tables, System.currentTimeMillis())
            ?.let { getString(R.string.period_active_hint, it.name) }
            ?: getString(R.string.period_active_default_hint)
    }

    private fun selectTable(table: PeriodTable) {
        editing = table
        binding.inputName.setText(table.name)
        draftFrom = table.effectiveFrom
        draftTo = table.effectiveTo
        draft.clear()
        table.entries().forEach { (period, range) -> draft[period] = range }
        renderRangeButtons()
        renderPeriodRows()
        binding.btnDelete.visibility =
            if (table.isBuiltin) View.GONE else View.VISIBLE
    }

    private fun createNewTable() {
        val table = PeriodTable(
            name = getString(R.string.period_new_name),
            entriesText = PeriodTimeTable.formatEntries(PeriodTimeTable.DEFAULT.slots)
        )
        lifecycleScope.launch {
            val id = database.periodTableDao().insert(table)
            // 直接编辑新建的表；observeAll 刷新后 spinner 会指到它
            selectTable(table.copy(id = id))
        }
    }

    // ---------------- 12 节时间行 ----------------

    private fun renderPeriodRows() {
        periodRows.removeAllViews()
        for (period in 1..12) {
            val range = draft[period]
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { pickTimeRange(period) }
            }
            row.addView(
                TextView(this).apply {
                    text = getString(R.string.period_label, period)
                    textSize = 14f
                    setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.addView(
                TextView(this).apply {
                    text = range?.let {
                        "${it.first.format(TIME_FMT)} – ${it.second.format(TIME_FMT)}"
                    } ?: getString(R.string.period_unset)
                    textSize = 14f
                    setTextColor(
                        if (range != null) resolveAttr(com.google.android.material.R.attr.colorPrimary)
                        else resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
            )
            periodRows.addView(row)
        }
        // 保证至少显示 12 行（草稿可能少于 12 节）
        binding.tvPeriodsNote.text = getString(R.string.period_note)
    }

    /**
     * 先选开始时间，再选结束时间。
     *
     * 开了「智能计算」时，改完这一节会把**后面的节次整体平移**相同的分钟数 ——
     * 冬令时整体推后半小时之类的调整，改一次就够了。
     */
    private fun pickTimeRange(period: Int) {
        val current = draft[period]
        TimePickerDialog(
            this,
            { _, hour, minute ->
                val start = LocalTime.of(hour, minute)
                TimePickerDialog(
                    this,
                    { _, endHour, endMinute ->
                        val end = LocalTime.of(endHour, endMinute)
                        if (end <= start) {
                            toast(getString(R.string.period_invalid_range))
                        } else {
                            applyEdit(period, start, end, current?.first)
                        }
                    },
                    current?.second?.hour ?: 17,
                    current?.second?.minute ?: 35,
                    true
                ).show()
            },
            current?.first?.hour ?: 8,
            current?.first?.minute ?: 0,
            true
        ).show()
    }

    /** 落一次编辑：写回本节，必要时按「智能计算」平移后续节次 */
    private fun applyEdit(
        period: Int,
        start: LocalTime,
        end: LocalTime,
        previousStart: LocalTime?
    ) {
        draft[period] = start to end

        if (binding.switchSmart.isChecked) {
            val delta = PeriodShift.deltaOf(previousStart, start)
            if (delta != 0L) {
                val shifted = PeriodShift.shiftAfter(draft, period, delta)
                val dropped = draft.size - shifted.size
                draft.clear()
                draft.putAll(shifted)
                if (dropped > 0) {
                    // 丢弃是「静默改数据」，必须说一声
                    toast(getString(R.string.period_shift_dropped, dropped))
                } else {
                    toast(getString(R.string.period_shifted, delta))
                }
            }
        }
        renderPeriodRows()
    }

    private fun prefs() =
        getSharedPreferences("period_settings", MODE_PRIVATE)

    // ---------------- 生效日期 ----------------

    private fun pickDate(isFrom: Boolean) {
        val current = if (isFrom) draftFrom else draftTo
        val date = current?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            ?: LocalDate.now(zone)
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val epoch = LocalDate.of(year, month + 1, day)
                    .atStartOfDay(zone).toInstant().toEpochMilli()
                if (isFrom) draftFrom = epoch else draftTo = epoch
                renderRangeButtons()
            },
            date.year, date.monthValue - 1, date.dayOfMonth
        ).show()
    }

    private fun renderRangeButtons() {
        binding.btnFrom.text = draftFrom?.let {
            getString(R.string.period_from, dateOf(it).format(dateFmt))
        } ?: getString(R.string.period_from_unset)
        binding.btnTo.text = draftTo?.let {
            getString(R.string.period_to, dateOf(it).format(dateFmt))
        } ?: getString(R.string.period_to_unset)
        binding.btnClearRange.visibility =
            if (draftFrom != null || draftTo != null) View.VISIBLE else View.GONE
    }

    private fun dateOf(epoch: Long): LocalDate =
        Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate()

    // ---------------- 保存 / 删除 ----------------

    private fun save() {
        val table = editing ?: run {
            toast(getString(R.string.period_nothing_selected))
            return
        }
        val name = binding.inputName.text?.toString()?.trim().orEmpty()
        if (name.isBlank()) {
            toast(getString(R.string.period_name_required))
            return
        }
        if (draft.isEmpty() || draft.values.any { it == null }) {
            toast(getString(R.string.period_invalid_range))
            return
        }
        val from = draftFrom
        val to = draftTo
        if (from != null && to != null && to < from) {
            toast(getString(R.string.period_invalid_range))
            return
        }
        val entries = draft.filterValues { it != null }
            .mapValues { it.value!! }
        lifecycleScope.launch {
            database.periodTableDao().update(
                table.copy(
                    name = name,
                    effectiveFrom = draftFrom,
                    effectiveTo = draftTo,
                    entriesText = PeriodTimeTable.formatEntries(entries)
                )
            )
            toast(getString(R.string.period_saved))
        }
    }

    private fun confirmDelete() {
        val table = editing ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(table.name)
            .setMessage(R.string.period_delete_confirm)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                lifecycleScope.launch {
                    database.periodTableDao().deleteById(table.id)
                    editing = null
                    draft.clear()
                    renderPeriodRows()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ---------------- 工具 ----------------

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private companion object {
        val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val KEY_SMART = "smart_shift"
    }
}
