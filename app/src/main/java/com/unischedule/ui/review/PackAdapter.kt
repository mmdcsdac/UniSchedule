package com.unischedule.ui.review

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.R
import com.unischedule.data.entity.ReviewPack
import com.unischedule.databinding.ItemReviewPackBinding

/**
 * 题库包列表。
 *
 * 一行只做两件事：展示元信息、删除。包里的题不在这里展开 ——
 * 用户要的是「这个包还要不要」，不需要逐题浏览（逐题浏览是练习界面的事）。
 */
class PackAdapter(
    private val onDelete: (ReviewPack) -> Unit
) : RecyclerView.Adapter<PackAdapter.PackHolder>() {

    private val rows = ArrayList<ReviewPack>()

    fun submit(list: List<ReviewPack>) {
        rows.clear()
        rows.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PackHolder {
        val binding = ItemReviewPackBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return PackHolder(binding)
    }

    override fun onBindViewHolder(holder: PackHolder, position: Int) {
        holder.bind(rows[position], onDelete)
    }

    class PackHolder(private val binding: ItemReviewPackBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(pack: ReviewPack, onDelete: (ReviewPack) -> Unit) {
            val context = binding.root.context
            binding.tvPackName.text = pack.packName

            val author = pack.author?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.review_pack_unknown_author)
            // importedAt 存的是 "yyyy-MM-dd"，直接展示，不做二次格式化
            binding.tvPackMeta.text = context.getString(
                R.string.review_pack_meta, author, pack.questionCount, pack.importedAt
            )
            binding.btnDeletePack.setOnClickListener { onDelete(pack) }
        }
    }
}
