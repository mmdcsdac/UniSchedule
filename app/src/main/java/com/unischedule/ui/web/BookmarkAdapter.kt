package com.unischedule.ui.web

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.unischedule.data.entity.Bookmark
import com.unischedule.databinding.ItemBookmarkBinding
import com.unischedule.databinding.ItemBookmarkHeaderBinding

/**
 * 书签列表：分类头 + 书签行 两种条目。
 *
 * 分组由 [WebNavFragment] 展平为 section 列表再交进来 ——
 * Adapter 只关心「这是不是分组头」，不关心分组逻辑。
 */
/** 一行条目：要么是分类头，要么是书签 */
sealed interface BookmarkRow {
    data class Header(val category: String) : BookmarkRow
    data class Item(val bookmark: Bookmark) : BookmarkRow
}

class BookmarkAdapter(
    private val onOpen: (Bookmark) -> Unit,
    private val onLongPress: (Bookmark) -> Unit
) : ListAdapter<BookmarkRow, RecyclerView.ViewHolder>(DIFF) {

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ITEM = 1

        val DIFF = object : DiffUtil.ItemCallback<BookmarkRow>() {
            override fun areItemsTheSame(a: BookmarkRow, b: BookmarkRow) = when {
                a is BookmarkRow.Header && b is BookmarkRow.Header -> a.category == b.category
                a is BookmarkRow.Item && b is BookmarkRow.Item -> a.bookmark.id == b.bookmark.id
                else -> false
            }

            override fun areContentsTheSame(a: BookmarkRow, b: BookmarkRow) = a == b
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is BookmarkRow.Header -> TYPE_HEADER
        is BookmarkRow.Item -> TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            TYPE_HEADER -> HeaderVH(
                ItemBookmarkHeaderBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )
            else -> ItemVH(
                ItemBookmarkBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is BookmarkRow.Header -> (holder as HeaderVH).binding.tvHeader.text = row.category
            is BookmarkRow.Item -> bindItem((holder as ItemVH).binding, row.bookmark)
        }
    }

    private fun bindItem(b: ItemBookmarkBinding, bookmark: Bookmark) {
        b.tvTitle.text = bookmark.title
        b.tvUrl.text = bookmark.url

        // 图标：书签名的第一个字 + 按名字 hash 出的底色。
        // 没有 favicon 下载逻辑（需要网络 + 缓存，收益远小于成本），
        // 首字圆点足够用户在列表里一眼定位。
        val first = bookmark.title.trim().firstOrNull()?.toString() ?: "?"
        b.tvIcon.text = first
        b.tvIcon.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(bookmark.color ?: iconColor(bookmark.title))
        }

        b.root.setOnClickListener { onOpen(bookmark) }
        b.root.setOnLongClickListener {
            onLongPress(bookmark)
            true
        }
    }

    private fun iconColor(title: String): Int {
        // 一组柔和的深色调，白字圆点上可读
        val palette = intArrayOf(
            0xFF3D5AFE.toInt(), 0xFF00897B.toInt(), 0xFFE65100.toInt(),
            0xFF7B1FA2.toInt(), 0xFFC2185B.toInt(), 0xFF3949AB.toInt()
        )
        return palette[(title.hashCode() and Int.MAX_VALUE) % palette.size]
    }

    class HeaderVH(val binding: ItemBookmarkHeaderBinding) :
        RecyclerView.ViewHolder(binding.root)

    class ItemVH(val binding: ItemBookmarkBinding) :
        RecyclerView.ViewHolder(binding.root)
}
