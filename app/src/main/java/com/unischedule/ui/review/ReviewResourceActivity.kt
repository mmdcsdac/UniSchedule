package com.unischedule.ui.review

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.data.entity.ReviewResource
import com.unischedule.databinding.ActivityReviewResourceBinding
import com.unischedule.databinding.ActivityReviewResourceDetailBinding
import com.unischedule.databinding.ItemReviewResourceBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.markdown.LiteMarkdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P1 学习资料阅读页（只读，不进入 SM-2）。
 *
 * 课程 → 章节筛选后列出资源条目，点开看正文。
 * 资源**只用于阅读**，不参与出题与调度（README 第 6 节第 4 条）。
 * 正文先保护数学段再做轻量 Markdown 渲染；图片只从本包本地文件加载，
 * 不执行正文脚本、不请求远程图片。
 */
class ReviewResourceActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewResourceBinding
    private val repository by lazy { ReviewRepository.of(this) }

    private var packId: String = ""
    private var allResources: List<ReviewResource> = emptyList()
    private var course: String? = null
    private var chapter: String? = null

    private val adapter = ResourceAdapter { openDetail(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewResourceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        packId = intent.getStringExtra(EXTRA_PACK_ID) ?: ""
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        binding.btnPickCourse.setOnClickListener { pickCourse() }
        binding.btnPickChapter.setOnClickListener { pickChapter() }

        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun load() {
        lifecycleScope.launch {
            allResources = withContext(Dispatchers.IO) {
                repository.resourcesByPack(packId)
            }
            if (allResources.isEmpty()) {
                binding.tvEmpty.visibility = View.VISIBLE
                binding.recycler.visibility = View.GONE
            } else {
                binding.tvEmpty.visibility = View.GONE
                binding.recycler.visibility = View.VISIBLE
                render()
            }
        }
    }

    private fun render() {
        val filtered = allResources
            .filter { course == null || it.course == course }
            .filter { chapter == null || it.chapter == chapter }
        adapter.submit(filtered)
    }

    private fun pickCourse() {
        val courses = allResources.map { it.course }.distinct().sorted()
        if (courses.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.review_pick_course)
            .setItems(courses.toTypedArray()) { _, which ->
                course = courses[which]
                chapter = null
                render()
            }
            .show()
    }

    private fun pickChapter() {
        val pool = allResources.filter { course == null || it.course == course }
        val chapters = pool.map { it.chapter }.distinct().sorted()
        if (chapters.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("选择章节")
            .setItems(chapters.toTypedArray()) { _, which ->
                chapter = chapters[which]
                render()
            }
            .show()
    }

    private fun openDetail(resource: ReviewResource) {
        val detail = ActivityReviewResourceDetailBinding.inflate(layoutInflater)
        detail.tvTitle.text = resource.title
        val meta = buildString {
            append(resource.sourceLabel)
            if (resource.page != null) append(" · 第 ${resource.page} 页")
            if (resource.chapter.isNotBlank()) append(" · ${resource.chapter}")
        }
        detail.tvSource.text = meta
        detail.tvBody.text = LiteMarkdown.render(resource.bodyMd)

        // 图片只从本包本地文件加载；缺图时显示来源文字，不请求远程
        val asset = resource.asset
        if (!asset.isNullOrBlank()) {
            val file = File(filesDir, "review_assets/$packId/${asset.substringAfterLast('/')}")
            if (file.exists()) {
                val bitmap = BitmapFactory.decodeFile(file.absolutePath)
                if (bitmap != null) {
                    detail.imgSlide.setImageBitmap(bitmap)
                    detail.imgSlide.visibility = View.VISIBLE
                }
            }
        }

        MaterialAlertDialogBuilder(this)
            .setView(detail.root)
            .setPositiveButton(R.string.review_resource_back_answer, null)
            .show()
    }

    private class ResourceAdapter(
        private val onClick: (ReviewResource) -> Unit
    ) : RecyclerView.Adapter<ResourceAdapter.Holder>() {

        private var items: List<ReviewResource> = emptyList()

        fun submit(list: List<ReviewResource>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemReviewResourceBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return Holder(b)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) =
            holder.bind(items[position])

        override fun getItemCount(): Int = items.size

        inner class Holder(private val b: ItemReviewResourceBinding) :
            RecyclerView.ViewHolder(b.root) {
            fun bind(r: ReviewResource) {
                b.tvKind.text = when (r.kind) {
                    "lecture" -> "精讲"
                    "term" -> "名词"
                    "memory" -> "速记"
                    "exam_focus" -> "考点"
                    "textbook" -> "教材"
                    "preview" -> "预习"
                    "selftest" -> "自测"
                    "note", "excerpt" -> "笔记"
                    else -> "资料"
                }
                b.tvTitle.text = r.title
                b.tvSource.text = buildString {
                    append(r.sourceLabel)
                    append(" · ")
                    append(r.chapter)
                }
                b.root.setOnClickListener { onClick(r) }
            }
        }
    }

    companion object {
        const val EXTRA_PACK_ID = "pack_id"
    }
}
