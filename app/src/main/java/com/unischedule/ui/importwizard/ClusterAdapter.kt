package com.unischedule.ui.importwizard

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.R
import com.unischedule.databinding.ItemClusterBinding
import com.unischedule.databinding.ItemClusterOptionBinding
import com.unischedule.parser.ClusterChoice
import com.unischedule.parser.ConflictCluster
import com.unischedule.parser.ConflictOption
import java.time.Instant
import java.time.ZoneId

/**
 * 冲突簇选择列表：每个簇一道单选题。
 *
 * 选项有「全部导入」（默认）/ 各平行选项 / 「都不导入」。
 * 默认「全部导入」而不是「选第一个」：用户可能直接点导入，
 * 此时**多导入**是可恢复的（删掉重来），**少导入**是不可察觉的
 * （直到期末才发现少了一门课）。
 */
class ClusterAdapter(
    private val onChoice: (String, ClusterChoice) -> Unit
) : ListAdapter<ClusterAdapter.Row, ClusterAdapter.VH>(DIFF) {

    data class Row(val cluster: ConflictCluster, val choice: ClusterChoice)

    class VH(val binding: ItemClusterBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemClusterBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = getItem(position)
        val b = holder.binding
        val ctx = b.root.context

        val titles = row.cluster.options.map { it.title }.distinct()
        b.tvClusterTitle.text = if (titles.size == 1) {
            titles.first()
        } else {
            ctx.getString(R.string.cluster_multi_title, titles.size)
        }
        b.tvClusterHint.text =
            ctx.getString(R.string.cluster_hint, row.cluster.optionCount)

        // 重建选项列表。先清监听再清子项，否则 removeAllViews 会触发
        // 旧 radio 的 onCheckedChanged，把状态又写回去一次。
        b.radioGroup.setOnCheckedChangeListener(null)
        b.radioGroup.removeAllViews()

        addOption(
            b, label = ctx.getString(R.string.cluster_import_all),
            hint = ctx.getString(R.string.cluster_import_all_hint),
            checked = row.choice is ClusterChoice.ImportAll
        ) { onChoice(row.cluster.key, ClusterChoice.ImportAll) }

        row.cluster.options.forEach { option ->
            addOption(
                b,
                label = optionLabel(ctx, option),
                hint = optionHint(ctx, option),
                checked = (row.choice as? ClusterChoice.OnlyOne)?.optionId == option.optionId
            ) { onChoice(row.cluster.key, ClusterChoice.OnlyOne(option.optionId)) }
        }

        addOption(
            b, label = ctx.getString(R.string.cluster_import_none),
            hint = ctx.getString(R.string.cluster_import_none_hint),
            checked = row.choice is ClusterChoice.ImportNone
        ) { onChoice(row.cluster.key, ClusterChoice.ImportNone) }
    }

    private fun addOption(
        b: ItemClusterBinding,
        label: String,
        hint: String?,
        checked: Boolean,
        onPick: () -> Unit
    ) {
        val item = ItemClusterOptionBinding.inflate(
            LayoutInflater.from(b.root.context), b.radioGroup, false
        )
        item.radio.isChecked = checked
        item.tvOptionLabel.text = label
        item.tvOptionHint.text = hint
        item.tvOptionHint.visibility = if (hint.isNullOrBlank()) View.GONE else View.VISIBLE

        // 整行可点：手机上点一个小圆钮太难点中。
        // RadioButton 自身设成不可点，避免与整行点击重复触发。
        item.root.setOnClickListener {
            item.radio.isChecked = true
            onPick()
        }
        b.radioGroup.addView(item.root)
    }

    /** 主标签：有分组名就带上，否则只用课名（体育选课那种就是不同课名） */
    private fun optionLabel(ctx: android.content.Context, option: ConflictOption): String =
        option.groupTag?.takeIf { it.isNotBlank() }
            ?.let { ctx.getString(R.string.cluster_option_label, option.title, it) }
            ?: option.title

    /**
     * 副标题：让用户认出「这是我选的那个」。
     * 光看「第5组」三个字没人记得住，带上老师、地点、次数才有可能。
     */
    private fun optionHint(ctx: android.content.Context, option: ConflictOption): String {
        val parts = mutableListOf<String>()
        option.teacher?.takeIf { it.isNotBlank() }?.let { parts += it }
        option.location?.takeIf { it.isNotBlank() }?.let { parts += it }
        if (option.eventCount > 0) {
            parts += ctx.getString(R.string.cluster_option_times, option.eventCount)
        }
        if (option.firstStart > 0) {
            val date = Instant.ofEpochMilli(option.firstStart)
                .atZone(ZoneId.systemDefault()).toLocalDate()
            parts += ctx.getString(
                R.string.cluster_option_from, "${date.monthValue}月${date.dayOfMonth}日"
            )
        }
        return parts.joinToString(" · ")
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.cluster.key == b.cluster.key
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
