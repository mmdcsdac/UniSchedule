package com.unischedule.data.network

import android.util.Base64
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** 网络/登录过程的错误，message 直接给用户看 */
class HubException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * hub.hust.edu.cn 的会话：登录 + 带 cookie 取页面。
 *
 * ## 登录流程（已确认）
 *
 * 1. GET 登录页，正则抓隐藏字段 `ln`（**每次页面加载都变**，必须先抓再提交）
 * 2. POST `username` / `password` / `ln`，其中 **password 是 Base64 编码**的原文
 *    （页面 JS 用 `$.base64.encode()` 处理）
 * 3. 服务端 `session.setAttribute("loginUser", …)`，之后靠 `jsessionid` cookie 识别
 *
 * ## 未知项与应对
 *
 * 登录 POST 的确切地址没有抓包记录，这里默认提交回登录页自身
 * （JSP 应用的常见写法），失败时给出明确提示。日课表取数地址同理，
 * 由 [HubEndpoints] 让用户配置。
 *
 * 全程用 HttpURLConnection + CookieManager，不引 OkHttp —— 请求数很少，
 * 平台自带的能力够用，也少一个依赖。
 */
class HubSession(private val cookieHeader: String? = null) {

    init {
        // 每次新建会话都换一个独立的 CookieManager，避免串号
        CookieHandler.setDefault(
            CookieManager(null, CookiePolicy.ACCEPT_ALL)
        )
    }

    /**
     * 登录。成功返回 Unit，失败抛 [HubException]（message 面向用户）。
     *
     * @return 登录后页面文本，交给调用方判断是否真的登进去了
     */
    fun login(loginUrl: String, username: String, password: String): String {
        val loginPage = httpGet(loginUrl)
            ?: throw HubException("打不开登录页，请检查网络或校园网连接")

        val token = extractLn(loginPage)
            ?: throw HubException(
                "登录页里没有找到 ln 字段，教务系统可能改版了。\n" +
                    "可改用「从文件导入」继续使用。"
            )

        val body = buildString {
            append("username=").append(enc(username))
            append("&password=").append(enc(base64(password)))
            append("&ln=").append(enc(token))
        }

        val response = httpPost(loginUrl, body)
            ?: throw HubException("登录请求失败，请检查网络")

        // 登录失败的典型信号：响应里还带着 ln 字段（说明又被踹回登录页）
        if (extractLn(response) != null && !response.contains(BODY_TABLE_MARKER)) {
            throw HubException("登录失败：账号或密码不正确，也可能需要验证码")
        }
        return response
    }

    /** 取一个地址的 HTML。失败抛 [HubException] 而不是返回 null，调用方无需判空 */
    fun get(url: String): String =
        httpGet(url) ?: throw HubException("获取课表数据失败：$url")

    // ---------------- HTTP ----------------

    private fun httpGet(url: String): String? = runCatching {
        val connection = openConnection(url).apply { requestMethod = "GET" }
        readResponse(connection)
    }.getOrNull()

    private fun httpPost(url: String, body: String): String? = runCatching {
        val connection = openConnection(url).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use {
            it.write(body)
        }
        readResponse(connection)
    }.getOrNull()

    private fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            // 老系统会检查 Referer / UA，缺了容易被当成盗链
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Referer", url)
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "identity") // 不请求压缩，省去解压
            // 网页登录（WebView）拿到的会话 cookie 直接注入，
            // 省去在原生侧复刻 RSA 加密 + 验证码登录
            if (!cookieHeader.isNullOrBlank()) {
                setRequestProperty("Cookie", cookieHeader)
            }
        }

    private fun readResponse(connection: HttpURLConnection): String {
        val stream = if (connection.responseCode in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        } ?: throw HubException("服务器返回 ${connection.responseCode}")
        return BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use {
            it.readText()
        }
    }

    // ---------------- 解析 ----------------

    /**
     * 抓隐藏字段 `ln`。
     *
     * 页面上可能是 `<input type="hidden" name="ln" value="xxx">`，
     * 属性顺序不保证，所以两个方向各匹配一次。
     */
    fun extractLn(html: String): String? {
        val nameFirst = Regex(
            "name=[\"']ln[\"'][^>]*value=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)
        if (!nameFirst.isNullOrBlank()) return nameFirst

        return Regex(
            "value=[\"']([^\"']+)[\"'][^>]*name=[\"']ln[\"']",
            RegexOption.IGNORE_CASE
        ).find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
    }

    private fun base64(text: String): String =
        Base64.encodeToString(text.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

    private fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

    private companion object {
        const val BODY_TABLE_MARKER = "el-table__body"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
