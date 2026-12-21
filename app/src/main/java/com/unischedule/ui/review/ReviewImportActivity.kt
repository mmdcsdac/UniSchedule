package com.unischedule.ui.review

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.databinding.ActivityReviewImportBinding
import com.unischedule.databinding.DialogReviewImportBinding
import com.unischedule.review.ReviewRepository
import com.unischedule.review.importer.PackTemplate
import com.unischedule.review.model.ImportPlan
import com.unischedule.review.model.PackFormatException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 题库导入：选文件 → 解析校验 → 预览 → 确认写入。
 *
 * ## 两个入口
 *
 * 1. 页面里的「选择 JSON 文件」走 SAF（`ACTION_OPEN_DOCUMENT`），不需要存储权限
 * 2. 清单里的 `VIEW / application/json` intent-filter：微信/QQ 里「用其它应用打开」
 *    直接进这个页面并立刻解析（[handleIncoming]）
 *
 * ## 为什么预览必须弹窗而不是直接导入
 *
 * AI 生成的题库经常有整题不合格（answer 不在 options 里、解析缺项）。
 * 静默跳过会让用户以为「导进去了 120 题」，实际只有 90 题 ——
 * 所以先展示「总题数 / 合法 / 重复 / 错误清单」，用户点确认才写库。
 */
class ReviewImportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReviewImportBinding

    private val repository by lazy { ReviewRepository.of(this) }

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handleUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewImportBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.btnPickFile.setOnClickListener {
            // 刻意用 */* 而不是 application/json：真机（vivo/OriginOS 的文件选择器）会把
            // .json 归到「其他」，只按 MIME 过滤时用户在「文档」分类里根本看不到它。
            // 选错文件不会出问题 —— 解析器会明确报「不是合法的题库 JSON」。
            pickFile.launch(arrayOf("*/*"))
        }

        setupFormatHelp()
        handleIncoming(intent)
    }

    /**
     * 题库格式说明区：给「要出题给别人用」的人看的。
     *
     * 本功能完全离线、题库只能导入，所以「怎么产出一份能导入的 JSON」必须写在 App 里，
     * 而不是躺在某个文档里。两个按钮：复制全文（粘给 AI）和分享文件（发给同学）。
     */
    private fun setupFormatHelp() {
        binding.tvExample.text = PackTemplate.preview

        binding.btnCopyTemplate.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("题库模板", PackTemplate.full))
            Toast.makeText(this, R.string.review_import_copied, Toast.LENGTH_SHORT).show()
        }

        binding.btnShareTemplate.setOnClickListener {
            shareTemplate()
        }
    }

    /** 把模板写到 cacheDir/exports 再走已有的 FileProvider 分享（不新增存储权限） */
    private fun shareTemplate() {
        runCatching {
            val dir = File(cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, PackTemplate.FILE_NAME)
            file.writeText(PackTemplate.full, Charsets.UTF_8)

            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, PackTemplate.FILE_NAME)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.review_import_share_template)
                )
            )
        }.onFailure {
            Toast.makeText(
                this,
                getString(R.string.review_import_share_failed, it.message ?: ""),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ==================== 读取文件 ====================

    /** 微信/QQ「用其它应用打开」进来的 intent */
    private fun handleIncoming(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND) return
        val uri = intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri ?: return
        handleUri(uri)
    }

    private fun handleUri(uri: Uri) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                // 嗅探文件头分流：PK 开头是 ZIP 学习包，否则按老 JSON 走。
                // 不依赖 MIME（微信/各 ROM 报的 MIME 五花八门）。
                val header = withContext(Dispatchers.IO) { readHeader(uri) }
                if (header != null && header[0] == 0x50.toByte() && header[1] == 0x4b.toByte()) {
                    importZip(uri)
                } else {
                    val raw = withContext(Dispatchers.IO) { readText(uri) }
                    val plan = withContext(Dispatchers.IO) { repository.planImport(raw) }
                    setBusy(false)
                    showPreview(plan)
                }
            } catch (e: PackFormatException) {
                setBusy(false)
                showError(e.message ?: getString(R.string.review_import_invalid_json))
            } catch (e: IOException) {
                setBusy(false)
                // 不把 "open failed: EACCES" 这类系统原文丢给用户，只说清「下一步怎么做」
                showError(getString(R.string.review_import_open_failed))
            } catch (e: Exception) {
                setBusy(false)
                showError(e.message ?: getString(R.string.error_unexpected))
            }
        }
    }

    /** 只读文件头两个字节用于分流，不读全文 */
    private fun readHeader(uri: Uri): ByteArray? =
        contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(2)
            val n = input.read(buf)
            if (n >= 2) buf else null
        }

    /**
     * 完整学习包：解压核验 → 预览统计 → 确认落库。
     * 挂起函数，跑在 handleUri 的受控协程里——异常能进外层 try/catch，
     * 不再用内层 launch 把失败悄悄吞掉。
     */
    private suspend fun importZip(uri: Uri) {
        val bytes = withContext(Dispatchers.IO) {
            com.unischedule.review.importer.MobilePackReader.readZipBytes(contentResolver, uri)
        }
        val unzipped = withContext(Dispatchers.IO) {
            com.unischedule.review.importer.MobilePackReader.unzip(bytes)
        }
        // 先只做核验，确认文件没问题再展示统计
        val parsed = withContext(Dispatchers.IO) {
            com.unischedule.review.importer.MobilePackReader.parse(unzipped)
        }
        setBusy(false)
        val questionCount = parsed.questionsJson?.let {
            com.unischedule.review.importer.QuestionPackParser.parse(it).totalCount
        } ?: 0
        val msg = getString(
            R.string.review_import_zip_summary,
            parsed.resources.items.size, questionCount, parsed.assets.size
        )
        MaterialAlertDialogBuilder(this@ReviewImportActivity)
            .setTitle(R.string.review_import_zip_title)
            .setMessage(msg)
            .setPositiveButton(R.string.review_import_confirm) { _, _ ->
                commitZip(unzipped)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun commitZip(unzipped: com.unischedule.review.importer.MobilePackReader.Unzipped) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    repository.importMobilePack(unzipped)
                }
                setBusy(false)
                val msg = buildString {
                    append(getString(
                        R.string.review_import_zip_done,
                        result.questionsInserted, result.resourcesTouched
                    ))
                    if (result.questionsReused > 0 || result.questionsSkipped > 0) {
                        append("\n").append(getString(
                            R.string.review_import_zip_reuse,
                            result.questionsReused, result.questionsSkipped
                        ))
                    }
                    if (result.rejectedDowngrade) {
                        append("\n").append(getString(R.string.review_import_zip_downgrade))
                    }
                }
                binding.tvStatus.visibility = View.VISIBLE
                binding.tvStatus.text = msg
                Toast.makeText(this@ReviewImportActivity, msg, Toast.LENGTH_LONG).show()
                // 被整包拒绝时留在页面上，让用户看见原因；成功才关闭。
                if (!result.rejectedDowngrade) finish()
            } catch (e: Exception) {
                setBusy(false)
                // 不吞诊断：把可操作的失败原因显示出来，用户能判断是包坏了还是权限问题。
                val reason = e.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.review_import_failed, "学习包写入失败")
                showError(reason)
            }
        }
    }

    /**
     * 读成文本。
     *
     * 统一按 UTF-8 解码并去掉 BOM —— 中文题库几乎都是 UTF-8；
     * 真遇到 GBK 会解析失败并在预览里报「JSON 格式错误」，而不是静默导入乱码。
     */
    private fun readText(uri: Uri): String {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("无法打开文件")
        if (bytes.size > MAX_FILE_BYTES) {
            throw IOException("文件过大（超过 ${MAX_FILE_BYTES / 1024 / 1024} MB）")
        }
        return String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
    }

    // ==================== 预览 ====================

    private fun showPreview(plan: ImportPlan) {
        val dialogBinding = DialogReviewImportBinding.inflate(layoutInflater)
        dialogBinding.tvPackName.text = plan.meta.packName
        dialogBinding.tvSummary.text = getString(
            R.string.review_import_summary,
            plan.totalCount,
            plan.validCount,
            plan.duplicateCount,
            plan.invalid.size
        )
        dialogBinding.tvWillImport.text =
            if (plan.toInsert.isEmpty()) {
                getString(R.string.review_import_nothing)
            } else {
                getString(R.string.review_import_will, plan.toInsert.size)
            }

        // ---- 不合格的题 ----
        if (plan.invalid.isNotEmpty()) {
            dialogBinding.tvErrorTitle.visibility = View.VISIBLE
            dialogBinding.tvErrors.visibility = View.VISIBLE
            dialogBinding.tvErrors.text = buildString {
                append(
                    plan.invalid.take(MAX_LISTED).joinToString("\n") { item ->
                        getString(
                            R.string.review_import_error_line,
                            item.index,
                            item.reasons.joinToString("；")
                        )
                    }
                )
                if (plan.invalid.size > MAX_LISTED) {
                    append("\n")
                    append(
                        getString(
                            R.string.review_import_more_errors,
                            plan.invalid.size - MAX_LISTED
                        )
                    )
                }
            }
        }

        // ---- 重复的题 ----
        // 数据库里的重复按「题干前 16 字」标识：预览里给题号没有意义（那道题不在本文件里）
        val dbDupLines = plan.duplicatesInDb.take(MAX_LISTED).map { dup ->
            getString(
                R.string.review_import_dup_item,
                dup.draft.stem.take(16),
                getString(
                    if (dup.matchedBy == com.unischedule.review.model.DuplicateInDb.MatchBy.ID) {
                        R.string.review_import_dup_id
                    } else {
                        R.string.review_import_dup_hash
                    }
                )
            )
        }
        val fileDupLines = plan.duplicatesInFile.take(MAX_LISTED).map { dup ->
            getString(R.string.review_import_error_line, dup.index, dup.reason)
        }
        val allDupLines = dbDupLines + fileDupLines
        if (allDupLines.isNotEmpty()) {
            dialogBinding.tvDupTitle.visibility = View.VISIBLE
            dialogBinding.tvDups.visibility = View.VISIBLE
            dialogBinding.tvDups.text = allDupLines.joinToString("\n")
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.review_import_preview_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.review_import_confirm) { _, _ -> commit(plan) }
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnShowListener {
            // 没有任何可写入的题时，「确认导入」没有意义
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.isEnabled = plan.canImport
        }
        dialog.show()
    }

    private fun commit(plan: ImportPlan) {
        setBusy(true)
        lifecycleScope.launch {
            val inserted = withContext(Dispatchers.IO) {
                runCatching { repository.commitImport(plan) }.getOrDefault(0)
            }
            setBusy(false)
            if (inserted > 0) {
                binding.tvStatus.visibility = View.VISIBLE
                binding.tvStatus.text = getString(R.string.review_import_done, inserted)
                Toast.makeText(
                    this@ReviewImportActivity,
                    getString(R.string.review_import_done, inserted),
                    Toast.LENGTH_LONG
                ).show()
                // 回首页：题库包列表由 Flow 自动刷新，统计在 onResume 重新计算
                finish()
            } else {
                // 不是「失败」，而是这题包里的题全都有了 / 全不合格
                binding.tvStatus.visibility = View.VISIBLE
                binding.tvStatus.text = getString(R.string.review_import_nothing)
            }
        }
    }

    // ==================== 状态 ====================

    private fun setBusy(busy: Boolean) {
        binding.progress.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnPickFile.isEnabled = !busy
        if (busy) {
            binding.tvStatus.visibility = View.VISIBLE
            binding.tvStatus.text = getString(R.string.review_import_reading)
        }
    }

    private fun showError(message: String) {
        binding.tvStatus.visibility = View.VISIBLE
        binding.tvStatus.text = getString(R.string.review_import_failed, message)
    }

    companion object {
        /** 题库文件不该超过这个体积；超过多半选错了文件（比如整个 APK） */
        private const val MAX_FILE_BYTES = 16 * 1024 * 1024

        /** 预览里每类问题最多列 20 条，避免弹窗被撑爆 */
        private const val MAX_LISTED = 20
    }
}
