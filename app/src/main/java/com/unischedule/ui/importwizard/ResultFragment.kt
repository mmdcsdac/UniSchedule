package com.unischedule.ui.importwizard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.unischedule.R
import com.unischedule.databinding.FragmentImportResultBinding

/**
 * 第四步：导入结果。
 *
 * 这一页也是**撤销入口** —— 导入错了要能一键删掉整个批次。
 * 批次表存在的意义就在于此：`DELETE FROM import_batch WHERE id = ?`
 * 会通过外键 CASCADE 连带删掉该批次的所有事件，且不会误删
 * 用户手工添加或从系统日历导入的记录。
 */
class ResultFragment : Fragment() {

    private var _binding: FragmentImportResultBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ImportViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentImportResultBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnDone.setOnClickListener {
            (activity as? ImportWizardActivity)?.finishAndReturnToTimetable()
        }
        render()
    }

    fun render() {
        val done = viewModel.state.value as? WizardState.Done ?: return
        val b = _binding ?: return
        val s = done.summary

        b.tvHeadline.text = if (s.inserted > 0) {
            getString(R.string.result_success, s.inserted)
        } else {
            getString(R.string.result_nothing_new)
        }

        val lines = buildList {
            add(getString(R.string.result_parsed, s.parsed))
            add(getString(R.string.result_courses, s.courseCount))
            if (s.minWeek != null && s.maxWeek != null) {
                add(getString(R.string.result_weeks, s.minWeek, s.maxWeek))
            }

            // 跳过明细：只有真的跳了才显示。
            // 尤其「跨来源重复」要给足解释，否则用户会以为程序漏导了。
            if (s.crossSourceSkipped > 0) {
                add(getString(R.string.result_skipped_cross_source, s.crossSourceSkipped))
            }
            if (s.duplicatedInDb > 0) {
                add(getString(R.string.result_skipped_dup_db, s.duplicatedInDb))
            }
            if (s.excludedByCluster > 0) {
                add(getString(R.string.result_skipped_cluster, s.excludedByCluster))
            }
            if (s.placeholderRows > 0) {
                add(getString(R.string.result_skipped_placeholder, s.placeholderRows))
            }
            if (s.fileDuplicates > 0) {
                add(getString(R.string.result_skipped_file_dup, s.fileDuplicates))
            }
            if (s.invalidRows > 0) {
                add(getString(R.string.result_skipped_invalid, s.invalidRows))
            }
        }
        b.tvDetails.text = lines.joinToString("\n") { "· $it" }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
