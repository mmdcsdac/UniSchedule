package com.unischedule.review.markdown

/**
 * 轻量 LaTeX → 可读文本（纯 JVM，可单测，零依赖）。
 *
 * 目标不是 LaTeX 排版引擎，而是让手机上「看得懂」：
 *  - 上下标用 Unicode 字形（`a_{n+1}` → `aₙ₊₁`）
 *  - `\frac{A}{B}` → `(A)/(B)`，`\sqrt{A}` → `√(A)`
 *  - 希腊字母 / 运算符映射到 Unicode（`×`、`α`、`≤`）
 *
 * 处理不了的命令**原样保留**——宁可看到 `\unknown`，也不悄悄改掉公式含义。
 * 这样即使某条公式超出支持范围，用户仍能看到原始写法照着书推。
 */
object LiteMath {

    /** 去掉包裹的 `$` / `$$`，再渲染。裸公式也能直接传。 */
    fun render(source: String): String {
        var s = source.trim()
        if (s.startsWith("$$") && s.endsWith("$$") && s.length >= 4) {
            s = s.substring(2, s.length - 2)
        } else if (s.startsWith("$") && s.endsWith("$") && s.length >= 2) {
            s = s.substring(1, s.length - 1)
        }
        return renderBody(s.trim())
    }

    private fun renderBody(s: String): String {
        var out = replaceStructure(s, "frac") { args ->
            if (args.size >= 2) "(${args[0]})/(${args[1]})" else null
        }
        out = replaceStructure(out, "dfrac") { args ->
            if (args.size >= 2) "(${args[0]})/(${args[1]})" else null
        }
        out = replaceStructure(out, "sqrt") { args ->
            args.firstOrNull()?.let { "√($it)" }
        }
        out = replaceStructure(out, "text") { args -> args.firstOrNull() }
        out = replaceStructure(out, "mathrm") { args -> args.firstOrNull() }

        out = replaceScripts(out)

        for ((cmd, symbol) in SYMBOLS) {
            out = out.replace(cmd, symbol)
        }

        out = out.replace("\\left", "").replace("\\right", "")
        out = out.replace("\\,", " ").replace("\\;", " ").replace("\\!", "")
        out = out.replace("\\quad", " ").replace("\\qquad", "  ")
        out = out.replace("{", "").replace("}", "")
        return out.trim()
    }

    /**
     * 把 `\name{arg}{arg}` 形式的结构替换掉。
     * @param transform 返回 null 时保留原文（含参数），不破坏用户公式
     */
    private fun replaceStructure(
        text: String,
        name: String,
        transform: (List<String>) -> String?
    ): String {
        val result = StringBuilder()
        var i = 0
        val token = "\\$name"
        while (i < text.length) {
            if (!text.startsWith(token, i)) {
                result.append(text[i]); i++; continue
            }
            var pos = i + token.length
            val args = ArrayList<String>()
            while (pos < text.length && args.size < 2) {
                if (text[pos] == '{') {
                    val close = matchingBrace(text, pos) ?: break
                    args += renderBody(text.substring(pos + 1, close))
                    pos = close + 1
                } else if (!text[pos].isWhitespace()) {
                    args += text[pos].toString()
                    pos++
                } else break
            }
            val replacement = transform(args)
            if (replacement == null || args.isEmpty()) {
                result.append(text, i, pos)
            } else {
                result.append(replacement)
            }
            i = pos
        }
        return result.toString()
    }

    /** 找到 `{` 对应的 `}`，忽略嵌套 */
    private fun matchingBrace(text: String, open: Int): Int? {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return null
    }

    /** 处理 `^` / `_`：带花括号取整组，否则取紧跟的一个字符 */
    private fun replaceScripts(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '^' || ch == '_') {
                val sub: String
                val end: Int
                val closeScript = if (i + 1 < text.length && text[i + 1] == '{') {
                    matchingBrace(text, i + 1)
                } else null
                if (closeScript != null) {
                    sub = renderBody(text.substring(i + 2, closeScript))
                    end = closeScript + 1
                } else if (i + 1 < text.length && text[i + 1] != '{') {
                    sub = text[i + 1].toString()
                    end = i + 2
                } else {
                    out.append(ch); i++; continue
                }
                val converted = sub.map { scriptOf(it, ch == '^') }.joinToString("")
                out.append(converted)
                i = end
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    /** 单个字符的 Unicode 上标/下标；没对应字形时退回原字符 */
    private fun scriptOf(c: Char, superscript: Boolean): String {
        val table = if (superscript) SUPERSCRIPT else SUBSCRIPT
        return table[c]?.toString() ?: c.toString()
    }

    private val SUPERSCRIPT = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ'
    )

    private val SUBSCRIPT = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '−' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 's' to 'ₛ', 't' to 'ₜ',
        'x' to 'ₓ', 'h' to 'ₕ'
    )

    /** 希腊字母与常见运算符；按长度降序替换，避免 `\sum` 被 `\s` 抢先 */
    private val SYMBOLS: List<Pair<String, String>> = listOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
        "\\theta" to "θ", "\\iota" to "ι", "\\kappa" to "κ", "\\lambda" to "λ",
        "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ", "\\pi" to "π", "\\rho" to "ρ",
        "\\sigma" to "σ", "\\tau" to "τ", "\\upsilon" to "υ", "\\phi" to "φ",
        "\\chi" to "χ", "\\psi" to "ψ", "\\omega" to "ω",
        "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
        "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Phi" to "Φ", "\\Omega" to "Ω",
        "\\times" to "×", "\\cdot" to "·", "\\div" to "÷", "\\pm" to "±", "\\mp" to "∓",
        "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
        "\\neq" to "≠", "\\ne" to "≠", "\\approx" to "≈", "\\sim" to "∼", "\\equiv" to "≡",
        "\\infty" to "∞", "\\sum" to "∑", "\\prod" to "∏", "\\int" to "∫",
        "\\partial" to "∂", "\\nabla" to "∇", "\\propto" to "∝", "\\in" to "∈",
        "\\subset" to "⊂", "\\subseteq" to "⊆", "\\cup" to "∪", "\\cap" to "∩",
        "\\varnothing" to "∅", "\\forall" to "∀", "\\exists" to "∃", "\\neg" to "¬",
        "\\Rightarrow" to "⇒", "\\rightarrow" to "→", "\\to" to "→", "\\leftarrow" to "←",
        "\\ldots" to "…", "\\dots" to "…", "\\%" to "%"
    ).sortedByDescending { it.first.length }
}
