package com.unischedule.ui.review

import android.app.DatePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.databinding.ActivityReviewHomeBinding
import com.unischedule.databinding.ItemReviewCourseStatBinding
import com.unischedule.data.entity.ReviewPack
import com.unischedule.review.ReviewRepository
import com.unischedule.review.stats.CourseAccuracy
import com.unischedule.review.stats.CourseMastery
import com.unischedule.review.stats.ReviewStats
import com.unischedule.review.util.ReviewDates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * 随手复习首页：统计看板 + 题库包管理 + 练习入口。
 *
 * ## 刷新时机
 *
 * - 统计随 `onResume` 刷新：用户刚做完一组题 / 刚导入题库回来，数字要立刻变
 * - 题库包走 Room 的 Flow（`observePacks`）：删包后列表自动少一行，不用手动 reload
 *
 * ## 为什么统计是一次性查询而不是 Flow
 *
 * 统计要把全部流水读回来在内存里聚合（连续打卡、7 天趋势都不是 SQL 能一句话算出的）。
 * 做成 Flow 会在每次插入记录时重算全表；这个页面不在前台时毫无意义。
 */
class ReviewHomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewHomeBinding

    private val repository by lazy { ReviewRepository.of(this) }

    private lateinit var packAdapter: PackAdapter

    /** 出题范围筛选（null = 全部） */
    private var courseFilter: String? = null
    private var tagFilter: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        setupPackList()
        setupActions()
        observePacks()
    }

    override fun onResume() {
        super.onResume()
        loadStats()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ==================== 列表与按钮 ====================

    private fun setupPackList() {
        packAdapter = PackAdapter { pack -> confirmDeletePack(pack) }
        binding.listPacks.layoutManager = LinearLayoutManager(this)
        binding.listPacks.adapter = packAdapter
    }

    private fun setupActions() {
        binding.chipCourse.isCheckable = false
        binding.chipTag.isCheckable = false

        binding.btnStart.setOnClickListener {
            startActivity(ReviewSessionActivity.intent(this, courseFilter, tagFilter))
        }
        binding.btnImport.setOnClickListener {
            startActivity(Intent(this, ReviewImportActivity::class.java))
        }
        binding.btnResource.setOnClickListener { openResources() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, ReviewSettingsActivity::class.java))
        }
        binding.chipCourse.setOnClickListener { pickCourseFilter() }
        binding.chipTag.setOnClickListener { pickTagFilter() }
        binding.btnExamDates.setOnClickListener { showExamDates() }
        binding.btnProgress.setOnClickListener {
            startActivity(Intent(this, ReviewProgressActivity::class.java))
        }
    }

    /** 学习资料：先选题包（资料属于包），再进阅读页 */
    private fun openResources() {
        lifecycleScope.launch {
            val packs = withContext(Dispatchers.IO) {
                runCatching { repository.packs() }.getOrDefault(emptyList())
            }
            if (packs.isEmpty()) {
                Toast.makeText(this@ReviewHomeActivity, "请先导入题库或学习包", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val names = packs.map { it.packName }.toTypedArray()
            MaterialAlertDialogBuilder(this@ReviewHomeActivity)
                .setTitle(R.string.review_resource_title)
                .setItems(names) { _, which ->
                    startActivity(
                        Intent(this@ReviewHomeActivity, ReviewResourceActivity::class.java)
                            .putExtra(ReviewResourceActivity.EXTRA_PACK_ID, packs[which].packId)
                    )
                }
                .show()
        }
    }

    // ==================== 统计 ====================

    private fun loadStats() {
        lifecycleScope.launch {
            val stats = withContext(Dispatchers.IO) {
                runCatching { repository.stats() }.getOrNull()
            } ?: return@launch
            bindStats(stats)
            bindTodayCourses()
        }
    }

    /**
     * 「今天有课」提示。
     *
     * 调度里「今天有课 ×2.0、明天 ×1.5」是间接生效的，用户看不见；
     * 把今天的课程名直接摆出来才能核对「到底有没有按课表出题」，
     * 也顺便暴露课程名对不上的问题（题库写「诊断学」、课表是「物理诊断学」时，
     * 这里列出的名字就是题库该用的写法）。
     */
    private fun bindTodayCourses() {
        lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.scheduleContext(LocalDate.now()).todayCourses }
                    .getOrDefault(emptySet())
            }
            if (courses.isEmpty()) {
                binding.tvTodayCourses.visibility = View.GONE
            } else {
                binding.tvTodayCourses.visibility = View.VISIBLE
                binding.tvTodayCourses.text = getString(
                    R.string.review_today_courses,
                    courses.sorted().joinToString("、")
                )
            }
        }
    }

    private fun bindStats(stats: ReviewStats) {
        // 用 %d 占位而不是 toString()：数字格式跟系统语言走（部分语言有分位符/不同字形）
        binding.tvTotalAnswered.text = getString(R.string.review_count_value, stats.totalAnswered)
        binding.tvTodayAnswered.text = getString(R.string.review_count_value, stats.todayAnswered)
        binding.tvStreak.text = getString(R.string.review_count_value, stats.streakDays)

        binding.tvAccuracy.text =
            getString(R.string.review_accuracy_value, (stats.accuracy * 100).roundToInt())
        binding.tvMastered.text =
            getString(R.string.review_mastered_value, stats.mastered, stats.totalQuestions)
        binding.progressMastery.setProgressCompat((stats.masteryRate * 100).roundToInt(), false)

        binding.chartTrend.setData(stats.trend)

        bindCourseStats(stats)
        bindHint(stats)
    }

    /**
     * 各课程一行：正确率（做完的题）+ 掌握进度条（repetitions ≥ 3 且最近一次对）。
     *
     * 两个口径的题目集合可能不同：正确率算的是**做过的流水**（包括题目已被删的），
     * 掌握率算的是**现存题目**。所以一行里两个数字对不上是正常的，
     * 文案里分别写「正确率」和「掌握」避免用户误解。
     */
    private fun bindCourseStats(stats: ReviewStats) {
        val container = binding.courseStatsContainer
        container.removeAllViews()

        val accuracyByCourse: Map<String, CourseAccuracy> =
            stats.perCourse.associateBy { it.course }
        val masteryByCourse: Map<String, CourseMastery> =
            stats.masteryByCourse.associateBy { it.course }

        val courses = (accuracyByCourse.keys + masteryByCourse.keys).sorted()
        binding.tvCourseStatsEmpty.visibility = if (courses.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(this)
        val accent = com.unischedule.ui.theme.ThemeApplier.accentOf(this)

        courses.forEach { course ->
            val row = ItemReviewCourseStatBinding.inflate(inflater, container, false)
            val accuracy = accuracyByCourse[course]
            val mastery = masteryByCourse[course]

            row.tvCourseName.text = course
            row.tvCourseValue.text = getString(
                R.string.review_course_stat_value,
                ((accuracy?.accuracy ?: 0.0) * 100).roundToInt(),
                mastery?.mastered ?: 0,
                mastery?.total ?: 0
            )

            row.progressCourse.setIndicatorColor(accent)
            row.progressCourse.setProgressCompat(
                ((mastery?.progress ?: 0.0) * 100).roundToInt(), false
            )
            container.addView(row.root)
        }
    }

    private fun bindHint(stats: ReviewStats) {
        val hints = stats.hints
        val text = when {
            hints.streakBadge ->
                getString(R.string.review_hint_streak, stats.streakDays)
            hints.onFire -> getString(R.string.review_hint_on_fire)
            hints.encourage -> getString(R.string.review_hint_encourage)
            else -> null
        }
        if (text == null) {
            binding.tvHint.visibility = View.GONE
        } else {
            binding.tvHint.visibility = View.VISIBLE
            binding.tvHint.text = text
        }
    }

    // ==================== 题库包 ====================

    private fun observePacks() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observePacks().collect { packs ->
                    packAdapter.submit(packs)
                    binding.tvPackCount.text = getString(R.string.review_pack_count, packs.size)
                    binding.tvPackEmpty.visibility =
                        if (packs.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    /**
     * 删除题库包。
     *
     * 文案必须说清两件事：题会一起删；**答题记录会保留**（统计里的总做题数不会变少）。
     * 后者容易让用户以为「删干净了」，实际成绩还在，提前讲明白比事后解释好。
     */
    private fun confirmDeletePack(pack: ReviewPack) {
        MaterialAlertDialogBuilder(this)
            .setTitle(pack.packName)
            .setMessage(
                getString(R.string.review_pack_delete) + "：将删除这个包里的 " +
                    "${pack.questionCount} 道题，已产生的答题记录会保留（不再计入已掌握）。"
            )
            .setPositiveButton(R.string.review_pack_delete) { _, _ -> deletePack(pack) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun deletePack(pack: ReviewPack) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { repository.deletePack(pack.packId) }.getOrDefault(false)
            }
            if (ok) loadStats()
            else Toast.makeText(this@ReviewHomeActivity, R.string.error_unexpected, Toast.LENGTH_SHORT)
                .show()
        }
    }

    // ==================== 筛选 ====================

    private fun pickCourseFilter() {
        lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.courseNames() }.getOrDefault(emptyList())
            }
            val all = getString(R.string.review_filter_course_all)
            val labels = (listOf(all) + courses).toTypedArray()
            MaterialAlertDialogBuilder(this@ReviewHomeActivity)
                .setTitle(R.string.review_pick_course)
                .setItems(labels) { _, which ->
                    courseFilter = if (which == 0) null else courses[which - 1]
                    binding.chipCourse.text = courseFilter ?: all
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun pickTagFilter() {
        lifecycleScope.launch {
            val tags = withContext(Dispatchers.IO) {
                runCatching { repository.tags() }.getOrDefault(emptyList())
            }
            val all = getString(R.string.review_filter_tag_all)
            if (tags.isEmpty()) {
                Toast.makeText(this@ReviewHomeActivity, R.string.review_no_tags, Toast.LENGTH_SHORT)
                    .show()
                return@launch
            }
            MaterialAlertDialogBuilder(this@ReviewHomeActivity)
                .setTitle(R.string.review_pick_tag)
                .setItems((listOf(all) + tags).toTypedArray()) { _, which ->
                    tagFilter = if (which == 0) null else tags[which - 1]
                    binding.chipTag.text = tagFilter ?: all
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    // ==================== 考试日期 ====================

    private fun showExamDates() {
        lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.courseNames() }.getOrDefault(emptyList())
            }
            if (courses.isEmpty()) {
                Toast.makeText(this@ReviewHomeActivity, R.string.review_exam_none, Toast.LENGTH_LONG)
                    .show()
                return@launch
            }
            val existing = withContext(Dispatchers.IO) {
                runCatching { repository.examDates() }.getOrDefault(emptyList())
            }.associate { it.course to it.examDate }

            val labels = courses.map { course ->
                val date = existing[course]
                if (date == null) {
                    "$course（${getString(R.string.review_exam_unset)}）"
                } else {
                    "$course（$date）"
                }
            }.toTypedArray()

            MaterialAlertDialogBuilder(this@ReviewHomeActivity)
                .setTitle(R.string.review_exam_title)
                .setMessage(R.string.review_exam_intro)
                .setItems(labels) { _, which ->
                    pickExamDate(courses[which], existing[courses[which]])
                }
                .setPositiveButton(R.string.review_exam_import) { _, _ ->
                    // 课表里「××考试」那几条记录就是考试安排，一键读进来
                    lifecycleScope.launch {
                        val count = withContext(Dispatchers.IO) {
                            runCatching { repository.importTimetableExamDates() }.getOrDefault(0)
                        }
                        Toast.makeText(
                            this@ReviewHomeActivity,
                            if (count > 0) {
                                getString(R.string.review_exam_imported, count)
                            } else {
                                getString(R.string.review_exam_import_none)
                            },
                            Toast.LENGTH_LONG
                        ).show()
                        showExamDates()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun pickExamDate(course: String, current: String?) {
        val initial = ReviewDates.parseDate(current) ?: LocalDate.now()
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day -> saveExamDate(course, LocalDate.of(year, month + 1, day)) },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth
        )
        dialog.setButton(DialogInterface.BUTTON_NEUTRAL, getString(R.string.review_exam_clear)) { _, _ ->
            saveExamDate(course, null)
        }
        dialog.show()
    }

    private fun saveExamDate(course: String, date: LocalDate?) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { repository.setExamDate(course, date) }
            }
            Toast.makeText(this@ReviewHomeActivity, R.string.review_exam_saved, Toast.LENGTH_SHORT)
                .show()
            loadStats()
        }
    }
}
