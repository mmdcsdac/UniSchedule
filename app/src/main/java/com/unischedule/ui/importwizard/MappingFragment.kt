package com.unischedule.ui.importwizard

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.LinearLayoutManager
import com.unischedule.R
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.model.FieldRole
import com.unischedule.databinding.FragmentImportMappingBinding

/**
 * 第二步：确认列映射。
 *
 * 自动化只负责**预填**，不负责**定论**。各校表头叫法差别极大
 * （「授课方式」/「授课形式」、「上课地点」/「上课教室」），
 * 猜错了必须让用户能改回来，否则一门课的时间会静默错位。
 *
 * 每行右侧显示该列在第一条数据行上的**真实值**，
 * 因为光看表头名字判断不了对错 —— 看到「2026年08月31日」才知道日期选对了。
 */
class MappingFragment : Fragment() {

    private var _binding: FragmentImportMappingBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ImportViewModel by activityViewModels()
    private lateinit var adapter: MappingAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentImportMappingBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = MappingAdapter { role, column -> viewModel.updateMapping(role, column) }
        binding.recycler.layoutManager = LinearLayoutManager(requireContext())
        binding.recycler.adapter = adapter

        render()
    }

    /** 由 Activity 在切换到本步时调用，保证回到上一步改完再进来能看到最新状态 */
    fun render() {
        val ready = viewModel.state.value as? WizardState.Ready ?: return
        val binding = _binding ?: return

        binding.tvSourceName.text = ready.source.displayName
        binding.tvSheet.text = getString(R.string.mapping_sheet, ready.result.sheetName)
        binding.tvHeaderRow.text = getString(
            R.string.mapping_header_row, ready.result.mapping.headerRowIndex + 1
        )

        // 第一条原始数据行，用作每个角色的样值。
        // 用原始行而不是解析结果：用户要核对的是「这一列写着什么」，
        // 拿解析器的理解当参照就成了循环论证。
        val rawSample = ready.result.sampleRows.firstOrNull()

        adapter.submitList(
            FieldRole.entries.map { role ->
                MappingAdapter.Row(
                    role = role,
                    columns = ready.result.headers,
                    selectedColumn = ready.mapping.columnOf(role),
                    sample = ready.mapping.sampleFor(role, rawSample)
                )
            }
        )

        binding.tvMappedCount.text = getString(
            R.string.mapping_mapped_count,
            ready.mapping.entries.size,
            ready.result.headers.count { it.isNotBlank() }
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
