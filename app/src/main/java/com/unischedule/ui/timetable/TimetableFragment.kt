package com.unischedule.ui.timetable

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.databinding.FragmentTimetableBinding
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 周视图课表。
 *
 * 数据完全由 Room Flow 驱动：导入向导写库后这里自动刷新，
 * 不用任何「导入完成」回调。周切换（上一周/下一周/今天/周次选择器）
 * 只是改 ViewModel 里的 currentMonday，同一套渲染逻辑。
 */
class TimetableFragment : Fragment() {

    private var _binding: FragmentTimetableBinding? = null
    private val binding get() = _binding!!

    private val viewModel: TimetableViewModel by activityViewModels()

    /**
     * 当前正在显示的弹窗。
     *
     * 网格的点击没有去抖：快速连点同一块会连续触发多次回调。
     * 与其在 View 里做时序判断，不如在弹窗前检查 —— 已有一个弹窗就忽略，
     * 同时弹窗关闭时清掉引用。周次选择器同样处理。
     */
    private var openDialog: android.app.Dialog? = null

    /** 日视图的分页适配器（一页一天） */
    private lateinit var dayAdapter: DayPagerAdapter

    /** 最近一次渲染的整周事件。日视图按天切片复用它，避免每页都查库 */
    private var latestWeekEvents: List<ScheduleEvent> = emptyList()

    /** 最近一次的学期边界，日视图用它决定日期范围 */
    private var latestBounds: SemesterBounds? = null

    /** 数据库里一条课程都没有。从日视图切回周视图时要用它恢复空状态 */
    private var hasNoCourses = false

    private val zone: ZoneId = ZoneId.systemDefault()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
    private val monthDayFmt = DateTimeFormatter.ofPattern("M月d日")

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTimetableBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnPrevWeek.setOnClickListener {
            binding.weekContent.animateSwitch(toLeft = false) { viewModel.goPrevWeek() }
        }
        binding.btnNextWeek.setOnClickListener {
            binding.weekContent.animateSwitch(toLeft = true) { viewModel.goNextWeek() }
        }
        binding.btnToday.setOnClickListener { viewModel.goToday() }
        binding.tvWeekLabel.setOnClickListener { showWeekPicker() }
        binding.timetableGrid.onSlotClick = { _, _, events ->
            showEventDetail(events)
        }

        setupDayView()
        setupWeekSwipe()

        // 空状态：一条课都没有时整屏换成引导文案
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.isEmpty, viewModel.todos) { noCourses, todos ->
                    noCourses && todos.isEmpty()
                }.collect { empty ->
                    hasNoCourses = empty
                    // 日视图开着时不抢它的显示权
                    if (binding.dayContent.visibility != View.VISIBLE) {
                        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
                        binding.weekContent.visibility = if (empty) View.GONE else View.VISIBLE
                    }
                }
            }
        }

        // 周数据 + 学期边界 + 作息表：三者齐了才渲染
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    viewModel.events,
                    viewModel.bounds,
                    viewModel.activePeriodTable,
                    viewModel.todos
                ) { ev, bounds, table, todos ->
                    render(ev, bounds, table, todos)
                    Unit
                }.collect { }
            }
        }
    }

    private fun render(
        events: List<ScheduleEvent>,
        bounds: SemesterBounds?,
        periodTable: com.unischedule.parser.PeriodTimeTable,
        todos: List<com.unischedule.data.entity.Todo>
    ) {
        val monday = viewModel.currentMonday.value
        val periodCount = bounds?.maxPeriodEnd ?: BlockLayout.MAX_PERIOD
        // 日程待办转成课表事件，与课程一起并排布局；截止待办画成虚线
        val scheduleTodos = TodoTimetableOverlay.scheduleEvents(
            todos, monday, zone, periodTable, periodCount
        )
        val allEvents = events + scheduleTodos
        latestWeekEvents = allEvents
        latestBounds = bounds

        // 外观（底色/底图/表头色/分割线色）统一在这里注入
        val appearance = TimetableBackgroundStore(requireContext())
        binding.timetableGrid.setBackgroundStore(appearance)
        binding.weekNavBar.setBackgroundColor(
            appearance.headerColor
                ?: resolveAttr(com.google.android.material.R.attr.colorSurface)
        )
        binding.weekHeader.setBackgroundColor(
            appearance.headerColor ?: android.graphics.Color.TRANSPARENT
        )
        binding.weekHeader.setHeaderBackground(appearance.headerColor)
        // 导航条上的按钮文字跟着背景明暗走；没自定义时回落到主题色
        val navTextColor = appearance.headerColor
            ?.let { if (isLight(it)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
            ?: resolveAttr(com.google.android.material.R.attr.colorPrimary)
        listOf(binding.btnPrevWeek, binding.btnToday, binding.btnNextWeek, binding.btnDayView)
            .forEach { it.setTextColor(navTextColor) }
        binding.tvWeekLabel.setTextColor(
            appearance.headerColor?.let { navTextColor }
                ?: resolveAttr(com.google.android.material.R.attr.colorOnSurface)
        )
        binding.weekHeader.setWeek(monday, zone)
        binding.timetableGrid.setData(
            BlockLayout.layout(allEvents, periodCount, zone, periodTable),
            periodCount
        )
        binding.timetableGrid.setDeadlineMarkers(
            TodoTimetableOverlay.deadlineMarkers(todos, monday, zone, periodTable, periodCount)
        )

        // 周标签：日期范围 · 第 N 周（周次拿不到就只显示日期范围）
        val mondayDate = WeekMath.mondayDate(monday, zone)
        val sundayDate = mondayDate.plusDays(6)
        val range = getString(
            R.string.timetable_date_range,
            mondayDate.format(monthDayFmt), sundayDate.format(monthDayFmt)
        )
        val weekNumber = viewModel.weekNumberOf(monday, events)
        binding.tvWeekLabel.text = if (weekNumber != null) {
            getString(R.string.timetable_week_label, range, weekNumber)
        } else {
            range
        }
    }

    // ---------------- 周次选择器 ----------------

    private fun showWeekPicker() {
        if (openDialog?.isShowing == true) return
        val bounds = viewModel.bounds.value ?: return
        val maxWeek = bounds.maxWeek ?: return
        val week1Monday = bounds.week1Monday ?: return

        val labels = (1..maxWeek).map { week ->
            val start = WeekMath.dateAt(week1Monday, 0, zone).plusWeeks((week - 1).toLong())
            getString(R.string.timetable_week_option, week, start.format(monthDayFmt))
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.timetable_week_picker_title)
            .setItems(labels.toTypedArray()) { _, which ->
                viewModel.jumpToWeek(which + 1)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
        trackDialog(dialog)
    }

    private fun trackDialog(dialog: android.app.Dialog) {
        openDialog = dialog
        dialog.setOnDismissListener { if (openDialog === dialog) openDialog = null }
    }

    // ---------------- 课程详情 ----------------

    /**
     * 点一个格子弹出的详情。
     *
     * 合并的平行班（PBL 11 组）会逐组列出；单条课程列出完整元数据。
     * Phase 5/6 会在这里加「导出日历」「设闹铃」按钮。
     */
    private fun showEventDetail(events: List<ScheduleEvent>) {
        if (events.isEmpty()) return
        // 快速连点同一块会连续触发：已有一个弹窗就不再弹
        if (openDialog?.isShowing == true) return
        val ctx = requireContext()

        // 日程待办是叠加层，不写 schedule_event 表：点开只展示与跳转编辑，
        // 不能落到课程详情的提醒/改色逻辑上去改 id=0 的假记录。
        if (events.all { it.remark == com.unischedule.data.entity.TodoCategory.SCHEDULE }) {
            val first = events.first()
            val todoId = first.fingerprint.substringAfterLast('-').toLongOrNull() ?: -1L
            val body = "${first.title}\n${fmt(first.startTime)} – ${fmt(first.endTime)}"
            trackDialog(
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(com.unischedule.R.string.todo_category_schedule)
                    .setMessage(body)
                    .setPositiveButton(com.unischedule.R.string.todo_edit_title) { _, _ ->
                        startActivity(
                            android.content.Intent(ctx, com.unischedule.widget.TodoEditorActivity::class.java)
                                .putExtra(com.unischedule.widget.TodoEditorActivity.EXTRA_EDIT_ID, todoId)
                        )
                    }
                    .setNegativeButton(R.string.action_confirm, null)
                    .show()
            )
            return
        }

        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        events.forEach { e ->
            val title = ctx.getString(R.string.event_detail_title, e.title) +
                if (e.eventType == com.unischedule.data.model.EventType.EXAM) {
                    " ［${ctx.getString(R.string.event_type_exam)}］"
                } else {
                    ""
                }
            container.addView(
                label(ctx, title, bold = true)
            )

            val lines = mutableListOf<Pair<String, String>>()
            lines += ctx.getString(R.string.event_time) to
                "${e.startTime.let { fmt(it) }} – ${fmt(e.endTime)}" +
                (e.weekNumber?.let { "（第${it}周）" } ?: "")
            e.location?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_location) to it
            }
            e.teacher?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_teacher) to it
            }
            e.groupTag?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_group) to it
            }
            e.teachingMode?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_mode) to it
            }
            e.courseCategory?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_category) to it
            }
            e.content?.takeIf { it.isNotBlank() }?.let {
                lines += ctx.getString(R.string.event_content) to it
            }

            lines.forEach { (k, v) ->
                container.addView(label(ctx, "$k：$v"))
            }
        }

        // 「这节课提醒」开关：单条课只管自己；合并块（平行班）统一控制整块。
        // 改完立刻重排闹铃 —— 开关的语义是「例外」，不属于全局模式。
        val allReminderEnabled = events.all { it.reminderEnabled }
        val reminderSwitch = com.google.android.material.materialswitch.MaterialSwitch(ctx).apply {
            text = getString(R.string.event_reminder_switch)
            isChecked = allReminderEnabled
        }

        // 每节课的提前时间（自定义模式下生效；全局模式下这个值只是事件默认值）
        val leadMinutes = intArrayOf(5, 10, 15, 20, 30, 45, 60)
        val leadRow = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        leadRow.addView(label(ctx, getString(R.string.event_reminder_lead)))
        val leadSpinner = android.widget.Spinner(ctx).apply {
            adapter = android.widget.ArrayAdapter(
                ctx, android.R.layout.simple_spinner_dropdown_item,
                leadMinutes.map { getString(R.string.reminder_minutes_fmt, it) }
            )
            setSelection(
                leadMinutes.indexOf(events.first().reminderMinutesBefore).coerceAtLeast(0)
            )
        }
        leadRow.addView(
            leadSpinner,
            android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        leadRow.visibility = if (allReminderEnabled) android.view.View.VISIBLE else android.view.View.GONE

        val persistReminder = { enabled: Boolean, minutes: Int ->
            viewLifecycleOwner.lifecycleScope.launch {
                val app = (requireActivity().application as com.unischedule.UniScheduleApp)
                events.forEach {
                    app.database.scheduleEventDao().setReminderEnabled(it.id, enabled)
                    app.database.scheduleEventDao().setReminderMinutes(it.id, minutes)
                }
                com.unischedule.reminder.ReminderScheduler.reschedule(
                    requireContext().applicationContext
                )
            }
        }

        var userPickedLead = false // setSelection 会触发一次回调，别把默认值当修改
        leadSpinner.onItemSelectedListener = object :
            android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long
            ) {
                if (userPickedLead) {
                    persistReminder(allReminderEnabled, leadMinutes[pos])
                }
                userPickedLead = true
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        reminderSwitch.setOnCheckedChangeListener { _, checked ->
            leadRow.visibility = if (checked) android.view.View.VISIBLE else android.view.View.GONE
            persistReminder(checked, leadMinutes[leadSpinner.selectedItemPosition])
        }

        container.addView(reminderSwitch)
        container.addView(leadRow)

        // 课程颜色：按课名统一设置（合并块里的平行班同色），改完课表立即重绘
        container.addView(colorRow(ctx, events))

        trackDialog(
            MaterialAlertDialogBuilder(ctx)
                .setView(container)
                .setPositiveButton(R.string.action_confirm, null)
                .show()
        )
    }

    /**
     * 周视图左右滑动切周：表头 + 网格整体跟手平移，达阈值后平滑滑出/滑入。
     *
     * 一屏放下整周之后，横向手势就空出来了 —— 拿它翻周比让用户去点
     * 左上角的小按钮顺手得多。
     *
     * 只在「水平位移明显大于竖直位移」时才算翻周：否则用户纵向滚课表
     * 时手指稍微斜一点就会误翻周（这是最招骂的一类交互 bug）。
     */
    private fun setupWeekSwipe() {
        binding.weekContent.setSlideTarget(binding.weekGridScroll)
        binding.weekContent.onSwipeLeft = { viewModel.goNextWeek() }
        binding.weekContent.onSwipeRight = { viewModel.goPrevWeek() }
    }

    // ---------------- 日视图（并行日程） ----------------

    /**
     * 日视图：一屏一天，纵向真实时间轴，时间重叠的课并排。
     *
     * 与周视图的**分工**：周视图回答「这周什么节奏」（7 天铺满一屏），
     * 日视图回答「今天几点到几点在哪上课」，并靠左右滑动逐天翻。
     */
    private fun setupDayView() {
        dayAdapter = DayPagerAdapter()
        binding.dayPager.adapter = dayAdapter

        binding.btnDayView.setOnClickListener { switchToDay() }
        binding.btnWeekView.setOnClickListener { switchToWeek() }
        binding.btnPrevDay.setOnClickListener { goToDay(binding.dayPager.currentItem - 1) }
        binding.btnNextDay.setOnClickListener { goToDay(binding.dayPager.currentItem + 1) }

        // 滑动翻页后更新日期标题
        binding.dayPager.registerOnPageChangeCallback(
            object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    renderDayLabel(position)
                }
            }
        )
    }

    /** 日期序列：覆盖整个学期（含前后各一周余量），没有数据时给前后 60 天 */
    private fun dayDates(bounds: SemesterBounds?): List<LocalDate> {
        val zone = this.zone
        val today = LocalDate.now(zone)
        val start = bounds?.week1Monday
            ?.let { WeekMath.mondayDate(it, zone) }
            ?: today.minusDays(60)
        val end = bounds?.latestEnd
            ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            ?.plusDays(7)
            ?: today.plusDays(60)
        val days = generateSequence(start) { it.plusDays(1) }
            .takeWhile { !it.isAfter(end) }
            .toList()
        return days.ifEmpty { listOf(today) }
    }

    /**
     * 切到日视图。
     *
     * 打开时定位到「当前显示周里离今天最近的那天」——
     * 用户多半是在周视图看某周，点日视图想看的就是那周的具体安排。
     */
    private fun switchToDay() {
        val dates = dayDates(latestBounds)
        dayAdapter.submit(dates, latestWeekEvents)
        binding.weekContent.visibility = View.GONE
        binding.emptyState.visibility = View.GONE
        binding.dayContent.visibility = View.VISIBLE

        val monday = WeekMath.mondayDate(viewModel.currentMonday.value, zone)
        val today = LocalDate.now(zone)
        // 当前周里离今天最近的那一天；不在本学期内时退回列表首日
        val preferred = if (!today.isBefore(monday) && today.isBefore(monday.plusDays(7))) {
            today
        } else {
            monday
        }
        val position = dates.indexOf(preferred).coerceAtLeast(0)
        binding.dayPager.setCurrentItem(position, false)
        renderDayLabel(position)
    }

    private fun switchToWeek() {
        binding.dayContent.visibility = View.GONE
        // 空状态由 isEmpty 的观察者维护在 hasNoCourses 里，这里照它恢复
        binding.emptyState.visibility = if (hasNoCourses) View.VISIBLE else View.GONE
        binding.weekContent.visibility = if (hasNoCourses) View.GONE else View.VISIBLE
    }

    private fun goToDay(position: Int) {
        if (position in 0 until dayAdapter.itemCount) {
            binding.dayPager.setCurrentItem(position, true)
        }
    }

    private fun renderDayLabel(position: Int) {
        val date = dayAdapter.dateAt(position) ?: return
        binding.tvDayLabel.text = getString(
            R.string.day_view_label,
            date.monthValue, date.dayOfMonth,
            getString(
                when (date.dayOfWeek.value) {
                    1 -> R.string.weekday_mon
                    2 -> R.string.weekday_tue
                    3 -> R.string.weekday_wed
                    4 -> R.string.weekday_thu
                    5 -> R.string.weekday_fri
                    6 -> R.string.weekday_sat
                    else -> R.string.weekday_sun
                }
            )
        )
    }

    /** ViewPager2 的一页 = 一天。数据按周给，跨周时自动回落到查库 */
    private inner class DayPagerAdapter :
        androidx.recyclerview.widget.RecyclerView.Adapter<DayPagerAdapter.VH>() {

        private var dates: List<LocalDate> = emptyList()

        /** 当前周的整周事件（来自 ViewModel 的 Flow），周内直接切片，不查库 */
        private var weekEvents: List<ScheduleEvent> = emptyList()

        fun submit(newDates: List<LocalDate>, events: List<ScheduleEvent>) {
            dates = newDates
            weekEvents = events
            notifyDataSetChanged()
        }

        fun dateAt(position: Int): LocalDate? = dates.getOrNull(position)

        override fun getItemCount(): Int = dates.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val scroll = androidx.core.widget.NestedScrollView(parent.context).apply {
                layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
                isFillViewport = true
            }
            val view = DayTimelineView(parent.context)
            scroll.addView(
                view,
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            return VH(scroll, view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val date = dates[position]
            // 只画这一天的事件：周内的直接用缓存切片，避免每页都查库
            val dayEvents = weekEvents.filter { event ->
                Instant.ofEpochMilli(event.startTime).atZone(zone).toLocalDate() == date
            }
            holder.timeline.setBackgroundStore(TimetableBackgroundStore(holder.itemView.context))
            holder.timeline.setDay(dayEvents, zone)
            holder.timeline.onBlockClick = { events -> showEventDetail(events) }
        }

        inner class VH(
            val scroll: androidx.core.widget.NestedScrollView,
            val timeline: DayTimelineView
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(scroll)
    }

    /**
     * 课程配色行：12 个预置色 + 「默认」。
     *
     * 颜色按**课名**统一设置（DAO 的 setColorByTitle），
     * 因为合并块里的平行班共用一种颜色才读得出来是一门课。
     * 写入后网格靠 Room Flow 自动重绘，无需手动刷新。
     */
    private fun colorRow(ctx: android.content.Context, events: List<ScheduleEvent>): android.view.View {
        val title = events.first().title
        val current = events.first().colorOverride
        val density = resources.displayMetrics.density

        val wrapper = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(0, (10 * density).toInt(), 0, 0)
        }
        wrapper.addView(label(ctx, getString(R.string.event_color_title)))

        val row = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        // 12 个预置色（与课表默认色板同一套，所见即所得）
        val palette = intArrayOf(
            0xFF3D5AFE.toInt(), 0xFF00897B.toInt(), 0xFF2E7D32.toInt(),
            0xFFE65100.toInt(), 0xFFC62828.toInt(), 0xFF7B1FA2.toInt(),
            0xFFC2185B.toInt(), 0xFF00838F.toInt(), 0xFF5D4037.toInt(),
            0xFF3949AB.toInt(), 0xFF558B2F.toInt(), 0xFFF57F17.toInt()
        )
        val size = (28 * density).toInt()

        fun apply(color: Int?) {
            viewLifecycleOwner.lifecycleScope.launch {
                val app = (requireActivity().application as com.unischedule.UniScheduleApp)
                app.database.scheduleEventDao().setColorByTitle(title, color)
            }
        }

        // 「默认」：清空 override，回到按课名 hash 取色
        row.addView(
            android.widget.TextView(ctx).apply {
                text = getString(R.string.event_color_default)
                textSize = 12f
                setTextColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
                setPadding((10 * density).toInt(), (6 * density).toInt(),
                    (10 * density).toInt(), (6 * density).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 6f * density
                    setStroke((1 * density).toInt(),
                        resolveAttr(com.google.android.material.R.attr.colorOutline))
                }
                setOnClickListener { apply(null) }
            },
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (6 * density).toInt() }
        )

        palette.forEach { color ->
            row.addView(
                android.view.View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(color)
                        // 当前颜色描一圈深色边，选中状态一目了然
                        if (current == color) {
                            setStroke((3 * density).toInt(),
                                resolveAttr(com.google.android.material.R.attr.colorOnSurface))
                        }
                    }
                    setOnClickListener { apply(color) }
                },
                android.widget.LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = (6 * density).toInt()
                }
            )
        }
        wrapper.addView(row)
        return wrapper
    }

    private fun label(ctx: android.content.Context, text: String, bold: Boolean = false) =
        android.widget.TextView(ctx).apply {
            this.text = text
            textSize = 14f
            setTextColor(
                if (bold) {
                    resolveAttr(com.google.android.material.R.attr.colorOnSurface)
                } else {
                    resolveAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
                }
            )
            setPadding(0, 4, 0, 4)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    /** 背景是否偏亮（决定其上的文字用黑还是白） */
    private fun isLight(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f > 0.6f
    }

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (requireContext().theme.resolveAttribute(attr, tv, true)) {
            tv.data
        } else {
            0xFF1A1C1E.toInt()
        }
    }

    private fun fmt(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(zone).format(timeFmt)

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
