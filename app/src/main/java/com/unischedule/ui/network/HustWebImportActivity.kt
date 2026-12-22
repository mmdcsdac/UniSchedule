package com.unischedule.ui.network

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.unischedule.R
import com.unischedule.data.network.HubEndpoints
import com.unischedule.data.network.HubException
import com.unischedule.data.network.HubRequestSniffer
import com.unischedule.data.network.HubSession
import com.unischedule.data.network.HubTimetableFetcher
import com.unischedule.data.network.HubWebApiConfig
import com.unischedule.data.network.HubWebApiFetcher
import com.unischedule.data.network.HubWebApiSettings
import com.unischedule.databinding.ActivityHustWebImportBinding
import com.unischedule.ui.importwizard.ImportWizardActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 华中科技大学 HUB 专属网页导入（第二套配置：直连 JSON 接口）。
 *
 * ## 为什么不再依赖抓包
 *
 * 用户平时导入的 Excel 是「22 列明细表」，而 HUB 网页的「总课表」是
 * 按周 × 星期排列的网格，不发旧版日课表那条带日期的 XHR。旧实现靠
 * WebView 钩 XHR 拿到地址，用户在总课表页点「抓取整学期课表」毫无反应。
 *
 * 现在从课表查询页源码取证到真实接口（见 [HubWebApiConfig.HUST_HUB]）：
 * 用户在应用内网页正常登录（RSA + 验证码 / 企业微信扫码），
 * 取出 `hubs.hust.edu.cn` 会话 Cookie，直接调用
 * `getCurrentXq` → `selectZzc` → `getStudentScheduleByDate` 逐日取 JSON，
 * 转成与 Excel 完全一致的 22 列 CSV 交给导入向导。
 *
 * ## 明确的信息边界
 *
 * 网页端只含排课信息，**没有「教学内容」（每节课具体讲什么）**，
 * 也没有课程类别、授课方式、职称、语种等列。页面顶部和抓取完成后
 * 都显式提醒，避免用户误以为导入结果与 Excel 完全等价。
 */
class HustWebImportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHustWebImportBinding
    private lateinit var endpoints: HubEndpoints
    private lateinit var apiConfig: HubWebApiConfig

    private val handOff = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { /* 课表由 Room Flow 自动刷新 */ }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHustWebImportBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.unischedule.ui.theme.ThemeApplier.apply(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        endpoints = HubEndpoints(this)
        apiConfig = HubWebApiSettings(this).load()
        renderFetchButton()

        CookieManager.getInstance().setAcceptCookie(true)
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
            loadsImagesAutomatically = true
            userAgentString = (userAgentString.orEmpty() + " UniSchedule/2.0")
        }
        binding.webView.addJavascriptInterface(Bridge(), "UniScheduleBridge")
        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                view?.evaluateJavascript(HOOK_SCRIPT, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                renderFetchButton()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean = false
        }
        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressWeb.visibility =
                    if (newProgress in 1..99) View.VISIBLE else View.GONE
                binding.progressWeb.progress = newProgress
            }
        }

        binding.btnFetchAll.setOnClickListener { startFetch() }
        binding.btnAdvanced.setOnClickListener {
            startActivity(Intent(this, HubWebApiConfigActivity::class.java))
        }

        binding.webView.loadUrl(HUB_SCHEDULE_PAGE)
    }

    override fun onResume() {
        super.onResume()
        apiConfig = HubWebApiSettings(this).load()
        renderFetchButton()
    }

    override fun onSupportNavigateUp(): Boolean {
        if (binding.webView.canGoBack()) {
            binding.webView.goBack()
            return true
        }
        finish()
        return true
    }

    override fun onDestroy() {
        binding.webView.destroy()
        super.onDestroy()
    }

    /** 旧钩子保留：用户点「查询」时顺手记下接口，供「接口配置」页参考 */
    private inner class Bridge {
        @JavascriptInterface
        fun onRequest(url: String?) {
            if (!HubRequestSniffer.isCandidate(url)) return
            val normalized = HubRequestSniffer.toDateTemplate(url)
            runOnUiThread {
                endpoints.dayTableUrl = normalized
            }
        }
    }

    /** 只要拿到 hubs.hust.edu.cn 的登录 Cookie，按钮就可用，不再等抓包 */
    private fun renderFetchButton() {
        val ready = collectHubCookie().isNotBlank()
        binding.btnFetchAll.isEnabled = ready
        binding.tvWebStatus.text = getString(
            if (ready) R.string.hust_web_status_ready else R.string.hust_web_status_wait
        )
    }

    private fun startFetch() {
        val cookie = collectHubCookie()
        if (cookie.isBlank()) {
            showError(getString(R.string.hust_web_no_cookie))
            return
        }
        binding.btnFetchAll.isEnabled = false
        binding.tvWebStatus.text = getString(R.string.hust_web_status_fetching)
        lifecycleScope.launch {
            try {
                val (file, days, rows) = withContext(Dispatchers.IO) {
                    val session = HubSession(cookie)
                    val fetcher = HubWebApiFetcher(apiConfig) { session.get(it) }
                    val result = fetcher.fetch { done, total ->
                        runOnUiThread {
                            binding.tvWebStatus.text =
                                getString(R.string.hust_web_status_progress, done, total)
                        }
                    }
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    val out = File(dir, "hub_timetable.csv")
                    out.outputStream().use { HubTimetableFetcher(session).writeCsv(result.table, it) }
                    Triple(out, result.days, result.table.rows.size)
                }
                MaterialAlertDialogBuilder(this@HustWebImportActivity)
                    .setTitle(R.string.hust_web_done_title)
                    .setMessage(getString(R.string.hust_web_done_message, days, rows))
                    .setPositiveButton(R.string.action_confirm) { _, _ ->
                        handOffToWizard(file)
                        finish()
                    }
                    .setCancelable(false)
                    .show()
            } catch (e: HubException) {
                binding.btnFetchAll.isEnabled = true
                showError(e.message ?: getString(R.string.hust_web_failed))
            } catch (e: Exception) {
                binding.btnFetchAll.isEnabled = true
                showError(getString(R.string.hust_web_failed) + "\n" + e.message)
            }
        }
    }

    /** 只取 HUB 教学信息服务平台的会话 cookie，避免与旧 hub 域名的 JSESSIONID 混淆 */
    private fun collectHubCookie(): String =
        CookieManager.getInstance().getCookie("https://hubs.hust.edu.cn").orEmpty().trim()

    private fun handOffToWizard(file: File) {
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(this, ImportWizardActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            setDataAndType(uri, "text/csv")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        handOff.launch(intent)
    }

    private fun showError(message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hust_web_failed_title)
            .setMessage(message + "\n\n" + getString(R.string.net_fallback_hint))
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    private companion object {
        /** 直接进课表查询页；未登录会自动跳统一身份认证 */
        const val HUB_SCHEDULE_PAGE = "https://hubs.hust.edu.cn/basicInformation/scheduleInformation/index"

        /** 兼容旧链路：顺手记录页面上发出的取数请求 */
        const val HOOK_SCRIPT = """
(function(){
  if (window.__uniScheduleHooked) return;
  window.__uniScheduleHooked = true;
  var send = function(u){
    try { if (window.UniScheduleBridge) window.UniScheduleBridge.onRequest(String(u)); } catch(e){}
  };
  var origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(m, u){
    send(u);
    return origOpen.apply(this, arguments);
  };
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input){
      var u = (typeof input === 'string') ? input : (input && input.url) || '';
      send(u);
      return origFetch.apply(this, arguments);
    };
  }
})();
"""
    }
}
