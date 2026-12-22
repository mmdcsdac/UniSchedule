package com.unischedule.data.network;

import java.util.regex.Pattern;

/**
 * 从 WebView 里捕获的 XHR/fetch 地址中识别课表接口。
 *
 * 华科 HUB 现在走统一身份认证（RSA + 验证码 / 企业微信扫码），
 * 原生代码复刻登录不可靠；改为用户在内置网页里正常登录，
 * 点一次「查询」，由注入脚本自动记下那条请求地址，免去 F12 抓包。
 *
 * 纯 Java/Kotlin 通用 JVM 逻辑，可直接单测。
 */
public final class HubRequestSniffer {

    private static final Pattern STATIC_ASSET = Pattern.compile(
            "\\.(js|css|png|jpe?g|gif|ico|woff2?|ttf|svg|map|html?)(\\?|$)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TIMETABLE_HINT = Pattern.compile(
            "(kb|timetable|schedule|course|lesson|class|jx|day|week|query|search|api|list)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DATE_LITERAL = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private HubRequestSniffer() {}

    /** 是否是值得记下来的课表取数请求（排除静态资源与 CAS 认证页） */
    public static boolean isCandidate(String url) {
        if (url == null) return false;
        String u = url.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false;
        if (u.contains("/cas/") || u.contains("hustpass.jsp")) return false;
        if (STATIC_ASSET.matcher(u).find()) return false;
        return TIMETABLE_HINT.matcher(u).find();
    }

    /** 把 URL 里的具体日期替换成 {date} 占位符，供逐日抓取复用 */
    public static String toDateTemplate(String url) {
        if (url == null) return "";
        return DATE_LITERAL.matcher(url).replaceAll(HubEndpoints.DATE_PLACEHOLDER);
    }
}
