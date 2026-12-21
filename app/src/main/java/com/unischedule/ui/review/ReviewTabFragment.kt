package com.unischedule.ui.review

import android.app.DatePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.data.entity.ReviewPack
import com.unischedule.databinding.ActivityReviewHomeBinding
import com.unischedule.databinding.ItemReviewCourseStatBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.util.ReviewDates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * 底部导航「复习」Tab —— 随手复习首页，功能与 [ReviewHomeActivity] 完全一致。
 *
 * 之前复习只在顶部菜单里藏了一个入口，网站 Tab 却占了底部一格。
 * 用户要的是把复习放到下边栏，网站作用很小。这里复用同一份 binding 与
 * [ReviewRepository]，统计/筛选/题库包/考试日期/进度都在 tab 内完成。
 *
 * 顶部 toolbar 由 MainActivity 统一提供，所以本 Fragment 布局里的 toolbar
 * 会被隐藏（binding 仍复用 activity_review_home.xml，避免维护两套布局）。
 */
class ReviewTabFragment : Fragment() {

    private var _binding: ActivityReviewHomeBinding? = null
    private val binding get() = _binding!!

    private val repository by lazy { ReviewRepository.of(requireContext()) }
    private lateinit var packAdapter: PackAdapter

    private var courseFilter: String? = null
    private var tagFilter: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = ActivityReviewHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // MainActivity 已有 toolbar，隐藏 Fragment 内的那份，避免重复标题栏
        binding.toolbar.visibility = View.GONE

        packAdapter = PackAdapter { confirmDeletePack(it) }
        binding.listPacks.layoutManager = LinearLayoutManager(requireContext())
        binding.listPacks.adapter = packAdapter

        binding.chipCourse.isCheckable = false
        binding.chipTag.isCheckable = false

        binding.btnStart.setOnClickListener {
            startActivity(ReviewSessionActivity.intent(requireContext(), courseFilter, tagFilter))
        }
        binding.btnImport.setOnClickListener {
            startActivity(Intent(requireContext(), ReviewImportActivity::class.java))
        }
        binding.btnResource.setOnClickListener { openResources() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(requireContext(), ReviewSettingsActivity::class.java))
        }
        binding.chipCourse.setOnClickListener { pickCourseFilter() }
        binding.chipTag.setOnClickListener { pickTagFilter() }
        binding.btnExamDates.setOnClickListener { showExamDates() }
        binding.btnProgress.setOnClickListener {
            startActivity(Intent(requireContext(), ReviewProgressActivity::class.java))
        }

        observePacks()
    }

    override fun onResume() {
        super.onResume()
        loadStats()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ==================== 统计 ====================

    private fun loadStats() {
        viewLifecycleOwner.lifecycleScope.launch {
            val stats = withContext(Dispatchers.IO) {
                runCatching { repository.stats() }.getOrNull()
            } ?: return@launch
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
            bindTodayCourses()
        }
    }

    private fun bindTodayCourses() {
        viewLifecycleOwner.lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.scheduleContext(LocalDate.now()).todayCourses }
                    .getOrDefault(emptySet())
            }
            if (courses.isEmpty()) {
                binding.tvTodayCourses.visibility = View.GONE
            } else {
                binding.tvTodayCourses.visibility = View.VISIBLE
                binding.tvTodayCourses.text = getString(
                    R.string.review_today_courses, courses.sorted().joinToString("、")
                )
            }
        }
    }

    private fun bindCourseStats(stats: com.unischedule.review.stats.ReviewStats) {
        val container = binding.courseStatsContainer
        container.removeAllViews()
        val accuracyByCourse = stats.perCourse.associateBy { it.course }
        val masteryByCourse = stats.masteryByCourse.associateBy { it.course }
        val courses = (accuracyByCourse.keys + masteryByCourse.keys).sorted()
        binding.tvCourseStatsEmpty.visibility = if (courses.isEmpty()) View.VISIBLE else View.GONE

        val inflater = LayoutInflater.from(requireContext())
        val accent = com.unischedule.ui.theme.ThemeApplier.accentOf(requireContext())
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

    private fun bindHint(stats: com.unischedule.review.stats.ReviewStats) {
        val text = when {
            stats.hints.streakBadge -> getString(R.string.review_hint_streak, stats.streakDays)
            stats.hints.onFire -> getString(R.string.review_hint_on_fire)
            stats.hints.encourage -> getString(R.string.review_hint_encourage)
            else -> null
        }
        binding.tvHint.visibility = if (text == null) View.GONE else View.VISIBLE
        if (text != null) binding.tvHint.text = text
    }

    // ==================== 题库包 ====================

    private fun observePacks() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observePacks().collect { packs ->
                    packAdapter.submit(packs)
                    binding.tvPackCount.text = getString(R.string.review_pack_count, packs.size)
                    binding.tvPackEmpty.visibility =
                        if (packs.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun confirmDeletePack(pack: ReviewPack) {
        MaterialAlertDialogBuilder(requireContext())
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
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { repository.deletePack(pack.packId) }.getOrDefault(false)
            }
            if (ok) loadStats()
            else Toast.makeText(
                requireContext(), R.string.error_unexpected, Toast.LENGTH_SHORT
            ).show()
        }
    }

    // ==================== 筛选 ====================

    private fun pickCourseFilter() {
        viewLifecycleOwner.lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.courseNames() }.getOrDefault(emptyList())
            }
            val all = getString(R.string.review_filter_course_all)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.review_pick_course)
                .setItems((listOf(all) + courses).toTypedArray()) { _, which ->
                    courseFilter = if (which == 0) null else courses[which - 1]
                    binding.chipCourse.text = courseFilter ?: all
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun pickTagFilter() {
        viewLifecycleOwner.lifecycleScope.launch {
            val tags = withContext(Dispatchers.IO) {
                runCatching { repository.tags() }.getOrDefault(emptyList())
            }
            val all = getString(R.string.review_filter_tag_all)
            if (tags.isEmpty()) {
                Toast.makeText(requireContext(), R.string.review_no_tags, Toast.LENGTH_SHORT).show()
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.review_pick_tag)
                .setItems((listOf(all) + tags).toTypedArray()) { _, which ->
                    tagFilter = if (which == 0) null else tags[which - 1]
                    binding.chipTag.text = tagFilter ?: all
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    // ==================== 学习资料 ====================

    private fun openResources() {
        viewLifecycleOwner.lifecycleScope.launch {
            val packs = withContext(Dispatchers.IO) {
                runCatching { repository.packs() }.getOrDefault(emptyList())
            }
            if (packs.isEmpty()) {
                Toast.makeText(requireContext(), "请先导入题库或学习包", Toast.LENGTH_SHORT).show()
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.review_resource_title)
                .setItems(packs.map { it.packName }.toTypedArray()) { _, which ->
                    startActivity(
                        Intent(requireContext(), ReviewResourceActivity::class.java)
                            .putExtra(ReviewResourceActivity.EXTRA_PACK_ID, packs[which].packId)
                    )
                }
                .show()
        }
    }

    // ==================== 考试日期 ====================

    private fun showExamDates() {
        viewLifecycleOwner.lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) {
                runCatching { repository.courseNames() }.getOrDefault(emptyList())
            }
            if (courses.isEmpty()) {
                Toast.makeText(requireContext(), R.string.review_exam_none, Toast.LENGTH_LONG).show()
                return@launch
            }
            val existing = withContext(Dispatchers.IO) {
                runCatching { repository.examDates() }.getOrDefault(emptyList())
            }.associate { it.course to it.examDate }

            val labels = courses.map { course ->
                val date = existing[course]
                if (date == null) "$course（${getString(R.string.review_exam_unset)}）"
                else "$course（$date）"
            }.toTypedArray()

            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.review_exam_title)
                .setMessage(R.string.review_exam_intro)
                .setItems(labels) { _, which -> pickExamDate(courses[which], existing[courses[which]]) }
                .setPositiveButton(R.string.review_exam_import) {
                    _, _ -> viewLifecycleOwner.lifecycleScope.launch {
                        val count = withContext(Dispatchers.IO) {
                            runCatching { repository.importTimetableExamDates() }.getOrDefault(0)
                        }
                        Toast.makeText(
                            requireContext(),
                            if (count > 0) getString(R.string.review_exam_imported, count)
                            else getString(R.string.review_exam_import_none),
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
            requireContext(),
            { _, year, month, day -> saveExamDate(course, LocalDate.of(year, month + 1, day)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth
        )
        dialog.setButton(DialogInterface.BUTTON_NEUTRAL, getString(R.string.review_exam_clear)) { _, _ ->
            saveExamDate(course, null)
        }
        dialog.show()
    }

    private fun saveExamDate(course: String, date: LocalDate?) {
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { repository.setExamDate(course, date) } }
            Toast.makeText(requireContext(), R.string.review_exam_saved, Toast.LENGTH_SHORT).show()
            loadStats()
        }
    }
}
