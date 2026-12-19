package com.unischedule.ui.importwizard

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.R
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.model.FieldRole
import com.unischedule.databinding.ItemMappingRoleBinding

/**
 * 列映射列表：一行一个 [FieldRole]，右侧下拉选列。
 *
 * 用 ListAdapter + DiffUtil 而不是 notifyDataSetChanged：
 * 用户每改一个角色会触发一次整体重绑，全量刷新会让已展开的下拉闪一下。
 */
class MappingAdapter(
    private val onRoleChanged: (FieldRole, Int?) -> Unit
) : ListAdapter<MappingAdapter.Row, MappingAdapter.VH>(DIFF) {

    /** 一行：一个角色 + 它的候选列 + 当前选中 */
    data class Row(
        val role: FieldRole,
        val columns: List<String>,
        /** 当前选中的列索引，null = 未映射 */
        val selectedColumn: Int?,
        /** 该角色的样值，取自第一条数据行，帮助用户确认选对了 */
        val sample: String?
    )

    class VH(val binding: ItemMappingRoleBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(
            ItemMappingRoleBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
        )

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = getItem(position)
        val b = holder.binding

        b.tvRole.text = b.root.context.getString(row.role.displayNameRes())
        b.tvRequired.visibility = if (row.role.required) View.VISIBLE else View.GONE

        // 样值：让用户能一眼看出「日期」列选的是不是真日期。
        // 光看表头名（尤其各校叫法不同）判断不了。
        b.tvSample.text = row.sample?.let {
            b.root.context.getString(R.string.mapping_sample, it)
        } ?: b.root.context.getString(R.string.mapping_sample_empty)

        // 「不映射」永远排第一项 —— 可选角色必须能取消映射，
        // 否则用户被自动猜测的结果困住，改不回去。
        val labels = buildList {
            add(b.root.context.getString(R.string.mapping_none))
            addAll(row.columns.mapIndexed { i, h ->
                if (h.isBlank()) b.root.context.getString(R.string.mapping_blank_column, i + 1)
                else h
            })
        }
        b.spinner.adapter = ArrayAdapter(
            b.root.context,
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )

        // +1：第 0 项是「不映射」，列索引 i 对应标签 i+1
        b.spinner.setSelection((row.selectedColumn ?: -1) + 1, false)

        b.spinner.onItemSelectedListener = object :
            android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long
            ) {
                val column = if (pos == 0) null else pos - 1
                // 只在真的变了的时候回调，否则 setSelection 会触发一次假变更，
                // 造成「打开页面就标记为已修改」
                if (column != row.selectedColumn) onRoleChanged(row.role, column)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.role == b.role
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}

/**
 * 角色的中文名。
 *
 * 直接写 when 而不是给 [FieldRole] 加资源 id：
 * FieldRole 在 data 层（纯 Kotlin，不依赖 Android 资源），
 * 把 R 引用塞进去会让 data 层没法在 JVM 单测里直接跑。
 */
fun FieldRole.displayNameRes(): Int = when (this) {
    FieldRole.DATE -> R.string.role_date
    FieldRole.DAY_OF_WEEK -> R.string.role_day_of_week
    FieldRole.PERIOD -> R.string.role_period
    FieldRole.TIME_RANGE -> R.string.role_time_range
    FieldRole.WEEK -> R.string.role_week
    FieldRole.COURSE_NAME -> R.string.role_course_name
    FieldRole.COURSE_CODE -> R.string.role_course_code
    FieldRole.COURSE_CATEGORY -> R.string.role_course_category
    FieldRole.TEACHING_MODE -> R.string.role_teaching_mode
    FieldRole.CONTENT -> R.string.role_content
    FieldRole.TEACHER -> R.string.role_teacher
    FieldRole.TEACHER_TITLE -> R.string.role_teacher_title
    FieldRole.LOCATION -> R.string.role_location
    FieldRole.GROUP_NAME -> R.string.role_group_name
    FieldRole.GROUP_COUNT -> R.string.role_group_count
    FieldRole.CLASS_GROUP -> R.string.role_class_group
    FieldRole.CREDIT_HOURS -> R.string.role_credit_hours
    FieldRole.LANGUAGE -> R.string.role_language
    FieldRole.DEPARTMENT -> R.string.role_department
    FieldRole.CLASS_NAME -> R.string.role_class_name
    FieldRole.STUDENT_COUNT -> R.string.role_student_count
    FieldRole.REMARK -> R.string.role_remark
}

/** 取角色在某条数据行上的值，用作样值 */
fun ColumnMapping.sampleFor(role: FieldRole, row: List<String?>?): String? {
    val col = columnOf(role) ?: return null
    return row?.getOrNull(col)?.takeIf { it.isNotBlank() }
}
