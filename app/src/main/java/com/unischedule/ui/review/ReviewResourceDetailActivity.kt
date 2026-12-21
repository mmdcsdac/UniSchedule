package com.unischedule.ui.review

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.data.entity.ReviewResource
import com.unischedule.databinding.ActivityReviewResourceDetailBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.ReviewSettings
import com.unischedule.review.json.LiteJson
import com.unischedule.review.markdown.LiteMarkdown
import com.unischedule.review.model.ResourcePresentation
import com.unischedule.review.util.LocalImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 学习资料整页阅读页。
 *
 * 两种入口：
 *  - 资料目录点条目：传 [EXTRA_PACK_ID] + [EXTRA_RESOURCE_ID]
 *  - 题后「查看讲义」：额外传 [EXTRA_RETURN_TO_QUESTION]=true，
 *    `finish()` 后回到答题页，作答现场（ViewPager 位置、已选答案、解析展开）不丢。
 *
 * 渲染按资料 kind 分流：课件按目录与页码翻页，词条补英文，速记/考点回看原页，
 * 自查先问后展开，摘录按关联顺序展示多图。图片全部走后台采样，不在 UI 线程解码。
 */
class ReviewResourceDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewResourceDetailBinding
    private val repository by lazy { ReviewRepository.of(this) }
    private var currentPackId = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewResourceDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val packId = intent.getStringExtra(EXTRA_PACK_ID).orEmpty()
        val resourceId = intent.getStringExtra(EXTRA_RESOURCE_ID).orEmpty()
        currentPackId = packId

        if (packId.isBlank() || resourceId.isBlank()) {
            showNotFound()
            return
        }

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val resource = repository.resource(packId, resourceId)
                // 同包资料只查一次，供目录/翻页/回看/多图解析复用
                resource to if (resource == null) emptyList() else repository.resourcesByPack(packId)
            }
            val resource = result.first
            if (resource == null) {
                showNotFound()
                return@launch
            }
            render(resource, result.second)
        }
    }

    private fun showNotFound() {
        binding.tvTitle.setText(R.string.review_resource_not_found)
        binding.tvBody.text = ""
        binding.imgSlide.visibility = View.GONE
    }

    private fun render(resource: ReviewResource, all: List<ReviewResource>) {
        binding.tvTitle.text = ResourcePresentation.displayTitle(resource.title, resource.english)
        val meta = buildString {
            append(resource.sourceLabel)
            if (resource.page != null) append(" · 第 ${resource.page} 页")
            if (resource.chapter.isNotBlank()) append(" · ${resource.chapter}")
        }
        binding.tvSource.text = meta
        binding.tvBody.text = LiteMarkdown.render(resource.bodyMd)

        binding.navContainer.removeAllViews()
        binding.navContainer.visibility = View.GONE
        binding.extrasContainer.removeAllViews()
        binding.imgSlide.visibility = View.GONE
        loadAsset(resource.asset, binding.imgSlide)

        when (ResourcePresentation.kindOf(resource.kind)) {
            ResourcePresentation.Kind.LECTURE -> renderLecture(resource, all)
            ResourcePresentation.Kind.TERM -> Unit // 英文名已在标题里补齐
            ResourcePresentation.Kind.LINKED -> renderLinked(resource, all)
            ResourcePresentation.Kind.RECALL -> renderRecall(resource)
            ResourcePresentation.Kind.READ_ONLY -> renderReadOnly(resource, all)
        }

        addButton("练习相关题") { practiceRelated(resource.id) }
        maybeAskCourseAlias(resource)
    }

    /** 从讲义反查引用它的题，只练这些题；不靠章节文字跨包瞎匹配 */
    private fun practiceRelated(resourceId: String) {
        lifecycleScope.launch {
            val ids = withContext(Dispatchers.IO) {
                repository.relatedQuestionIds(listOf(resourceId))
            }
            if (ids.isEmpty()) {
                Toast.makeText(
                    this@ReviewResourceDetailActivity,
                    "这份讲义还没有关联练习题",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            startActivity(ReviewSessionActivity.intent(this@ReviewResourceDetailActivity, questionIds = ids))
        }
    }

    /**
     * 课程名对不上课表时让用户确认一次对应关系。确认后写进设置，
     * 调度器据此匹配当天课程与考试日期；已对应过就不再打扰。
     */
    private fun maybeAskCourseAlias(resource: ReviewResource) {
        if (resource.course.isBlank()) return
        lifecycleScope.launch {
            val titles = withContext(Dispatchers.IO) { repository.timetableCourses() }
            val settings = ReviewSettings(this@ReviewResourceDetailActivity)
            if (titles.isEmpty() || settings.aliasFor(resource.course) in titles) return@launch
            addButton("把「${resource.course}」对应到课表课程") { button ->
                MaterialAlertDialogBuilder(this@ReviewResourceDetailActivity)
                    .setTitle("选择课表里的课程名")
                    .setItems(titles.toTypedArray()) { _, which ->
                        settings.setCourseAlias(resource.course, titles[which])
                        Toast.makeText(
                            this@ReviewResourceDetailActivity,
                            "已记住对应关系",
                            Toast.LENGTH_SHORT
                        ).show()
                        button.visibility = View.GONE
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        }
    }

    /** 课件：显示目录，按页码在同一套课件（sourceLabel 相同）内翻页 */
    private fun renderLecture(resource: ReviewResource, all: List<ReviewResource>) {
        val outline = ResourcePresentation.outline(resource.outlineJson)
        if (outline.isNotEmpty()) {
            binding.extrasContainer.addView(sectionText("课件目录：${outline.joinToString(" → ")}"))
        }
        val pages = all.filter { it.kind == "lecture" }
            .map { ResourcePresentation.Page(it.id, it.sourceLabel, it.page) }
        val (prev, next) = ResourcePresentation.pageNeighbors(
            resource.id, resource.sourceLabel, pages
        )
        if (prev != null || next != null) {
            binding.navContainer.visibility = View.VISIBLE
            if (prev != null) addNavButton("← 上一页") { openResource(prev) }
            if (next != null) addNavButton("下一页 →") { openResource(next) }
        }
    }

    /** 速记 / 考点：related_ids 指向的原页，点击压栈打开，返回时回到本页 */
    private fun renderLinked(resource: ReviewResource, all: List<ReviewResource>) {
        val linked = LiteJson.decodeListOrEmpty(resource.relatedIdsJson)
            .mapNotNull { id -> all.firstOrNull { it.id == id } }
        if (linked.isEmpty()) return
        binding.extrasContainer.addView(sectionText("回看原页"))
        linked.forEach { target ->
            addButton(target.title) { openResource(target.id) }
        }
    }

    /** 自查：recall[].q/a 先问后展开；answer_md 单独「核对答案」，不写进正确率 */
    private fun renderRecall(resource: ReviewResource) {
        val recalls = ResourcePresentation.recall(resource.recallJson)
        recalls.forEachIndexed { index, item ->
            binding.extrasContainer.addView(sectionText("${index + 1}. ${item.question}"))
            val answer = answerView(item.answer)
            binding.extrasContainer.addView(answer)
            addButton("展开答案") { button ->
                answer.visibility = View.VISIBLE
                button.visibility = View.GONE
            }
        }
        if (!resource.answerMd.isNullOrBlank()) {
            val answer = answerView(resource.answerMd!!)
            binding.extrasContainer.addView(answer)
            addButton("核对答案") { button ->
                answer.visibility = View.VISIBLE
                button.visibility = View.GONE
            }
        }
    }

    /** 摘录 / 未知类型：按 related_ids 顺序显示关联资源的图片，正文只读 */
    private fun renderReadOnly(resource: ReviewResource, all: List<ReviewResource>) {
        val assets = LiteJson.decodeListOrEmpty(resource.relatedIdsJson)
            .mapNotNull { id -> all.firstOrNull { it.id == id } }
            .mapNotNull { it.asset?.takeIf { a -> a.isNotBlank() } }
        if (assets.isEmpty()) return
        binding.extrasContainer.addView(sectionText("相关摘录"))
        assets.forEach { asset ->
            val image = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                visibility = View.GONE
                contentDescription = getString(R.string.review_resource_title)
            }
            binding.extrasContainer.addView(image)
            loadAsset(asset, image)
        }
    }

    /** 只从本包校验过的本地目录取图；后台采样，缺图留空不请求远程 */
    private fun loadAsset(asset: String?, imageView: ImageView) {
        if (asset.isNullOrBlank()) {
            imageView.visibility = View.GONE
            return
        }
        val file = File(filesDir, "review_assets/$currentPackId/${asset.substringAfterLast('/')}")
        val targetWidth = resources.displayMetrics.widthPixels
        lifecycleScope.launch {
            val bitmap = LocalImageLoader.load(file, targetWidth, 1400)
            if (bitmap != null) {
                imageView.setImageBitmap(bitmap)
                imageView.visibility = View.VISIBLE
            }
        }
    }

    private fun openResource(id: String) {
        startActivity(Intent(this, ReviewResourceDetailActivity::class.java).apply {
            putExtra(EXTRA_PACK_ID, currentPackId)
            putExtra(EXTRA_RESOURCE_ID, id)
            putExtra(
                EXTRA_RETURN_TO_QUESTION,
                intent.getBooleanExtra(EXTRA_RETURN_TO_QUESTION, false)
            )
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun sectionText(text: String): TextView = TextView(this).apply {
        this.text = text
        alpha = 0.8f
        textSize = 15f
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun answerView(text: String): TextView = TextView(this).apply {
        this.text = LiteMarkdown.render(text)
        setTextIsSelectable(true)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }
    }

    private fun addButton(text: String, onClick: (Button) -> Unit) {
        val button = MaterialButton(this).apply {
            this.text = text
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        button.setOnClickListener { onClick(button) }
        binding.extrasContainer.addView(button)
    }

    private fun addNavButton(text: String, onClick: () -> Unit) {
        val button = MaterialButton(this).apply {
            this.text = text
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        button.setOnClickListener { onClick() }
        binding.navContainer.addView(button)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        const val EXTRA_PACK_ID = "pack_id"
        const val EXTRA_RESOURCE_ID = "resource_id"
        /** 从答题页跳来：返回时不关闭答题页，作答现场保持 */
        const val EXTRA_RETURN_TO_QUESTION = "return_to_question"
    }
}
