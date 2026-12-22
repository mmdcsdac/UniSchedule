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
import com.unischedule.R
import com.unischedule.data.network.HubEndpoints
import com.unischedule.data.network.HubException
import com.unischedule.data.network.HubRequestSniffer
import com.unischedule.data.network.HubSession
import com.unischedule.data.network.HubTimetableFetcher
import com.unischedule.databinding.ActivityHustWebImportBinding
import com.unischedule.ui.importwizard.ImportWizardActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/**
 * 华中科技大学 HUB 专属网页导入。
 *
 * ## 为什么用 WebView 而不是原生登录
 *
 * 实测 hub.hust.edu.cn 已切到统一身份认证 `/cas/login`：
 * 表单带 RSA 加密字段、动态 `lt`/`execution` token 和图形验证码，
 * 也支持企业微信扫码。原生复刻既脆弱又绕不过验证码。
 *
 * 让用户在应用内网页里正常登录（输密码+验证码，或扫码），
 * 再在课表页点一次「查询」：注入脚本自动捕获那条 XHR/fetch 地址，
 * 并取出 WebView 会话 Cookie，之后由原生逐日抓整学期并交给导入向导。
 * 用户全程不需要 F12 抓包，也不需要填接口地址。
 */
class HustWebImportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHustWebImportBinding
    private lateinit var endpoints: HubEndpoints

    private var capturedUrl: String? = null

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
        capturedUrl = endpoints.dayTableUrl.takeIf { HubRequestSniffer.isCandidate(it) }
        renderCaptured()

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
            startActivity(Intent(this, NetworkImportActivity::class.java))
        }

        binding.webView.loadUrl(HUB_HOME)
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

    private inner class Bridge {
        @JavascriptInterface
        fun onRequest(url: String?) {
            if (!HubRequestSniffer.isCandidate(url)) return
            val normalized = HubRequestSniffer.toDateTemplate(url)
            runOnUiThread {
                capturedUrl = normalized
                endpoints.dayTableUrl = normalized
                renderCaptured()
            }
        }
    }

    private fun renderCaptured() {
        val ready = capturedUrl != null
        binding.btnFetchAll.isEnabled = ready
        binding.tvWebStatus.text = if (ready) {
            getString(R.string.hust_web_status_ready)
        } else {
            getString(R.string.hust_web_status_wait)
        }
    }

    private fun startFetch() {
        val template = capturedUrl ?: return
        val cookie = collectCookie()
        if (cookie.isBlank()) {
            showError(getString(R.string.hust_web_no_cookie))
            return
        }
        endpoints.dayTableUrl = template
        binding.btnFetchAll.isEnabled = false
        binding.tvWebStatus.text = getString(R.string.hust_web_status_fetching)
        lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val session = HubSession(cookie)
                    val fetcher = HubTimetableFetcher(session)
                    val from = LocalDate.now().minusDays(60)
                    val to = LocalDate.now().plusDays(140)
                    val result = fetcher.fetch(endpoints, from, to) { done, total ->
                        runOnUiThread {
                            binding.tvWebStatus.text =
                                getString(R.string.hust_web_status_progress, done, total)
                        }
                    }
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    File(dir, "hub_timetable.csv").also { out ->
                        out.outputStream().use { fetcher.writeCsv(result.table, it) }
                    }
                }
                handOffToWizard(file)
                finish()
            } catch (e: HubException) {
                binding.btnFetchAll.isEnabled = true
                showError(e.message ?: getString(R.string.hust_web_failed))
            } catch (e: Exception) {
                binding.btnFetchAll.isEnabled = true
                showError(getString(R.string.hust_web_failed) + "\n" + e.message)
            }
        }
    }

    /** 取出 WebView 里 HUB 域名下的会话 cookie，注入原生抓取请求 */
    private fun collectCookie(): String {
        val manager = CookieManager.getInstance()
        return listOf("https://hub.hust.edu.cn", "http://hub.hust.edu.cn")
            .mapNotNull { manager.getCookie(it)?.takeIf { c -> c.isNotBlank() } }
            .distinct()
            .joinToString("; ")
    }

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
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.hust_web_failed_title)
            .setMessage(message + "\n\n" + getString(R.string.net_fallback_hint))
            .setPositiveButton(R.string.action_confirm, null)
            .show()
    }

    private companion object {
        const val HUB_HOME = "https://hub.hust.edu.cn/hustpass.jsp"

        /** 在页面脚本运行前钩住 XHR / fetch，用户点一次「查询」即可拿到课表接口 */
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
