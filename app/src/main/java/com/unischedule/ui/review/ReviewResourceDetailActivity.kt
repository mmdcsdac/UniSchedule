package com.unischedule.ui.review

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.unischedule.R
import com.unischedule.databinding.ActivityReviewResourceDetailBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.markdown.LiteMarkdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 学习资料整页阅读页。
 *
 * 之前点击资料是在目录页上弹一个小 Dialog，字小、图看不清；这里改成**整页**，
 * 与题目页同级的 Activity，支持公式（[LiteMarkdown]）和本包本地图片。
 *
 * 两种入口：
 *  - 资料目录点条目：传 [EXTRA_PACK_ID] + [EXTRA_RESOURCE_ID]
 *  - 题后「查看讲义」：额外传 [EXTRA_RETURN_TO_QUESTION]=true，
 *    `finish()` 后回到答题页，作答现场（ViewPager 位置、已选答案、解析展开）不丢。
 */
class ReviewResourceDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewResourceDetailBinding
    private val repository by lazy { ReviewRepository.of(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewResourceDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val packId = intent.getStringExtra(EXTRA_PACK_ID).orEmpty()
        val resourceId = intent.getStringExtra(EXTRA_RESOURCE_ID).orEmpty()

        if (packId.isBlank() || resourceId.isBlank()) {
            binding.tvTitle.setText(R.string.review_resource_not_found)
            binding.tvBody.text = ""
            return
        }

        lifecycleScope.launch {
            val resource = withContext(Dispatchers.IO) { repository.resource(packId, resourceId) }
            if (resource == null) {
                binding.tvTitle.setText(R.string.review_resource_not_found)
                binding.tvBody.text = ""
                return@launch
            }

            binding.tvTitle.text = resource.title
            val meta = buildString {
                append(resource.sourceLabel)
                if (resource.page != null) append(" · 第 ${resource.page} 页")
                if (resource.chapter.isNotBlank()) append(" · ${resource.chapter}")
            }
            binding.tvSource.text = meta
            // 公式已由 LiteMarkdown 交给 LiteMath 转成可读文本（上下标/分数/希腊字母）
            binding.tvBody.text = LiteMarkdown.render(resource.bodyMd)

            // 图片只从本包本地文件读；缺图时留空，不请求远程
            val asset = resource.asset
            if (!asset.isNullOrBlank()) {
                val file = File(filesDir, "review_assets/$packId/${asset.substringAfterLast('/')}")
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                }
                if (bitmap != null && file.exists()) {
                    binding.imgSlide.setImageBitmap(bitmap)
                    binding.imgSlide.visibility = View.VISIBLE
                }
            }
        }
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
