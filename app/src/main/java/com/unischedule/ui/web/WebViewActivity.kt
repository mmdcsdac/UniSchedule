package com.unischedule.ui.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import com.unischedule.R
import com.unischedule.data.entity.Bookmark
import com.unischedule.databinding.ActivityWebViewBinding

/**
 * 应用内浏览器：书签点开后的落地页。
 *
 * ## 与系统浏览器的取舍
 *
 * 不直接跳系统浏览器：留在 App 里才能拿到「回退是回上一页还是退出」、
 * 「桌面版 UA」这些课表场景真正要的控制权。页内提供
 * 「在系统浏览器打开」菜单，用户随时可以跳出去。
 *
 * ## WebView 不可用的兜底
 *
 * 个别 ROM / 精简镜像没有 WebView Provider，WebView 构造会直接抛
 * MissingWebViewPackageException —— 必须兜住并给出可理解的错误页，
 * 而不是让用户看到一个崩溃。
 */
class WebViewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebViewBinding
    private var webView: WebView? = null

    private val url: String by lazy {
        intent.getStringExtra(EXTRA_URL) ?: "about:blank"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebViewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 应用用户配色（工具栏/按钮/开关等着色）
        com.unischedule.ui.theme.ThemeApplier.apply(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        setupWebView()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val view: WebView = try {
            WebView(this)
        } catch (e: Exception) {
            // 无 WebView Provider：整页换成错误提示，仍可「用系统浏览器打开」
            binding.webView.visibility = View.GONE
            binding.tvWebError.visibility = View.VISIBLE
            return
        }
        webView = view
        binding.webView.addView(
            view,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // 教务系统普遍是老技术栈，桌面 UA 才能正常渲染（书签可逐条开关）
            if (intent.getBooleanExtra(EXTRA_DESKTOP_MODE, false)) {
                userAgentString = DESKTOP_UA
            }
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                binding.progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.progress.visibility = View.GONE
                binding.toolbar.title = view?.title?.takeIf { it.isNotBlank() }
                    ?: binding.toolbar.title
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                // http(s) 继续在 WebView 里开；其它 scheme（电话、微信等）
                // 交给系统对应 App 处理
                val scheme = request?.url?.scheme ?: return false
                if (scheme == "http" || scheme == "https") return false
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                }
                return true
            }
        }

        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progress.progress = newProgress
                if (newProgress == 100) binding.progress.visibility = View.GONE
            }
        }

        view.loadUrl(url)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_web_view, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            // WebView 里有历史就回上一页，否则退出 —— 回退键的语义交给页面
            if (webView?.canGoBack() == true) {
                webView?.goBack()
            } else {
                finish()
            }
            true
        }
        R.id.menu_web_refresh -> {
            webView?.reload()
            true
        }
        R.id.menu_web_forward -> {
            if (webView?.canGoForward() == true) webView?.goForward()
            true
        }
        R.id.menu_web_external -> {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onBackPressed() {
        if (webView?.canGoBack() == true) {
            webView?.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_DESKTOP_MODE = "extra_desktop_mode"

        fun intent(context: Context, bookmark: Bookmark): Intent =
            Intent(context, WebViewActivity::class.java).apply {
                putExtra(EXTRA_URL, bookmark.url)
                putExtra(EXTRA_DESKTOP_MODE, bookmark.desktopMode)
            }

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
