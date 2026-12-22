package com.unischedule.widget

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.entity.TodoReminderMode
import com.unischedule.data.todo.TodoReminderScheduler
import com.unischedule.ui.todo.CategoryStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 完整的新建 / 编辑待办页。
 *
 * 桌面组件「+」和 App 内「+」现在打开的是**同一个页面**，功能不再缩水：
 * 标题、分类、日程起止时间 / 截止时间、提醒方式一应俱全。
 *
 * 从桌面组件进入时带 [EXTRA_FROM_WIDGET] 且以 NEW_TASK 启动，
 * 保存（或取消）后 `finish()` 直接回桌面，不会掉进应用主界面。
 */
class TodoEditorActivity : AppCompatActivity() {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val timeFmt = DateTimeFormatter.ofPattern("M月d日 HH:mm")

    private var editing: Todo? = null
    private var category: String = TodoCategory.HOMEWORK
    private var startAt: Long? = null
    private var dueAt: Long? = null
    private var mode: TodoReminderMode = TodoReminderMode.NONE
    private var customAt: Long? = null

    private lateinit var inputTitle: TextInputEditText
    private lateinit var categoryButtons: MutableList<TextView>
    private lateinit var scheduleSection: LinearLayout
    private lateinit var dueSection: LinearLayout
    private lateinit var startButton: TextView
    private lateinit var endButton: TextView
    private lateinit var dueButton: TextView
    private lateinit var customButton: TextView
    private lateinit var freeTimeSettingsLink: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        val editId = intent.getLongExtra(EXTRA_EDIT_ID, -1L)
        lifecycleScope.launch {
            editing = if (editId > 0) {
                withContext(Dispatchers.IO) {
                    (application as UniScheduleApp).database.todoDao().getById(editId)
                }
            } else null
            renderForm()
        }
    }

    private fun renderForm() {
        val todo = editing
        category = todo?.category ?: TodoCategory.HOMEWORK
        startAt = todo?.startAt
        dueAt = todo?.dueAt
        mode = todo?.reminder ?: TodoReminderMode.NONE
        customAt = todo?.customRemindAt

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }

        inputTitle = TextInputEditText(this).apply {
            hint = getString(R.string.todo_title_hint)
            setText(todo?.title.orEmpty())
            isSingleLine = true
        }
        root.addView(TextInputLayout(this).apply {
            hint = getString(R.string.todo_title_hint)
            addView(inputTitle)
        })

        root.addView(label(getString(R.string.todo_category_label)))
        val categoryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        categoryButtons = mutableListOf()
        TodoCategory.ALL.forEach { name ->
            val btn = TextView(this).apply {
                text = name
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    if (category == TodoCategory.SCHEDULE && name != TodoCategory.SCHEDULE) {
                        // 从日程切回普通待办：起始时刻不再有意义
                        startAt = null
                    }
                    category = name
                    renderCategoryButtons()
                    renderTimeSections()
                }
            }
            categoryButtons += btn
            categoryRow.addView(btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(categoryRow)

        // ---- 日程：起止时间 ----
        scheduleSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        scheduleSection.addView(label(getString(R.string.todo_schedule_start_label)))
        startButton = TextView(this).apply { textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
        startButton.setOnClickListener {
            pickDateTime(startAt) { picked ->
                startAt = picked
                if (dueAt != null && dueAt!! <= picked) {
                    dueAt = picked + 60 * 60_000L // 结束不早于开始，默认顺延一小时
                }
                renderTimes()
            }
        }
        scheduleSection.addView(startButton)
        scheduleSection.addView(label(getString(R.string.todo_schedule_end_label)))
        endButton = TextView(this).apply { textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
        endButton.setOnClickListener {
            pickDateTime(dueAt ?: startAt) { picked ->
                dueAt = picked
                renderTimes()
            }
        }
        scheduleSection.addView(endButton)
        scheduleSection.addView(quickRow(
            listOf(
                getString(R.string.todo_schedule_quick_today) to 0,
                getString(R.string.todo_schedule_quick_tomorrow) to 1
            )
        ) { offset ->
            val date = LocalDate.now(zone).plusDays(offset.toLong())
            startAt = date.atTime(19, 0).atZone(zone).toInstant().toEpochMilli()
            dueAt = date.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
            renderTimes()
        })
        root.addView(scheduleSection)

        // ---- 普通待办：截止时间 ----
        dueSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dueSection.addView(label(getString(R.string.todo_due_label)))
        dueButton = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, dp(8)) }
        dueButton.setOnClickListener { pickDateTime(dueAt) { picked -> dueAt = picked; renderTimes() } }
        dueSection.addView(quickRow(
            listOf(
                getString(R.string.todo_due_quick_today) to 0,
                getString(R.string.todo_due_quick_tomorrow) to 1,
                getString(R.string.todo_due_quick_weekend) to 2,
                getString(R.string.todo_due_quick_custom) to -1
            )
        ) { offset ->
            if (offset >= 0) {
                dueAt = defaultDueAt(offset)
            } else {
                pickDateTime(dueAt) { picked -> dueAt = picked; renderTimes() }
            }
            renderTimes()
        })
        dueSection.addView(dueButton)
        root.addView(dueSection)

        // ---- 提醒方式 ----
        root.addView(label(getString(R.string.todo_remind_label)))
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val modeButtons = linkedMapOf<Int, TodoReminderMode>()
        listOf(
            TodoReminderMode.CUSTOM to R.string.todo_remind_custom,
            TodoReminderMode.FREE_TIME to R.string.todo_remind_free,
            TodoReminderMode.NONE to R.string.todo_remind_none
        ).forEach { (m, labelRes) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = getString(labelRes)
                textSize = 14f
                isChecked = m == mode
            }
            modeButtons[rb.id] = m
            modeGroup.addView(rb)
        }
        customButton = TextView(this).apply {
            textSize = 13f
            setPadding(dp(36), 0, 0, dp(8))
        }
        customButton.setOnClickListener {
            pickDateTime(customAt) { picked -> customAt = picked; renderTimes() }
        }
        modeGroup.addView(customButton)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            mode = modeButtons[checkedId] ?: TodoReminderMode.NONE
            customButton.visibility =
                if (mode == TodoReminderMode.CUSTOM) View.VISIBLE else View.GONE
            freeTimeSettingsLink.visibility =
                if (mode == TodoReminderMode.FREE_TIME) View.VISIBLE else View.GONE
        }
        root.addView(modeGroup)

        freeTimeSettingsLink = TextView(this).apply {
            text = getString(R.string.todo_free_time_settings)
            textSize = 12f
            setPadding(dp(36), dp(6), 0, dp(4))
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
            setOnClickListener {
                startActivity(
                    android.content.Intent(
                        this@TodoEditorActivity,
                        com.unischedule.ui.todo.FreeTimeSettingsActivity::class.java
                    )
                )
            }
        }
        root.addView(freeTimeSettingsLink)

        renderCategoryButtons()
        renderTimeSections()
        renderTimes()
        freeTimeSettingsLink.visibility =
            if (mode == TodoReminderMode.FREE_TIME) View.VISIBLE else View.GONE

        val scroll = android.widget.ScrollView(this).apply { addView(root) }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (todo == null) R.string.todo_add_title else R.string.todo_edit_title)
            .setView(scroll)
            .setPositiveButton(R.string.action_save) { _, _ -> save() }
            .setNegativeButton(R.string.action_cancel) { _, _ -> finish() }
        if (todo != null) {
            builder.setNeutralButton(R.string.todo_delete) { _, _ -> delete(todo) }
        }
        builder.setOnCancelListener { finish() }
        builder.show()
    }

    private fun renderCategoryButtons() {
        categoryButtons.forEach { btn ->
            val selected = btn.text == category
            btn.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (selected) CategoryStyle.color(category) else 0x00000000)
                if (!selected) setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
            }
            btn.setTextColor(
                if (selected) android.graphics.Color.WHITE
                else resolveAttr(com.google.android.material.R.attr.colorOnSurface)
            )
        }
    }

    private fun renderTimeSections() {
        val isSchedule = category == TodoCategory.SCHEDULE
        scheduleSection.visibility = if (isSchedule) View.VISIBLE else View.GONE
        dueSection.visibility = if (isSchedule) View.GONE else View.VISIBLE
    }

    private fun renderTimes() {
        startButton.text = startAt?.let { fmt(it) } ?: getString(R.string.todo_due_unset)
        endButton.text = dueAt?.let { fmt(it) } ?: getString(R.string.todo_due_unset)
        dueButton.text = dueAt?.let { fmt(it) } ?: getString(R.string.todo_due_unset)
        customButton.text = customAt?.let { getString(R.string.todo_remind_at, fmt(it)) }
            ?: getString(R.string.todo_remind_at_unset)
        listOf(startButton, endButton, dueButton, customButton).forEach { btn ->
            btn.setTextColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
        }
    }

    private fun save() {
        val title = inputTitle.text?.toString()?.trim().orEmpty()
        if (title.isEmpty()) {
            toast(getString(R.string.todo_title_required))
            return
        }
        if (category == TodoCategory.SCHEDULE) {
            if (startAt == null || dueAt == null) {
                toast(getString(R.string.todo_schedule_time_required))
                return
            }
            if (dueAt!! <= startAt!!) {
                toast(getString(R.string.todo_schedule_range_invalid))
                return
            }
        }
        if (mode == TodoReminderMode.CUSTOM && customAt == null) {
            toast(getString(R.string.todo_remind_time_required))
            return
        }
        val saved = (editing ?: Todo(title = title)).copy(
            title = title,
            category = category,
            startAt = if (category == TodoCategory.SCHEDULE) startAt else null,
            dueAt = dueAt,
            reminderMode = mode.name,
            customRemindAt = if (mode == TodoReminderMode.CUSTOM) customAt else null,
            scheduledFreeAt = null
        )
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val dao = (application as UniScheduleApp).database.todoDao()
                if (editing == null) dao.insert(saved) else dao.update(saved)
                TodoReminderScheduler.reschedule(applicationContext)
                TodoWidget.refreshAll(this@TodoEditorActivity)
            }
            // 无论从组件还是 App 内进入，保存后都直接结束，不额外打开主界面
            finish()
        }
    }

    private fun delete(todo: Todo) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val dao = (application as UniScheduleApp).database.todoDao()
                dao.delete(todo)
                TodoReminderScheduler.reschedule(applicationContext)
                TodoWidget.refreshAll(this@TodoEditorActivity)
            }
            finish()
        }
    }

    private fun defaultDueAt(offsetDays: Int): Long {
        val today = LocalDate.now(zone)
        val date = when (offsetDays) {
            0 -> today
            1 -> today.plusDays(1)
            else -> today.plusDays(((6 - today.dayOfWeek.value + 7) % 7).toLong())
        }
        return date.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
    }

    private fun pickDateTime(initial: Long?, onPicked: (Long) -> Unit) {
        val start = initial?.let { Instant.ofEpochMilli(it).atZone(zone) }
            ?: LocalDate.now(zone).atTime(20, 0).atZone(zone)
        DatePickerDialog(
            this,
            { _, year, month, day ->
                TimePickerDialog(
                    this,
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

    private fun quickRow(
        items: List<Pair<String, Int>>,
        onClick: (Int) -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val ratio = if (items.size >= 4) 1f else 1.4f
        items.forEach { (label, value) ->
            val chip = TextView(context).apply {
                text = label
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), resolveAttr(com.google.android.material.R.attr.colorOutline))
                }
                setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurface))
                setOnClickListener { onClick(value) }
            }
            addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, ratio)
                .apply { marginEnd = dp(4) })
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        setPadding(0, dp(12), 0, dp(2))
        setTextColor(resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    private fun fmt(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zone).format(timeFmt)

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_EDIT_ID = "extra_todo_edit_id"
        const val EXTRA_FROM_WIDGET = "extra_todo_from_widget"
    }
}
