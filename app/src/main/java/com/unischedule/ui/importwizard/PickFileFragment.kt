package com.unischedule.ui.importwizard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.unischedule.R
import com.unischedule.databinding.FragmentImportPickFileBinding
import com.unischedule.parser.io.TableReaders
import com.unischedule.parser.io.TimetableTemplate
import java.io.File

/**
 * 第一步：选文件。
 *
 * 用 SAF（ACTION_OPEN_DOCUMENT）而不是直接读路径：
 *  - 不需要任何存储权限（Android 10+ 的分区存储下，按路径读 /sdcard 已经不可行）
 *  - 微信/QQ 传来的文件在 content:// 下也能直接打开
 *
 * 文件选择器只设 MIME 不过滤后缀：国产 ROM 上 provider 报的 MIME
 * 经常是 application/octet-stream，按 MIME 过滤会让用户根本选不中文件。
 * 真正的格式判断交给 [TableReaders.open]，它按后缀优先、MIME 兜底。
 */
class PickFileFragment : Fragment() {

    private var _binding: FragmentImportPickFileBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ImportViewModel by activityViewModels()

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            // 拿到持久读权限，这样「重新导入」在下次启动后仍然可用
            runCatching {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.startWithUri(uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentImportPickFileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.tvFormats.text = getString(
            R.string.pick_file_formats,
            TableReaders.SUPPORTED_EXTENSIONS.sorted().joinToString(" / ") { ".$it" }
        )
        binding.btnPickFile.setOnClickListener { launchPicker() }
        binding.cardIncoming.setOnClickListener { launchPicker() }

        // 课表应有格式：规则 + 示例 + 复制/分享，方便别人照着填
        binding.tvScheduleExample.text = TimetableTemplate.preview
        binding.btnCopySchedule.setOnClickListener { copyScheduleTemplate() }
        binding.btnShareSchedule.setOnClickListener { shareScheduleTemplate() }
        // 在线导入：走同一条预览→映射→入库管线，只是数据源换成了教务系统
        binding.cardNetwork.setOnClickListener {
            startActivity(
                android.content.Intent(
                    requireContext(),
                    com.unischedule.ui.network.NetworkImportActivity::class.java
                )
            )
        }

        // Activity 已经拿到 Uri（从「文件」应用直接打开、或其它应用分享过来）
        val state = viewModel.state.value
        if (state == null || state is WizardState.Idle) {
            (activity as? ImportWizardActivity)?.consumeIncomingUri()?.let { uri ->
                binding.tvIncoming.text = uri.toString()
                binding.cardIncoming.visibility = View.VISIBLE
                viewModel.startWithUri(uri)
            }
        }
    }

    private fun launchPicker() {
        // 不过滤 MIME：见类注释。用户选中后由 TableReaders 判断格式。
        pickFile.launch(arrayOf("*/*"))
    }

    /** 复制示例 CSV（带 UTF-8 BOM 之外纯文本即可；粘进 Excel 时中文不会乱码） */
    private fun copyScheduleTemplate() {
        val clipboard =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("课表模板", TimetableTemplate.csv))
        Toast.makeText(requireContext(), R.string.schedule_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * 分享示例 CSV。
     *
     * 写文件时加 UTF-8 BOM —— Excel 双击打开无 BOM 的 UTF-8 CSV 会把中文显示成乱码，
     * 而这份文件的用途就是「发给人用 Excel 填」。
     */
    private fun shareScheduleTemplate() {
        runCatching {
            val dir = File(requireContext().cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, TimetableTemplate.FILE_NAME)
            file.writeBytes(
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                    TimetableTemplate.csv.toByteArray(Charsets.UTF_8)
            )

            val uri = FileProvider.getUriForFile(
                requireContext(), "${requireContext().packageName}.fileprovider", file
            )
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, TimetableTemplate.FILE_NAME)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.schedule_share_template)
                )
            )
        }.onFailure {
            Toast.makeText(
                requireContext(),
                getString(R.string.schedule_share_failed, it.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
