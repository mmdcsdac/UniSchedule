package com.unischedule.data.network

import android.content.Context

/**
 * 教务系统的接口地址配置。
 *
 * ## 为什么地址要可配置
 *
 * hub.hust.edu.cn 是 JSP + Vue 的老系统，**日课表的取数接口不是公开 API**。
 * 从页面结构能看出它是「按日期查询」的（日期选择器 + 查询按钮），
 * 但具体的 XHR 地址只有抓包才能确定。学校改版时地址也会变。
 *
 * 把地址做成用户可填的配置，而不是硬编码常量：
 *  - 换地址不用等 App 发版
 *  - 抓包方法写在界面上，用户（或下一个维护者）能自己修
 *
 * 抓取方法：电脑浏览器登录 hub → F12 → Network → 选一天点「查询」→
 * 复制那条 XHR 的 URL。若 URL 里带日期参数，把它替换成 `{date}` 占位符。
 */
class HubEndpoints(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("hub_endpoints", Context.MODE_PRIVATE)

    /** 登录页（GET 抓 ln，POST 提交账号密码） */
    var loginUrl: String
        get() = normalize(prefs.getString(KEY_LOGIN, null)) ?: DEFAULT_LOGIN
        set(value) = prefs.edit().putString(KEY_LOGIN, normalize(value)).apply()

    /**
     * 日课表取数地址。支持 `{date}` 占位符（会被替换成 yyyy-MM-dd）；
     * 没有占位符时会自动追加 `?date=yyyy-MM-dd`。
     *
     * 默认为空 —— 空表示「还没配置」，导入时会给出明确的抓包指引而不是瞎猜。
     */
    var dayTableUrl: String
        get() = normalize(prefs.getString(KEY_DAY, null)).orEmpty()
        set(value) = prefs.edit().putString(KEY_DAY, normalize(value)).apply()

    val isDayTableConfigured: Boolean get() = dayTableUrl.isNotBlank()

    /** 把日期填进 URL 模板 */
    fun dayUrlFor(date: String): String {
        val template = dayTableUrl
        if (template.isBlank()) return ""
        if (template.contains(DATE_PLACEHOLDER)) {
            return template.replace(DATE_PLACEHOLDER, date)
        }
        val separator = if (template.contains('?')) '&' else '?'
        return "$template$separator" + "date=$date"
    }

    private fun normalize(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
        }

    companion object {
        const val DATE_PLACEHOLDER = "{date}"

        /** 登录页 —— 这个地址是确认过的（页面本身），不是猜的 */
        const val DEFAULT_LOGIN = "http://hub.hust.edu.cn/index.jsp"

        private const val KEY_LOGIN = "login_url"
        private const val KEY_DAY = "day_table_url"
    }
}
