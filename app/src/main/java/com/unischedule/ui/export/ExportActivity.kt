package com.unischedule.ui.export

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.export.CsvExporter
import com.unischedule.data.export.IcsEncoder
import com.unischedule.data.export.XlsxExporter
import com.unischedule.databinding.ActivityExportBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId

/**
 * 导出课表：ICS（日历）/ Excel / CSV 三种格式 → 系统分享。
 *
 * 文件写在 cacheDir 里：导出是一次性动作，不需要持久存储；
 * cache 由系统自动清理，也不涉及任何存储权限。
 * 分享用 FileProvider —— Phase 0 就预留了 manifest 注释，现在补上声明。
 */
class ExportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityExportBinding

    private val zone: ZoneId = ZoneId.systemDefault()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityExportBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.btnIcs.setOnClickListener { export(Format.ICS) }
        binding.btnXlsx.setOnClickListener { export(Format.XLSX) }
        binding.btnCsv.setOnClickListener { export(Format.CSV) }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun export(format: Format) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val app = application as UniScheduleApp
                    val events = app.database.scheduleEventDao().getAllForExport()
                    if (events.isEmpty()) {
                        return@withContext ExportResult.Empty
                    }
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    val file = File(dir, format.fileName)
                    when (format) {
                        Format.ICS -> file.writeText(
                            IcsEncoder.encode(events, zone), Charsets.UTF_8
                        )
                        Format.XLSX -> file.outputStream().use {
                            XlsxExporter.write(events, it, zone)
                        }
                        Format.CSV -> file.outputStream().use {
                            CsvExporter.write(events, it, zone)
                        }
                    }
                    ExportResult.Success(file, events.size)
                }
                when (result) {
                    is ExportResult.Empty ->
                        toast(getString(R.string.export_nothing))
                    is ExportResult.Success -> share(result.file, format)
                }
            } catch (e: Exception) {
                toast(getString(R.string.export_failed) + (e.message?.let { "（$it）" } ?: ""))
            } finally {
                setBusy(false)
            }
        }
    }

    private fun share(file: File, format: Format) {
        val uri = FileProvider.getUriForFile(
            this, "$packageName.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, getString(R.string.export_share_subject))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(
            Intent.createChooser(intent, getString(R.string.export_share_title))
        )
    }

    private fun setBusy(busy: Boolean) {
        binding.btnIcs.isEnabled = !busy
        binding.btnXlsx.isEnabled = !busy
        binding.btnCsv.isEnabled = !busy
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private enum class Format(val fileName: String, val mimeType: String) {
        ICS("unischedule.ics", "text/calendar"),
        XLSX("unischedule_timetable.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        CSV("unischedule_timetable.csv", "text/csv")
    }

    private sealed interface ExportResult {
        data object Empty : ExportResult
        data class Success(val file: File, val count: Int) : ExportResult
    }
}
