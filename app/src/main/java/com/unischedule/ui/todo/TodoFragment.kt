package com.unischedule.ui.todo

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.todo.TodoReminderScheduler
import com.unischedule.databinding.FragmentTodoBinding
import com.unischedule.widget.TodoEditorActivity
import kotlinx.coroutines.launch

/**
 * 待办页：作业 / 考试 / 阅读 / 日程等事项的增删改查。
 *
 * 顶部是分类筛选条（全部 + 各分类），下面按「未完成在前、按截止时间升序」排列。
 * 排序在 DAO 的 SQL 里做，UI 不再二次排序 —— 保证列表与数据库一致。
 *
 * 新增与编辑统一交给 [TodoEditorActivity]，与桌面组件「+」打开的是同一份完整表单，
 * 不再出现「从外面进功能变少」的问题。
 */
class TodoFragment : Fragment() {

    private var _binding: FragmentTodoBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: TodoAdapter
    private val database by lazy { (requireActivity().application as UniScheduleApp).database }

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
            onClick = { todo -> openEditor(todo.id) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter
        binding.fabAdd.setOnClickListener { openEditor(null) }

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

    private fun openEditor(id: Long?) {
        startActivity(
            Intent(requireContext(), TodoEditorActivity::class.java)
                .putExtra(TodoEditorActivity.EXTRA_EDIT_ID, id ?: -1L)
        )
    }

    // ---------------- 分类筛选 ----------------

    private fun buildFilterChips() {
        val row = binding.filterRow
        row.removeAllViews()
        val entries = listOf<Pair<String?, Int>>(
            null to R.string.todo_filter_all
        ) + TodoCategory.ALL.map { it to 0 }

        entries.forEach { (category, _) ->
            val chip = TextView(requireContext()).apply {
                text = category ?: getString(R.string.todo_filter_all)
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
        row.addView(TextView(requireContext()).apply {
            text = getString(R.string.todo_filter_settings)
            tag = "free_time_settings"
            textSize = 12f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(resolveAttr(com.google.android.material.R.attr.colorPrimary))
            setOnClickListener {
                startActivity(Intent(requireContext(), FreeTimeSettingsActivity::class.java))
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })
        renderFilterChips()
    }

    private fun renderFilterChips() {
        val row = binding.filterRow
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i) as TextView
            if (chip.tag == "free_time_settings") continue
            val selected = (i == 0 && filter == null) ||
                (i > 0 && filter == TodoCategory.ALL.getOrNull(i - 1))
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

    private fun toggleDone(todo: com.unischedule.data.entity.Todo) {
        viewLifecycleOwner.lifecycleScope.launch {
            val next = !todo.done
            database.todoDao().setDone(
                todo.id, next, if (next) System.currentTimeMillis() else null
            )
            // 勾掉后不再提醒；取消勾选则重新排
            TodoReminderScheduler.reschedule(requireContext().applicationContext)
            com.unischedule.widget.TodoWidget.refreshAll(requireContext())
        }
    }

    // ---------------- 工具 ----------------

    private fun resolveAttr(attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (requireContext().theme.resolveAttribute(attr, tv, true)) tv.data
        else 0xFF1A1C1E.toInt()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
