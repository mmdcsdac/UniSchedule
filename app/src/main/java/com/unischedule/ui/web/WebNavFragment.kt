package com.unischedule.ui.web

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Bookmark
import com.unischedule.databinding.FragmentWebNavBinding
import kotlinx.coroutines.launch

/**
 * 常用网站页：分类书签列表 + 添加/删除。
 *
 * 点击书签打开 [WebViewActivity]（记一次访问，影响排序）；
 * 长按弹删除确认；右下 FAB 添加新站点。
 *
 * 书签数据来自 Room Flow —— 增删后列表自动刷新，
 * 与课表页共用「数据驱动 UI」的模式。
 */
class WebNavFragment : Fragment() {

    private var _binding: FragmentWebNavBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: BookmarkAdapter

    private val database by lazy { (requireActivity().application as UniScheduleApp).database }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWebNavBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = BookmarkAdapter(
            onOpen = { bookmark -> openBookmark(bookmark) },
            onLongPress = { bookmark -> showItemMenu(bookmark) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter

        binding.fabAdd.setOnClickListener { showAddDialog() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                database.bookmarkDao().observeAll().collect { bookmarks ->
                    adapter.submitList(buildSections(bookmarks))
                    binding.tvEmpty.visibility =
                        if (bookmarks.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    // ---------------- 打开 ----------------

    private fun openBookmark(bookmark: Bookmark) {
        viewLifecycleOwner.lifecycleScope.launch {
            database.bookmarkDao().recordVisit(bookmark.id)
        }
        startActivity(
            WebViewActivity.intent(requireContext(), bookmark)
        )
    }

    // ---------------- 增删 ----------------

    private fun showAddDialog(edit: Bookmark? = null) {
        val input = TextInputEditText(requireContext()).apply {
            hint = getString(R.string.web_add_url_hint)
            setText(edit?.url ?: "https://")
            isSingleLine = true
        }
        val inputTitle = TextInputEditText(requireContext()).apply {
            hint = getString(R.string.web_add_title_hint)
            setText(edit?.title ?: "")
            isSingleLine = true
        }

        val container = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
            addView(inputTitle)
            addView(
                input,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = pad / 2 }
            )
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (edit == null) R.string.web_add_title else R.string.web_edit_title)
            .setView(container)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val title = inputTitle.text?.toString()?.trim().orEmpty()
                val url = input.text?.toString()?.trim().orEmpty()
                saveBookmark(edit, title, url)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun saveBookmark(edit: Bookmark?, title: String, url: String) {
        if (title.isBlank() || !url.startsWith("http")) {
            toast(getString(R.string.web_add_invalid))
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            if (edit == null) {
                database.bookmarkDao().insert(
                    Bookmark(title = title, url = url)
                )
            } else {
                database.bookmarkDao().update(edit.copy(title = title, url = url))
            }
        }
    }

    /**
     * 长按菜单：打开 / 编辑 / 删除。
     *
     * 长按直接删太粗暴（误触就没了），先给一个菜单让用户选。
     */
    private fun showItemMenu(bookmark: Bookmark) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(bookmark.title)
            .setItems(
                arrayOf(
                    getString(R.string.web_menu_open),
                    getString(R.string.web_menu_edit),
                    getString(R.string.action_delete)
                )
            ) { _, which ->
                when (which) {
                    0 -> openBookmark(bookmark)
                    1 -> showAddDialog(bookmark)
                    else -> confirmDelete(bookmark)
                }
            }
            .show()
    }

    private fun confirmDelete(bookmark: Bookmark) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(bookmark.title)
            .setMessage(R.string.web_delete_confirm)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    database.bookmarkDao().delete(bookmark)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ---------------- 分组展平 ----------------

    /**
     * 按分类展平成 [分类头, 条目...] 列表。
     * 无分类的书签归到「其它」；分类顺序按书签出现顺序（DAO 已排好序）。
     */
    private fun buildSections(bookmarks: List<Bookmark>): List<BookmarkRow> {
        val rows = mutableListOf<BookmarkRow>()
        val seen = LinkedHashSet<String>()
        bookmarks.forEach { bookmark ->
            val category = bookmark.category?.takeIf { it.isNotBlank() }
                ?: getString(R.string.web_category_other)
            if (seen.add(category)) {
                rows += BookmarkRow.Header(category)
            }
            rows += BookmarkRow.Item(bookmark)
        }
        return rows
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(requireContext(), message, android.widget.Toast.LENGTH_SHORT)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
