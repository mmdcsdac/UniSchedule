package com.unischedule.ui.todo

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.entity.TodoReminderMode
import com.unischedule.data.todo.TodoReminderScheduler
import com.unischedule.databinding.FragmentTodoBinding
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 待办页：作业 / 考试 / 阅读等事项的增删改查。
 *
 * 顶部是分类筛选条（全部 + 四个分类），下面按「未完成在前、按截止时间升序」
 * 排列。排序在 DAO 的 SQL 里做，UI 不再二次排序 —— 保证列表与数据库一致。
 */
class TodoFragment : Fragment() {

    private var _binding: FragmentTodoBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: TodoAdapter
    private val database by lazy { (requireActivity().application as UniScheduleApp).database }
    private val zone: ZoneId = ZoneId.systemDefault()

    /** 当前筛选的分类。null = 全部 */
    private var filter: String? = null

    /** 全量数据，筛选在内存里做（待办量级很小） */
    private var allTodos: List<Todo> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTodoBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = TodoAdapter(
            onToggleDone = { todo -> toggleDone(todo) },
            onClick = { todo -> showEditDialog(todo) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter
        binding.fabAdd.setOnClickListener { showEditDialog(null) }

        buildFilterChips()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                database.todoDao().observeAll().collect { todos ->
                    allTodos = todos
                    applyFilter()
                }
            }
        }
    }

    // ---------------- 分类筛选 ----------------

    private fun buildFilterChips() {
        val row = binding.filterRow
        row.removeAllViews()
        val entries = listOf<Pair<String?, Int>>(
            null to R.string.todo_filter_all
        ) + TodoCategory.ALL.map { it to 0 }

        entries.forEach { (category, labelRes) ->
            val chip = TextView(requireContext()).apply {
                text = category ?: getString(labelRes)
                textSize = 13f
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setOnClickListener {
                    filter = category
                    renderFilterChips()
                    applyFilter()
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) })
        }
        renderFilterChips()
    }

    private fun renderFilterChips() {
        val row = binding.filterRow
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i) as TextView
            val selected = (i == 0 && filter == null) ||
                (i > 0 && filter == TodoCategory.ALL[i - 1])
            chip.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                if (selected) {
                    setColor(com.unischedule.ui.theme.ThemeApplier.accentOf(requireContext()))
                } else {
                    setColor(0x00000000)
                    setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
                }
            }
            chip.setTextColor(
                if (selected) android.graphics.Color.WHITE
                else resolveAttr(com.google.android.material.R.attr.colorOnSurface)
            )
        }
    }

    private fun applyFilter() {
        val list = if (filter == null) allTodos else allTodos.filter { it.category == filter }
        adapter.submitList(list)
        binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmpty.text = if (allTodos.isEmpty()) {
            getString(R.string.todo_empty)
        } else {
            getString(R.string.todo_empty_filter, filter.orEmpty())
        }
    }

    // ---------------- 勾选 ----------------

    private fun toggleDone(todo: Todo) {
        viewLifecycleOwner.lifecycleScope.launch {
            val next = !todo.done
            database.todoDao().setDone(
                todo.id, next, if (next) System.currentTimeMillis() else null
            )
            // 勾掉后不再提醒；取消勾选则重新排
            TodoReminderScheduler.reschedule(requireContext().applicationContext)
        }
    }

    // ---------------- 新增 / 编辑 ----------------

    private fun showEditDialog(edit: Todo?) {
        val ctx = requireContext()
        val density = resources.displayMetrics.density

        // 草稿状态（对话框取消则全部丢弃）
        var category = edit?.category ?: TodoCategory.HOMEWORK
        var dueAt: Long? = edit?.dueAt
        var mode = edit?.reminder ?: TodoReminderMode.NONE
        var customAt: Long? = edit?.customRemindAt

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }

        val inputTitle = TextInputEditText(ctx).apply {
            hint = getString(R.string.todo_title_hint)
            setText(edit?.title.orEmpty())
            isSingleLine = true
        }
        container.addView(
            com.google.android.material.textfield.TextInputLayout(ctx).apply {
                hint = getString(R.string.todo_title_hint)
                addView(inputTitle)
            }
        )

        // 分类：等宽色点按钮
        container.addView(sectionLabel(getString(R.string.todo_category_label)))
        val categoryRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val categoryButtons = mutableListOf<TextView>()
        TodoCategory.ALL.forEach { name ->
            val btn = TextView(ctx).apply {
                text = name
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                setOnClickListener {
                    category = name
                    renderCategoryButtons(categoryButtons, category)
                }
            }
            categoryButtons += btn
            categoryRow.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        container.addView(categoryRow)
        renderCategoryButtons(categoryButtons, category)

        // 截止时间。先建视图再接监听 —— 监听里要引用它自己，
        // 写在 apply 块里会用到还没赋值的变量
        container.addView(sectionLabel(getString(R.string.todo_due_label)))
        val dueButton = TextView(ctx).apply {
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
        }
        dueButton.setOnClickListener {
            pickDue { picked ->
                dueAt = picked
                renderDue(dueButton, dueAt)
            }
        }

        // 常用截止时间一键设置：多数待办不是「今天」就是「明天」，
        // 每次都走两轮日期+时间选择器太磨人
        val quickRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val quickButtons = mutableListOf<TextView>()
        listOf(
            getString(R.string.todo_due_quick_today) to 0,
            getString(R.string.todo_due_quick_tomorrow) to 1,
            getString(R.string.todo_due_quick_weekend) to 2,
            getString(R.string.todo_due_quick_custom) to -1
        ).forEach { (label, offsetDays) ->
            val chip = TextView(ctx).apply {
                text = label
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
                }
                setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
            }
            chip.setOnClickListener {
                if (offsetDays >= 0) {
                    dueAt = defaultDueAt(offsetDays)
                    renderDue(dueButton, dueAt)
                } else {
                    pickDue(initial = dueAt) { picked ->
                        dueAt = picked
                        renderDue(dueButton, dueAt)
                    }
                }
            }
            quickButtons += chip
            quickRow.addView(
                chip,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(4) }
            )
        }
        container.addView(quickRow)
        container.addView(dueButton)
        renderDue(dueButton, dueAt)

        // 提醒方式
        container.addView(sectionLabel(getString(R.string.todo_remind_label)))
        val modeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val modeButtons = linkedMapOf<Int, TodoReminderMode>()
        listOf(
            TodoReminderMode.CUSTOM to R.string.todo_remind_custom,
            TodoReminderMode.FREE_TIME to R.string.todo_remind_free,
            TodoReminderMode.NONE to R.string.todo_remind_none
        ).forEach { (m, labelRes) ->
            val rb = RadioButton(ctx).apply {
                id = View.generateViewId()
                text = getString(labelRes)
                textSize = 14f
                isChecked = m == mode
                setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
            }
            modeButtons[rb.id] = m
            modeGroup.addView(rb)
        }
        // 自定义提醒时刻（同样先建后接监听）
        val customButton = TextView(ctx).apply {
            textSize = 13f
            setPadding(dp(36), 0, 0, dp(8))
            visibility = if (mode == TodoReminderMode.CUSTOM) View.VISIBLE else View.GONE
        }
        customButton.setOnClickListener {
            pickDue(initial = customAt) { picked ->
                customAt = picked
                renderCustom(customButton, customAt)
            }
        }
        modeGroup.addView(customButton)
        renderCustom(customButton, customAt)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            mode = modeButtons[checkedId] ?: TodoReminderMode.NONE
            customButton.visibility =
                if (mode == TodoReminderMode.CUSTOM) View.VISIBLE else View.GONE
        }
        container.addView(modeGroup)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (edit == null) R.string.todo_add_title else R.string.todo_edit_title)
            .setView(androidx.core.widget.NestedScrollView(ctx).apply { addView(container) })
            .setPositiveButton(R.string.action_save) { _, _ ->
                save(edit, inputTitle.text?.toString()?.trim().orEmpty(), category, dueAt, mode, customAt)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .apply { if (edit != null) setNeutralButton(R.string.todo_delete) { _, _ -> delete(edit) } }
            .show()
    }

    private fun sectionLabel(text: String) = TextView(requireContext()).apply {
        this.text = text
        textSize = 12f
        setPadding(0, dp(12), 0, dp(2))
        setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun renderCategoryButtons(buttons: List<TextView>, selected: String) {
        buttons.forEach { btn ->
            val isSelected = btn.text == selected
            btn.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (isSelected) CategoryStyle.color(selected) else 0x00000000)
                if (!isSelected) setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
            }
            btn.setTextColor(
                if (isSelected) android.graphics.Color.WHITE
                else resolveAttr(com.google.android.material.R.attr.colorOnSurface)
            )
        }
    }

    private fun renderDue(button: TextView, dueAt: Long?) {
        button.text = dueAt?.let { fmtDateTime(it) } ?: getString(R.string.todo_due_unset)
        button.setTextColor(
            if (dueAt != null) resolveAttr(com.google.android.material.R.attr.colorPrimary)
            else resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        )
    }

    private fun renderCustom(button: TextView, at: Long?) {
        button.text = at?.let { getString(R.string.todo_remind_at, fmtDateTime(it)) }
            ?: getString(R.string.todo_remind_at_unset)
        button.setTextColor(
            if (at != null) resolveAttr(com.google.android.material.R.attr.colorPrimary)
            else resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        )
    }

    /**
     * 常用截止时间：今天 / 明天 / 本周末，统一取当天 20:00。
     *
     * 20:00 是个务实的默认值：作业多半在晚上交，而 23:59 会让「剩 0 天」
     * 一直挂到半夜，反而看不出紧迫。
     */
    private fun defaultDueAt(offsetDays: Int): Long {
        val today = LocalDate.now(zone)
        val date = when (offsetDays) {
            0 -> today
            1 -> today.plusDays(1)
            else -> {
                // 本周末 = 最近的周六；今天就是周六则用今天
                val daysToSaturday = (6 - today.dayOfWeek.value + 7) % 7
                today.plusDays(daysToSaturday.toLong())
            }
        }
        return date.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
    }

    /** 先选日期再选时间；确认后回调 epoch millis */
    private fun pickDue(initial: Long? = null, onPicked: (Long) -> Unit) {
        val zone = this.zone
        val start = initial?.let { Instant.ofEpochMilli(it).atZone(zone) }
            ?: LocalDate.now(zone).atTime(20, 0).atZone(zone)
        DatePickerDialog(
            requireContext(),
            { _, year, month, day ->
                TimePickerDialog(
                    requireContext(),
                    { _, hour, minute ->
                        onPicked(
                            LocalDate.of(year, month + 1, day).atTime(hour, minute)
                                .atZone(zone).toInstant().toEpochMilli()
                        )
                    },
                    start.hour, start.minute, true
                ).show()
            },
            start.year, start.monthValue - 1, start.dayOfMonth
        ).show()
    }

    private fun save(
        edit: Todo?,
        title: String,
        category: String,
        dueAt: Long?,
        mode: TodoReminderMode,
        customAt: Long?
    ) {
        if (title.isBlank()) {
            toast(getString(R.string.todo_title_required))
            return
        }
        if (mode == TodoReminderMode.CUSTOM && customAt == null) {
            toast(getString(R.string.todo_remind_time_required))
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val todo = (edit ?: Todo(title = title)).copy(
                title = title,
                category = category,
                dueAt = dueAt,
                reminderMode = mode.name,
                customRemindAt = if (mode == TodoReminderMode.CUSTOM) customAt else null,
                // 提醒方式变了就清掉旧的空闲排程，交给 scheduler 重算
                scheduledFreeAt = null
            )
            if (edit == null) database.todoDao().insert(todo)
            else database.todoDao().update(todo)
            TodoReminderScheduler.reschedule(requireContext().applicationContext)
        }
    }

    private fun delete(todo: Todo) {
        viewLifecycleOwner.lifecycleScope.launch {
            database.todoDao().delete(todo)
            TodoReminderScheduler.reschedule(requireContext().applicationContext)
        }
    }

    // ---------------- 工具 ----------------

    private fun fmtDateTime(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zone)
            .format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (requireContext().theme.resolveAttribute(attr, tv, true)) tv.data
        else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        android.widget.Toast.makeText(requireContext(), message, android.widget.Toast.LENGTH_SHORT)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
