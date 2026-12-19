package com.unischedule.ui.todo

import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.databinding.ItemTodoBinding
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 待办列表。
 *
 * 每张卡片：勾选框 + 标题 + 分类色点 + 截止倒计时。
 * 完成的条目划线置灰（不删——用户需要看到「我做完了什么」）。
 */
class TodoAdapter(
    private val onToggleDone: (Todo) -> Unit,
    private val onClick: (Todo) -> Unit
) : ListAdapter<Todo, TodoAdapter.VH>(DIFF) {

    class VH(val binding: ItemTodoBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemTodoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val todo = getItem(position)
        val b = holder.binding
        val ctx = b.root.context

        b.tvTitle.text = todo.title

        // 完成态：划线 + 置灰。用 alpha 而不是直接改颜色，
        // 深色/浅色主题下都不用另配一套颜色
        b.tvTitle.paintFlags = if (todo.done) {
            b.tvTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        } else {
            b.tvTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        }
        b.tvTitle.alpha = if (todo.done) 0.45f else 1f

        // 分类色点
        b.tvCategory.text = todo.category
        b.tvCategory.setTextColor(CategoryStyle.color(todo.category))
        b.dot.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(CategoryStyle.color(todo.category))
        }

        // 倒计时
        val due = DueText.of(todo, ctx)
        if (due == null) {
            b.tvDue.visibility = View.GONE
        } else {
            b.tvDue.visibility = View.VISIBLE
            b.tvDue.text = due.text
            b.tvDue.setTextColor(due.color)
        }

        // 勾选框：先设状态再接监听，避免复用时误触发
        b.check.setOnCheckedChangeListener(null)
        b.check.isChecked = todo.done
        b.check.setOnCheckedChangeListener { _, _ -> onToggleDone(todo) }

        b.root.setOnClickListener { onClick(todo) }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Todo>() {
            override fun areItemsTheSame(a: Todo, b: Todo) = a.id == b.id
            override fun areContentsTheSame(a: Todo, b: Todo) = a == b
        }
    }
}

/** 截止时间的展示文案与颜色 */
data class DueLabel(val text: String, val color: Int)

/**
 * 把截止时刻翻译成「人话」。
 *
 * 「剩 3 天」比「2026-09-14 23:59」有用得多 —— 用户关心的是还剩多少时间。
 * 过期用红色，今天截止用橙色，其余用次级文字色。
 */
object DueText {

    fun of(todo: Todo, ctx: android.content.Context): DueLabel? {
        val dueAt = todo.dueAt ?: return null
        val zone = ZoneId.systemDefault()
        val dueDate = Instant.ofEpochMilli(dueAt).atZone(zone).toLocalDate()
        val today = LocalDate.now(zone)
        val days = ChronoUnit.DAYS.between(today, dueDate)

        val warn = ctx.getColor(com.unischedule.R.color.brand_error)
        val soon = 0xFFE65100.toInt()
        val normal = ctx.getColor(com.unischedule.R.color.brand_on_surface_variant)

        return when {
            todo.done -> DueLabel(ctx.getString(com.unischedule.R.string.todo_done), normal)
            days < 0 -> DueLabel(
                ctx.getString(com.unischedule.R.string.todo_overdue, -days), warn
            )
            days == 0L -> DueLabel(ctx.getString(com.unischedule.R.string.todo_due_today), soon)
            days == 1L -> DueLabel(ctx.getString(com.unischedule.R.string.todo_due_tomorrow), soon)
            else -> DueLabel(
                ctx.getString(com.unischedule.R.string.todo_due_in_days, days), normal
            )
        }
    }
}

/** 分类 → 颜色。与 CoursePalette 同理：纯数据放代码里，避免为取色绕 Context */
object CategoryStyle {

    private val MAP = mapOf(
        TodoCategory.HOMEWORK to 0xFF3D5AFE.toInt(), // 作业 - 蓝
        TodoCategory.EXAM to 0xFFC62828.toInt(),     // 考试 - 红
        TodoCategory.READING to 0xFF2E7D32.toInt(),  // 阅读 - 绿
        TodoCategory.OTHER to 0xFF7B1FA2.toInt()     // 其它 - 紫
    )

    fun color(category: String): Int =
        MAP[category] ?: 0xFF6B7280.toInt()
}
