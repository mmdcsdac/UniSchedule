package com.unischedule.ui.network

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.unischedule.R
import com.unischedule.data.network.HubEndpoints
import com.unischedule.data.network.HubException
import com.unischedule.data.network.HubSession
import com.unischedule.data.network.HubTimetableFetcher
import com.unischedule.data.security.SecurePrefs
import com.unischedule.databinding.ActivityNetworkImportBinding
import com.unischedule.ui.importwizard.ImportWizardActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 从教务系统在线导入课表。
 *
 * ## 流程
 *
 * 登录 → 逐日抓「日课表」→ 合并成 CSV → **交给导入向导**。
 *
 * ## 为什么落到导入向导而不是直接入库
 *
 * 抓回来的数据同样有「列名各校不同」的问题，而且用户应当有机会核对
 * 解析结果再决定要不要写进课表 —— 这与文件导入面对的是同一类问题，
 * 所以复用同一条管线（预览 → 列映射 → 入库），而不是另写一套。
 *
 * ## 失败必须大声
 *
 * 教务系统改版、接口地址变更、密码错误、账号需要验证码 —— 任何一种
 * 都要给出**能照着做**的提示，并明确告知「文件导入仍然可用」。
 */
class NetworkImportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNetworkImportBinding
    private lateinit var endpoints: HubEndpoints

    private val zone: ZoneId = ZoneId.systemDefault()
    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val displayFmt = DateTimeFormatter.ofPattern("yyyy年M月d日")

    private var from: LocalDate = LocalDate.now(zone)
    private var to: LocalDate = LocalDate.now(zone).plusDays(140)

    private val pickFile = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { /* 导入向导的返回不需要额外处理：课表靠 Room Flow 自动刷新 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNetworkImportBinding.inflate(layoutInflater)
        setContentView(binding.root)

        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        endpoints = HubEndpoints(this)

        // 回填上次的账号（密码来自 KeyStore 解密）
        binding.inputUsername.setText(SecurePrefs.loadUsername(this).orEmpty())
        binding.inputPassword.setText(SecurePrefs.loadPassword(this).orEmpty())
        binding.switchRemember.isChecked = SecurePrefs.hasPassword(this)
        binding.inputEndpoint.setText(endpoints.dayTableUrl)
        binding.inputLoginUrl.setText(endpoints.loginUrl)

        binding.btnFrom.setOnClickListener { pickDate(isFrom = true) }
        binding.btnTo.setOnClickListener { pickDate(isFrom = false) }
        binding.btnFetch.setOnClickListener { start() }
        binding.btnHelp.setOnClickListener { showHelp() }
        binding.btnAdvancedToggle.setOnClickListener {
            binding.advancedGroup.visibility =
                if (binding.advancedGroup.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        renderRange()
        renderProgress(0, 0)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------------- 导入 ----------------

    private fun start() {
        val username = binding.inputUsername.text?.toString()?.trim().orEmpty()
        val password = binding.inputPassword.text?.toString().orEmpty()
        if (username.isBlank() || password.isBlank()) {
            toast(getString(R.string.net_need_credentials))
            return
        }
        // 地址改动即时保存，下次不用重填
        endpoints.dayTableUrl = binding.inputEndpoint.text?.toString().orEmpty()
        endpoints.loginUrl = binding.inputLoginUrl.text?.toString().orEmpty()

        // 先查「接口地址配没配」再登录：否则会先跑去连网络，
        // 拿一个「打不开登录页」的网络错误回来，把真正的原因盖掉
        if (!endpoints.isDayTableConfigured) {
            binding.advancedGroup.visibility = View.VISIBLE
            showError(getString(R.string.net_need_endpoint))
            return
        }

        if (binding.switchRemember.isChecked) {
            SecurePrefs.saveUsername(this, username)
            SecurePrefs.savePassword(this, password)
        } else {
            SecurePrefs.clear(this)
        }

        setBusy(true)
        lifecycleScope.launch {
            try {
                val csvFile = withContext(Dispatchers.IO) { doFetch(username, password) }
                setBusy(false)
                handOffToWizard(csvFile)
            } catch (e: HubException) {
                setBusy(false)
                showError(e.message ?: getString(R.string.net_failed))
            } catch (e: Exception) {
                setBusy(false)
                showError(
                    getString(R.string.net_failed) + "\n" + (e.message ?: e.javaClass.simpleName)
                )
            }
        }
    }

    private fun doFetch(username: String, password: String): File {
        val session = HubSession()
        session.login(endpoints.loginUrl, username, password)
        val fetcher = HubTimetableFetcher(session)
        val result = fetcher.fetch(endpoints, from, to) { done, total ->
            runOnUiThread { renderProgress(done, total) }
        }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "hub_timetable.csv")
        file.outputStream().use { fetcher.writeCsv(result.table, it) }
        return file
    }

    /** 把生成的 CSV 交给导入向导，走「预览 → 列映射 → 入库」 */
    private fun handOffToWizard(file: File) {
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(this, ImportWizardActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(uri, "text/csv")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        pickFile.launch(intent)
        finish()
    }

    // ---------------- 日期范围 ----------------

    private fun pickDate(isFrom: Boolean) {
        val current = if (isFrom) from else to
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = LocalDate.of(year, month + 1, day)
                if (isFrom) from = picked else to = picked
                renderRange()
            },
            current.year, current.monthValue - 1, current.dayOfMonth
        ).show()
    }

    private fun renderRange() {
        binding.btnFrom.text = getString(R.string.net_from, from.format(displayFmt))
        binding.btnTo.text = getString(R.string.net_to, to.format(displayFmt))
    }

    // ---------------- 状态 ----------------

    private fun setBusy(busy: Boolean) {
        binding.btnFetch.isEnabled = !busy
        binding.btnFetch.text =
            if (busy) getString(R.string.net_fetching) else getString(R.string.net_start)
        binding.progress.visibility = if (busy) View.VISIBLE else View.GONE
        binding.tvStatus.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun renderProgress(done: Int, total: Int) {
        if (total <= 0) {
            binding.tvStatus.text = getString(R.string.net_status_login)
            return
        }
        binding.progress.max = total
        binding.progress.progress = done
        binding.tvStatus.text = getString(R.string.net_status_fetching, done, total)
    }

    private fun showError(message: String) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.net_failed_title)
            .setMessage(message + "\n\n" + getString(R.string.net_fallback_hint))
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    private fun showHelp() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.net_help_title)
            .setMessage(R.string.net_help_body)
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }
}
