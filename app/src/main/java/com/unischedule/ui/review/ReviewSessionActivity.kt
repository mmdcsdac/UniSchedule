package com.unischedule.ui.review

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.unischedule.R
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.databinding.ActivityReviewSessionBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.model.GradeResult
import com.unischedule.review.model.ReviewSessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 软件内滑动答题（ViewPager2，一页一题）。
 *
 * ## 数据流
 *
 * 1. `ReviewRepository.buildSession()` 在 IO 线程按三重加权选出 N 题（每题的选项已洗牌）
 * 2. 交给 [ReviewPageAdapter] 渲染；**判分与解析都在适配器里**（它拿得到展示顺序）
 * 3. 用户提交 → 回调到这里 → 写回 `answer_records` 与题目调度状态（SM-2）
 *
 * ## 为什么题目列表一次查全
 *
 * 一次练习默认 20 题，整个题库也就几百到几千题；一次查完再在内存里排序，
 * 比「每滑一页查一次库」简单得多，也不会出现滑回上一题时数据变了。
 */
class ReviewSessionActivity : AppCompatActivity(), ReviewPageAdapter.Callbacks {

    private lateinit var binding: ActivityReviewSessionBinding

    private val repository by lazy { ReviewRepository.of(this) }

    private var items: List<ReviewSessionItem> = emptyList()
    private var adapter: ReviewPageAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewSessionBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.btnFinish.setOnClickListener { finish() }

        loadSession()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun loadSession() {
        val course = intent.getStringExtra(EXTRA_COURSE)
        val tag = intent.getStringExtra(EXTRA_TAG)

        binding.tvProgress.setText(R.string.review_import_reading)
        lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                runCatching { repository.buildSession(course = course, tag = tag) }
                    .getOrDefault(emptyList())
            }
            if (session.isEmpty()) {
                Toast.makeText(this@ReviewSessionActivity, R.string.review_empty_session, Toast.LENGTH_LONG)
                    .show()
                finish()
                return@launch
            }
            showSession(session)
        }
    }

    private fun showSession(session: List<ReviewSessionItem>) {
        items = session
        val pageAdapter = ReviewPageAdapter(session, ReviewPageAdapter.Mode.IN_APP, this)
        adapter = pageAdapter
        binding.pager.adapter = pageAdapter

        binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateHeader(position)
            }
        })

        updateHeader(0)
    }

    /** 顶部进度 + 课程名 + 最后一页的完成条 */
    private fun updateHeader(position: Int) {
        val total = items.size
        if (total == 0) return
        val safe = position.coerceIn(0, total - 1)
        binding.tvProgress.text = getString(R.string.review_progress, safe + 1, total)
        binding.tvCourse.text = items[safe].question.course

        val isLast = safe == total - 1
        binding.summaryBar.visibility = if (isLast) View.VISIBLE else View.GONE
        if (isLast) {
            val a = adapter
            binding.tvSummary.text = getString(
                R.string.review_summary,
                a?.answeredCount ?: 0,
                a?.correctCount ?: 0
            )
        }
    }

    /**
     * 提交一页后写回数据库。
     *
     * 注意用**后台线程**：Room 的 suspend 函数虽然自身切线程，
     * 但这里还包了 SM-2 计算与 JSON 编码，统一放 IO 更稳妥。
     */
    override fun onAnswered(
        position: Int,
        item: ReviewSessionItem,
        correct: Boolean,
        selectedOriginal: List<String>,
        grade: GradeResult
    ) {
        updateHeader(binding.pager.currentItem)

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    repository.submitAnswer(
                        questionId = item.question.id,
                        userAnswer = selectedOriginal,
                        correct = correct,
                        seed = item.seed,
                        source = ReviewAnswerRecord.SOURCE_IN_APP
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_COURSE = "extra_course"
        const val EXTRA_TAG = "extra_tag"

        fun intent(context: Context, course: String? = null, tag: String? = null): Intent =
            Intent(context, ReviewSessionActivity::class.java)
                .putExtra(EXTRA_COURSE, course)
                .putExtra(EXTRA_TAG, tag)
    }
}
