package com.unischedule.ui.importwizard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import com.unischedule.R
import com.unischedule.databinding.FragmentImportPreviewBinding
import com.unischedule.parser.ClusterChoice
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 第三步：预览解析结果 + 选分组。
 *
 * 这一页的核心职责是**如实告知将被丢弃什么**。
 * 静默丢数据是课表类 App 最招骂的行为 —— 用户直到期末才发现少了一门课。
 * 所以「跳过 19 行」必须拆成「体育占位 8 行 + 文件内重复 11 行」，
 * 让用户能判断这次导入是否正常。
 */
class PreviewFragment : Fragment() {

    private var _binding: FragmentImportPreviewBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ImportViewModel by activityViewModels()
    private lateinit var clusterAdapter: ClusterAdapter

    private val timeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentImportPreviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        clusterAdapter = ClusterAdapter { key, choice -> viewModel.setClusterChoice(key, choice) }
        binding.recyclerClusters.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerClusters.adapter = clusterAdapter
        binding.recyclerClusters.isNestedScrollingEnabled = false

        binding.cardSkipped.setOnClickListener {
            val detail = binding.tvSkippedDetail
            detail.visibility = if (detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        render()
    }

    fun render() {
        val ready = viewModel.state.value as? WizardState.Ready ?: return
        val b = _binding ?: return
        val stats = ready.result.stats
        val zone = ZoneId.systemDefault()

        // ---- 概览 ----
        b.tvSummary.text = getString(
            R.string.preview_summary,
            stats.parsed, stats.courseCount
        ) + if (stats.minWeek != null && stats.maxWeek != null) {
            "\n" + getString(R.string.preview_weeks, stats.minWeek!!, stats.maxWeek!!)
        } else {
            ""
        } + if (stats.examCount > 0) {
            "\n" + getString(R.string.preview_exams, stats.examCount)
        } else {
            ""
        }

        b.tvRange.text = if (stats.earliestStart != null && stats.latestEnd != null) {
            val from = Instant.ofEpochMilli(stats.earliestStart!!).atZone(zone).format(timeFmt)
            val to = Instant.ofEpochMilli(stats.latestEnd!!).atZone(zone).format(timeFmt)
            getString(R.string.preview_range, from, to)
        } else {
            ""
        }

        // ---- 跳过明细 ----
        val skippedTotal = stats.placeholderRows + stats.duplicateRows + stats.invalidRows
        if (skippedTotal > 0) {
            b.cardSkipped.visibility = View.VISIBLE
            b.tvSkippedHeader.text = getString(R.string.preview_skipped_header, skippedTotal)

            val lines = buildList {
                if (stats.placeholderRows > 0) {
                    add(getString(R.string.preview_skipped_placeholder, stats.placeholderRows))
                }
                if (stats.duplicateRows > 0) {
                    add(getString(R.string.preview_skipped_duplicate, stats.duplicateRows))
                }
                if (stats.invalidRows > 0) {
                    add(getString(R.string.preview_skipped_invalid, stats.invalidRows))
                }
            }
            b.tvSkippedDetail.text = lines.joinToString("\n") { "· $it" }
        } else {
            b.cardSkipped.visibility = View.GONE
        }

        // ---- 解析警告 ----
        val fatal = ready.result.warnings.filter { it.fatal }
        if (fatal.isNotEmpty()) {
            b.cardWarnings.visibility = View.VISIBLE
            b.tvWarningsHeader.text = getString(R.string.preview_warnings_header, fatal.size)
            // 只列前 10 条：警告可能上百条，全列出来反而淹没了重点
            b.tvWarnings.text = fatal.take(10).joinToString("\n") { w ->
                getString(R.string.preview_warning_line, w.rowNumber, w.reason)
            } + if (fatal.size > 10) {
                "\n" + getString(R.string.preview_warnings_more, fatal.size - 10)
            } else {
                ""
            }
        } else {
            b.cardWarnings.visibility = View.GONE
        }

        // ---- 分组选择 ----
        val clusters = ready.result.clusters
        if (clusters.isEmpty()) {
            b.tvClusterSection.visibility = View.GONE
            b.tvClusterNote.visibility = View.GONE
            b.recyclerClusters.visibility = View.GONE
        } else {
            b.tvClusterSection.visibility = View.VISIBLE
            b.tvClusterNote.visibility = View.VISIBLE
            b.recyclerClusters.visibility = View.VISIBLE
            clusterAdapter.submitList(
                clusters.map { c ->
                    ClusterAdapter.Row(c, ready.clusterChoices[c.key] ?: ClusterChoice.ImportAll)
                }
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
