package com.unischedule.review.markdown

/**
 * 极简 Markdown → 纯文本渲染器（纯 JVM，可单测）。
 *
 * 设计取舍：Android 端没有 Markdown 依赖，而学习资料只需要「读得懂」，
 * 不需要完整 CommonMark。这里做四件确定的事：
 *  1. **先挖出数学段**（行内 `$...$` 与独立 `$$...$$`），用哨兵占位保护，
 *     使后续 Markdown 处理不会把 `*` `_` 反斜杠吃掉（README 第 6 节第 5 条）
 *  2. 处理标题、加粗、行内代码、无序/有序列表、表格分隔行
 *  3. 恢复数学段：交给 [LiteMath] 转成可读文本（上下标 / 分数 / 希腊字母）
 *  4. 不执行任何脚本、不解析任何远程图片语法 —— 纯文本输出，无注入面
 *
 * 注意 JSON 转义由 LiteJson 层处理，这里不做二次反转义。
 */
object LiteMarkdown {

    private const val SENTINEL = "\u0000MDX" // 占位前缀，正文不会出现 NUL
    private const val CODE_SENTINEL = "\u0000MDC" // 代码块占位：内部公式必须原样，不渲染

    /** 渲染成适合 TextView 展示的纯文本 */
    fun render(source: String): String {
        val math = ArrayList<String>()
        val codes = ArrayList<String>()

        // ---- 0. 先挖走代码块：里面的 $x$ 是代码，不是公式 ----
        var text = protectCodeBlocks(source, codes)
        // ---- 1. 保护数学段：先 $$...$$（可跨行），再 $...$（行内）----
        text = protectBlockMath(text, math)
        text = protectInlineMath(text, math)

        // ---- 2. Markdown 结构 ----
        val out = StringBuilder()
        var inCodeFence = false
        for (rawLine in text.lines()) {
            val line = rawLine.trimEnd()

            if (line.startsWith("```")) {
                inCodeFence = !inCodeFence
                continue
            }
            if (inCodeFence) {
                out.append(line).append('\n')
                continue
            }

            when {
                // 表格分隔行 |---|---| → 画一条细分隔（不渲染表格本体，保留列名与内容行）
                isTableDivider(line) -> out.append("────────────\n")

                line.startsWith("# ") -> out.append(line.removePrefix("# ")).append('\n')
                    .append('\n')
                line.startsWith("## ") -> out.append(line.removePrefix("## ")).append('\n')
                    .append('\n')
                line.startsWith("### ") -> out.append(line.removePrefix("### ")).append('\n')

                line.startsWith("- ") || line.startsWith("* ") ->
                    out.append("• ").append(line.removeRange(0, 2)).append('\n')

                Regex("^\\d+\\.\\s").containsMatchIn(line) ->
                    out.append(line).append('\n')

                else -> out.append(stripInline(line)).append('\n')
            }
        }

        // ---- 3. 恢复数学段 ----
        var result = out.toString()
        math.forEachIndexed { i, formula ->
            result = result.replace("$SENTINEL$i\u0000", LiteMath.render(formula))
        }
        codes.forEachIndexed { i, code ->
            result = result.replace("$CODE_SENTINEL$i\u0000", code)
        }
        return result.trimEnd()
    }

    /** 把 ```...``` 整块挖出，避免块内公式被当真公式渲染 */
    private fun protectCodeBlocks(source: String, codes: MutableList<String>): String {
        val regex = Regex("```[a-zA-Z]*\\s*\\n?([\\s\\S]*?)```")
        return regex.replace(source) { m ->
            val idx = codes.size
            codes += m.groupValues[0]
            "$CODE_SENTINEL$idx\u0000"
        }
    }

    /** 提取行内公式原文，供「公式渲染失败显示原式」校验用 */
    fun extractInlineMath(source: String): List<String> {
        val found = ArrayList<String>()
        Regex("(?<!\\$)\\\$([^$\\n]+)\\\$(?!\\$)").findAll(source).forEach {
            found += it.groupValues[1]
        }
        return found
    }

    private fun protectBlockMath(source: String, math: MutableList<String>): String {
        val regex = Regex("\\$\\$([\\s\\S]*?)\\$\\$")
        return regex.replace(source) { m ->
            val idx = math.size
            math += m.groupValues[0]
            "$SENTINEL$idx\u0000"
        }
    }

    private fun protectInlineMath(source: String, math: MutableList<String>): String {
        val regex = Regex("(?<!\\$)\\\$([^$\\n]+)\\\$(?!\\$)")
        return regex.replace(source) { m ->
            val idx = math.size
            math += m.groupValues[0]
            "$SENTINEL$idx\u0000"
        }
    }

    private fun stripInline(line: String): String {
        var s = line
        // 加粗 **x** / __x__ → x
        s = Regex("\\*\\*([^*]+)\\*\\*").replace(s, "$1")
        s = Regex("__([^_]+)__").replace(s, "$1")
        // 行内代码 `x` → x
        s = Regex("`([^`]+)`").replace(s, "$1")
        // 表格竖线 → 空格（保留内容，避免 |---| 之类残留）
        if (s.startsWith("|") && s.endsWith("|")) {
            s = s.trim('|').replace('|', '\t')
        }
        // 图片语法 ![alt](path) → 只留 alt（图片由上层按 asset 字段单独加载）
        s = Regex("!\\[([^]]*)\\]\\([^)]*\\)").replace(s, "$1")
        // 链接 [text](url) → 只留 text，绝不保留 url（不触发远程请求）
        s = Regex("\\[([^]]+)\\]\\([^)]*\\)").replace(s, "$1")
        return s
    }

    private fun isTableDivider(line: String): Boolean {
        val t = line.trim().trim('|').replace(" ", "")
        if (t.isEmpty()) return false
        return t.split('|').all { it.matches(Regex(":?-{3,}:?")) }
    }
}
