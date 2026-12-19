package com.unischedule.data.network

/**
 * 解析 hub.hust.edu.cn 日课表的 HTML。
 *
 * ## 页面结构（来自真实页面）
 *
 * 页面是 Element UI 的表格，结构极其规整：
 * ```
 * <table class="el-table__header">
 *   <thead><tr><th class="...el-table__cell"><div class="cell">序号</div></th>…</tr></thead>
 * </table>
 * <table class="el-table__body">
 *   <tbody>
 *     <tr class="el-table__row">
 *       <td class="...el-table__cell"><div class="cell"><span>01</span></div></td>…
 *     </tr>
 *   </tbody>
 * </table>
 * ```
 *
 * ## 为什么手写解析而不是引 jsoup
 *
 * 构建环境离线加不了依赖；而这里要抽的东西非常窄（两张表的单元格文本），
 * 手写状态机一百来行、纯函数、可单测。**代价**：它只认 Element UI 这一种结构，
 * 学校换前端框架就会解析出空表 —— 这正是调用方必须把「解析出 0 行」
 * 当成错误而不是「今天没课」的原因。
 *
 * 纯 Kotlin，无 Android 依赖，JVM 单测直接喂 HTML 字符串。
 */
object HubHtmlParser {

    /** 一张表的表头与数据行 */
    data class Table(val headers: List<String>, val rows: List<List<String>>) {
        val isEmpty: Boolean get() = rows.isEmpty()
    }

    /**
     * 解析日课表页面。
     *
     * @return 表头 + 数据行；页面上没有课表表格（未登录 / 改版 / 当天无课）时
     *         返回 null，由调用方区分「页面结构不对」与「表格是空的」
     */
    fun parseDayTable(html: String): Table? {
        val headerBlock = extractTable(html, "el-table__header") ?: return null
        val bodyBlock = extractTable(html, "el-table__body") ?: return null

        val headers = extractCells(headerBlock, "th").map(::cellText)
        val rows = extractRows(bodyBlock).map { row ->
            extractCells(row, "td").map(::cellText)
        }
        return Table(headers, rows)
    }

    // ---------------- 结构抽取 ----------------

    /**
     * 取出 class 含 [classMarker] 的那张 `<table>` 的内容。
     *
     * 用「找到起始标签 → 扫描到配对的 </table>」而不是非贪婪正则：
     * 单元格里可能有嵌套标签，非贪婪正则会提前截断。
     */
    private fun extractTable(html: String, classMarker: String): String? {
        val marker = "class=\""
        var searchFrom = 0
        while (true) {
            val tableStart = html.indexOf("<table", searchFrom)
            if (tableStart < 0) return null
            val tagEnd = html.indexOf('>', tableStart)
            if (tagEnd < 0) return null
            val openTag = html.substring(tableStart, tagEnd)
            val close = html.indexOf("</table>", tagEnd)
            if (close < 0) return null

            if (openTag.contains(marker) && openTag.contains(classMarker)) {
                return html.substring(tagEnd + 1, close)
            }
            searchFrom = close + 1
        }
    }

    /** 取出块内所有 `<tag …>…</tag>` 的内容（tag 为 th 或 td） */
    private fun extractCells(block: String, tag: String): List<String> {
        val open = "<$tag"
        val close = "</$tag>"
        val result = mutableListOf<String>()
        var index = 0
        while (true) {
            val start = block.indexOf(open, index)
            if (start < 0) break
            val tagEnd = block.indexOf('>', start)
            if (tagEnd < 0) break
            // 自闭合的 <col /> 之类不在此列；th/td 一定有成对闭合
            val end = block.indexOf(close, tagEnd)
            if (end < 0) break
            result += block.substring(tagEnd + 1, end)
            index = end + close.length
        }
        return result
    }

    /** 取出 tbody 内所有 `<tr class="el-table__row">` 的内容 */
    private fun extractRows(bodyBlock: String): List<String> {
        val open = "<tr"
        val close = "</tr>"
        val result = mutableListOf<String>()
        var index = 0
        while (true) {
            val start = bodyBlock.indexOf(open, index)
            if (start < 0) break
            val tagEnd = bodyBlock.indexOf('>', start)
            if (tagEnd < 0) break
            val end = bodyBlock.indexOf(close, tagEnd)
            if (end < 0) break
            val openTag = bodyBlock.substring(start, tagEnd)
            // 只认数据行；表头行（在 thead 里）不在 body 内，但保险起见仍判一次
            if (openTag.contains("el-table__row")) {
                result += bodyBlock.substring(tagEnd + 1, end)
            }
            index = end + close.length
        }
        return result
    }

    /**
     * 取单元格的可见文本。
     *
     * 单元格里可能是 `<div class="cell">2026-9-10</div>`，
     * 也可能再套一层 `<span style="font-weight: bold;">01</span>` ——
     * 一律剥掉标签、解实体、合并空白。
     */
    fun cellText(cellHtml: String): String =
        unescape(stripTags(cellHtml)).replace(Regex("\\s+"), " ").trim()

    private fun stripTags(html: String): String =
        html.replace(Regex("<[^>]*>"), " ")

    private fun unescape(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&") // 必须最后做，否则 &amp;lt; 会被解成 <
}
