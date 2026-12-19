package com.unischedule.ui.review

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.databinding.ActivityReviewProgressBinding
import com.unischedule.databinding.DialogCourseProgressBinding
import com.unischedule.databinding.DialogLessonChecklistBinding
import com.unischedule.databinding.ItemCourseProgressBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.ReviewRepository.CourseProgressRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 学习进度（知识体系）。
 *
 * ## 它解决什么
 *
 * 出题只从「学过的 + 马上要学的」里挑：每门课记一个**已学课时数**，
 * 题的 `lesson_index` 超过 `已学 + 提前量 + 1` 就不出。这样：
 *  - 老师还没讲到的内容不会提前冒出来浪费你的时间；
 *  - 讲到哪儿、练到哪儿，进度条上一眼能看见。
 *
 * ## 课程调整怎么办
 *
 * 课表换教材、课程改名时，旧课程的进度可以用「继承进度」一键搬给新课，
 * 不用从第 1 课时重新数。
 *
 * ## 整体提前
 *
 * 老师赶进度（或自己预习）时，用「整体提前」把所有课程的有效边界往前推 N 课时，
 * 不用逐门改，也不用动题库里的 `lesson_index`。
 */
class ReviewProgressActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewProgressBinding

    private val repository by lazy { ReviewRepository.of(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewProgressBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.btnShiftEarlier.setOnClickListener { shiftAll(+1) }
        binding.btnShiftLater.setOnClickListener { shiftAll(-1) }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ==================== 列表 ====================

    private fun load() {
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching { repository.progressRows() }.getOrDefault(emptyList())
            }
            render(rows)
        }
    }

    private fun render(rows: List<CourseProgressRow>) {
        val container = binding.container
        container.removeAllViews()
        binding.tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(this)
        val accent = com.unischedule.ui.theme.ThemeApplier.accentOf(this)

        rows.forEach { row ->
            val item = ItemCourseProgressBinding.inflate(inflater, container, false)
            item.tvCourse.text = row.course

            val range = if (row.minLesson != null && row.maxLesson != null) {
                getString(R.string.review_progress_range, row.minLesson, row.maxLesson)
            } else {
                ""
            }
            item.tvDetail.text = getString(
                R.string.review_progress_row,
                row.learnedUnits,
                row.totalUnits,
                row.offsetUnits,
                row.questionCount,
                range
            )

            val total = row.totalUnits.takeIf { it > 0 }
            item.progress.setIndicatorColor(accent)
            if (total != null) {
                item.progress.setProgressCompat(
                    (row.effectiveLearned.toFloat() / total * 100).roundToInt().coerceIn(0, 100),
                    false
                )
            } else {
                // 不知道总课时：只显示一个小进度块（0 或 100），避免画出一条误导性的比例
                item.progress.setProgressCompat(0, false)
            }

            item.btnEdit.setOnClickListener { showEditDialog(row) }
            item.btnChecklist.setOnClickListener { showLessonChecklist(row) }
            item.btnInherit.setOnClickListener { showInheritDialog(row) }
            container.addView(item.root)
        }
    }

    // ==================== 编辑 ====================

    private fun showEditDialog(row: CourseProgressRow) {
        val dialogBinding = DialogCourseProgressBinding.inflate(layoutInflater)

        var learned = row.learnedUnits
        var total = row.totalUnits
        var offset = row.offsetUnits

        fun renderValues() {
            dialogBinding.tvLearned.text = learned.toString()
            dialogBinding.tvTotal.text = total.toString()
            dialogBinding.tvOffset.text = offset.toString()
            val boundary = (learned + offset).coerceAtLeast(0)
            dialogBinding.tvPreview.text = getString(
                R.string.review_progress_preview,
                boundary + ReviewRepository.LOOKAHEAD_UNITS,
                learned,
                offset
            )
        }
        renderValues()

        dialogBinding.btnLearnedMinus.setOnClickListener {
            learned = (learned - 1).coerceAtLeast(0); renderValues()
        }
        dialogBinding.btnLearnedPlus.setOnClickListener {
            learned += 1; renderValues()
        }
        dialogBinding.btnTotalMinus.setOnClickListener {
            total = (total - 1).coerceAtLeast(0); renderValues()
        }
        dialogBinding.btnTotalPlus.setOnClickListener {
            total += 1; renderValues()
        }
        // 注意：这里的 +/- 与「提前」语义相反（+ 是更提前）
        dialogBinding.btnOffsetPlus.setOnClickListener {
            offset = (offset + 1).coerceAtMost(ReviewRepository.MAX_OFFSET); renderValues()
        }
        dialogBinding.btnOffsetMinus.setOnClickListener {
            offset = (offset - 1).coerceAtLeast(-ReviewRepository.MAX_OFFSET); renderValues()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(row.course)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                save(row.course, learned, total, offset)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun save(course: String, learned: Int, total: Int, offset: Int) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { repository.saveProgress(course, learned, total, offset) }
            }
            Toast.makeText(this@ReviewProgressActivity, R.string.review_progress_saved, Toast.LENGTH_SHORT)
                .show()
            load()
        }
    }

    // ==================== 按课表勾选 ====================

    /**
     * 把课表里这门课的上课记录列成勾选项。
     *
     * 默认勾选规则 = 「日期已经过去（含今天）的第几次课」→ 用户只做微调；
     * 保存时：已学课时 = 勾选数量，总课时 = 上课记录数（0 则保留原值）。
     */
    private fun showLessonChecklist(row: CourseProgressRow) {
        lifecycleScope.launch {
            val lessons = withContext(Dispatchers.IO) {
                runCatching { repository.courseLessons(row.course) }.getOrDefault(emptyList())
            }
            if (lessons.isEmpty()) {
                Toast.makeText(
                    this@ReviewProgressActivity,
                    R.string.review_progress_lessons_empty,
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            val dialogBinding = DialogLessonChecklistBinding.inflate(layoutInflater)
            val boxes = ArrayList<CheckBox>(lessons.size)
            val pad = (4 * resources.displayMetrics.density).toInt()

            lessons.forEach { lesson ->
                val checkBox = CheckBox(this@ReviewProgressActivity).apply {
                    text = getString(
                        R.string.review_progress_lessons_item,
                        lesson.index,
                        lesson.dateText,
                        lesson.content
                    )
                    // 已经上过的默认勾上；已有进度比日期更靠前的也勾上
                    isChecked = lesson.passed || lesson.index <= row.learnedUnits
                    setPadding(0, pad, 0, pad)
                }
                dialogBinding.container.addView(checkBox)
                boxes += checkBox
            }

            fun updateSummary() {
                dialogBinding.tvSummary.text = getString(
                    R.string.review_progress_lessons_summary,
                    boxes.count { it.isChecked },
                    lessons.size
                )
            }
            boxes.forEach { cb ->
                cb.setOnCheckedChangeListener { _, _ -> updateSummary() }
            }
            updateSummary()

            MaterialAlertDialogBuilder(this@ReviewProgressActivity)
                .setTitle(row.course)
                .setView(dialogBinding.root)
                .setPositiveButton(R.string.action_confirm) { _, _ ->
                    val checked = boxes.count { it.isChecked }
                    save(row.course, checked, lessons.size, row.offsetUnits)
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    // ==================== 继承 ====================

    private fun showInheritDialog(target: CourseProgressRow) {
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching { repository.progressRows() }.getOrDefault(emptyList())
            }
            // 只有「设过进度」的课程才值得继承
            val sources = rows.filter {
                it.course != target.course &&
                    (it.learnedUnits > 0 || it.totalUnits > 0 || it.offsetUnits != 0)
            }
            if (sources.isEmpty()) {
                Toast.makeText(
                    this@ReviewProgressActivity,
                    R.string.review_progress_inherit_none,
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }

            val labels = sources.map { "${it.course}（已学 ${it.learnedUnits}）" }.toTypedArray()
            MaterialAlertDialogBuilder(this@ReviewProgressActivity)
                .setTitle(R.string.review_progress_inherit_title)
                .setItems(labels) { _, which ->
                    val source = sources[which]
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { repository.inheritProgress(source.course, target.course) }
                                .getOrDefault(false)
                        }
                        if (ok) {
                            Toast.makeText(
                                this@ReviewProgressActivity,
                                getString(R.string.review_progress_inherited, source.course),
                                Toast.LENGTH_SHORT
                            ).show()
                            load()
                        }
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    // ==================== 整体提前 ====================

    private fun shiftAll(delta: Int) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { repository.shiftAllProgress(delta) }
            }
            Toast.makeText(
                this@ReviewProgressActivity,
                getString(R.string.review_progress_shifted, delta),
                Toast.LENGTH_SHORT
            ).show()
            load()
        }
    }
}
