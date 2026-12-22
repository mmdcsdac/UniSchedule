package com.unischedule.data.network

import android.content.Context

/**
 * 华科 HUB 网页课表的**第二套配置**（直连 JSON 接口，不靠抓包）。
 *
 * ## 为什么再加一套配置
 *
 * 原先的 [HubEndpoints] 存的是「用户抓包得到的日课表地址」，依赖
 * WebView 钩住 XHR/fetch + 解析 Element UI 的 HTML 表格。实测用户在
 * HUB 新版「总课表」页点「抓取整学期课表」毫无反应：总课表页根本不发
 * 那条带日期的 XHR，抓不到地址，按钮一直不可用。
 *
 * 现在从网页源码取证到真实接口（见 [HUST_HUB]），把「域名 + 各接口路径」
 * 单独存为一套配置，登录后直接带 WebView 会话 Cookie 调 JSON 接口。
 * 老配置原样保留在「手动配置」里，两条路互不干扰。
 *
 * ## 可改项
 *
 * 学校换域名或改接口路径时，只改这里的配置即可，不用重新发版抓包。
 * [termOverride] 非空时抓取指定学期（如 `20261`），为空则自动取当前学期。
 */
data class HubWebApiConfig(
    /** HUB 服务根地址，不含尾斜杠 */
    val baseUrl: String,
    /** 取当前学期信息的路径，返回 XQH / QSRQ / JSRQ */
    val currentTermPath: String,
    /** 取学期列表的路径，返回 XQH / XQMC 数组 */
    val termListPath: String,
    /** 取周次范围的路径，参数 XQH，返回 ZCFW */
    val weekRangePath: String,
    /** 按日期取日课表的路径，参数 DATE=yyyy-MM-dd，返回课程 JSON 数组 */
    val daySchedulePath: String,
    /** 指定学期号；空表示自动用当前学期 */
    val termOverride: String = ""
) {
    /** 拼出完整请求地址；query 已含 ? 时直接追加 */
    fun endpoint(path: String, query: String = ""): String {
        val root = baseUrl.trimEnd('/')
        val p = if (path.startsWith("/")) path else "/$path"
        return if (query.isBlank()) "$root$p" else "$root$p?$query"
    }

    companion object {
        /**
         * 实测取证所得（2026-12-22，hubs.hust.edu.cn 课表查询页内联脚本）。
         *
         * 页面入口：`/basicInformation/scheduleInformation/index`
         * 学期信息：`/schedule/getCurrentXq`
         * 学期列表：`/schedule/getXqhList`
         * 周次范围：`/schedule/selectZzc?XQH=20261`
         * 日课表：`/schedule/getStudentScheduleByDate?DATE=2026-08-31`
         */
        val HUST_HUB = HubWebApiConfig(
            baseUrl = "https://hubs.hust.edu.cn",
            currentTermPath = "/schedule/getCurrentXq",
            termListPath = "/schedule/getXqhList",
            weekRangePath = "/schedule/selectZzc",
            daySchedulePath = "/schedule/getStudentScheduleByDate"
        )
    }
}

/**
 * 第二套配置的持久化读写（独立 SharedPreferences，避免污染老抓包配置）。
 */
class HubWebApiSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("hub_web_api", Context.MODE_PRIVATE)

    fun load(): HubWebApiConfig = HubWebApiConfig(
        baseUrl = prefs.getString(KEY_BASE, HubWebApiConfig.HUST_HUB.baseUrl) ?: HubWebApiConfig.HUST_HUB.baseUrl,
        currentTermPath = prefs.getString(KEY_TERM, HubWebApiConfig.HUST_HUB.currentTermPath)
            ?: HubWebApiConfig.HUST_HUB.currentTermPath,
        termListPath = prefs.getString(KEY_TERM_LIST, HubWebApiConfig.HUST_HUB.termListPath)
            ?: HubWebApiConfig.HUST_HUB.termListPath,
        weekRangePath = prefs.getString(KEY_WEEK_RANGE, HubWebApiConfig.HUST_HUB.weekRangePath)
            ?: HubWebApiConfig.HUST_HUB.weekRangePath,
        daySchedulePath = prefs.getString(KEY_DAY, HubWebApiConfig.HUST_HUB.daySchedulePath)
            ?: HubWebApiConfig.HUST_HUB.daySchedulePath,
        termOverride = prefs.getString(KEY_TERM_OVERRIDE, "").orEmpty()
    )

    fun save(config: HubWebApiConfig) {
        prefs.edit()
            .putString(KEY_BASE, config.baseUrl.trim())
            .putString(KEY_TERM, config.currentTermPath.trim())
            .putString(KEY_TERM_LIST, config.termListPath.trim())
            .putString(KEY_WEEK_RANGE, config.weekRangePath.trim())
            .putString(KEY_DAY, config.daySchedulePath.trim())
            .putString(KEY_TERM_OVERRIDE, config.termOverride.trim())
            .apply()
    }

    fun resetToHustDefault() = save(HubWebApiConfig.HUST_HUB)

    private companion object {
        const val KEY_BASE = "base_url"
        const val KEY_TERM = "current_term_path"
        const val KEY_TERM_LIST = "term_list_path"
        const val KEY_WEEK_RANGE = "week_range_path"
        const val KEY_DAY = "day_schedule_path"
        const val KEY_TERM_OVERRIDE = "term_override"
    }
}
