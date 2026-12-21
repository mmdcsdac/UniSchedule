package com.unischedule.review.model

/**
 * 知识卡的两种作答形态。
 *
 * 用户要求：
 * - 计算类应用题 / 填空计算题：先藏答案，点「验证答案」后把正文当**解析**展开，
 *   再用「算对了 / 算错了」自评。
 * - 记忆类（定义、名词解释）：题干改成**填空**，点「验证答案」后给出**完整原文**，
 *   再用「记住了 / 还不熟」自评。
 *
 * 放在 model 层而不是 Adapter 里，是为了让分类规则能用纯 JVM 单测锁住。
 */
enum class CardKind {
    /** 计算类：题干自带 ____，正文是答案 + 推导 */
    CALC,

    /** 记忆类：题干是名词/定义，正文是完整原文 */
    MEMORY
}

/**
 * 一张知识卡在「验证前 / 验证后」分别显示什么。
 *
 * @param kind 卡片形态，决定自评按钮的文案
 * @param prompt 验证前展示的题干（记忆类会被改写成填空）
 * @param answer 验证后展示的完整正文（计算类作为解析，记忆类作为原文）
 */
data class CardPresentation(
    val kind: CardKind,
    val prompt: String,
    val answer: String
)

object CardPresenter {

    /** 命中其中任一个 tag 就判定为计算类；顺序无关 */
    private val CALC_TAG_MARKERS = listOf("计算", "填空", "应用")

    /** 题干里出现这些横线符号也算填空计算题（tag 缺失时的兜底） */
    private val BLANK_MARKERS = listOf("____", "＿＿", "___", "＿＿")

    fun build(stem: String, content: String?, tags: List<String>): CardPresentation {
        val kind = classify(stem, tags)
        val body = content?.takeIf { it.isNotBlank() }
        if (body == null) {
            // 没有正文就没法挖空；题干原样既是提示也是答案，别弄出一张全下划线卡
            return CardPresentation(kind, stem, stem)
        }
        return if (kind == CardKind.CALC) {
            CardPresentation(kind, stem, body)
        } else {
            CardPresentation(kind, buildMemoryPrompt(stem, body), body)
        }
    }

    /**
     * 分类规则（先 tag 后题干）：
     * 1. tag 含 计算 / 填空 / 应用 → 计算类
     * 2. 题干含 ____ → 计算类（AI 生成的题常漏 tag）
     * 3. 其余（名词解释、重点名词、简答题、论述题、笔记……）→ 记忆类
     */
    fun classify(stem: String, tags: List<String>): CardKind {
        if (tags.any { tag -> CALC_TAG_MARKERS.any { tag.contains(it) } }) {
            return CardKind.CALC
        }
        if (BLANK_MARKERS.any { stem.contains(it) }) return CardKind.CALC
        return CardKind.MEMORY
    }

    /** 正文里「出处 / 来源」之后是引用信息，不是定义，不能挖空也不能提前展示 */
    private val SOURCE_MARKERS = listOf("出处", "来源")

    /** 题干括号里的英文术语（「首项（first term）」→ first term），正文出现时优先挖它 */
    private val PAREN_TERM = Regex("[（(]([^）)]{2,40})[）)]")

    /**
     * 定义句主语（「等差数列是……」「公差指……」）。题干问的是「什么是 X」时，
     * X 不在题干名词位上，这时挖正文里的定义主语，比挂一条空下划线有用得多。
     */
    private val DEFINITION_SUBJECT = Regex(
        """^\s*([\u4e00-\u9fa5A-Za-z0-9 ]{2,24}?)(?:是指|是|指|称为|叫做|就是|系指)"""
    )

    /**
     * 记忆类改写为填空：把名词在**定义正文**里首次出现的位置挖成 ____。
     *
     * 名词来自题干括号前的部分（「公差（common difference）」→「公差」）。
     * 只在「出处」之前的部分挖 —— 真机上发现过把出处里的章节名挖空、
     * 导致整段定义在验证前就泄露的情况，那是剧透不是填空。
     *
     * 定义里找不到这个名词（例如题干本身就是一句提问），就在题干后挂一条下划线 ——
     * 用户要回忆的是整段定义，得让他看见一个真正的填空位，而不是干巴巴一个名词。
     */
    private fun buildMemoryPrompt(stem: String, content: String): String {
        val definitionEnd = SOURCE_MARKERS.mapNotNull { content.indexOf(it).takeIf { i -> i >= 0 } }
            .minOrNull() ?: content.length
        val definition = content.substring(0, definitionEnd).trim()

        // 候选关键记忆点按优先级：题干中文名词 → 括号里英文术语 → 定义句主语。
        // 这是本地规则，不是语义理解；真正按知识点挑词要看板在导出时给 key_term。
        val candidates = LinkedHashMap<String, Int>()
        stem.substringBefore('（').substringBefore('(').trim()
            .takeIf { it.length in 2..24 }?.let { candidates[it] = 0 }
        PAREN_TERM.find(stem)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.length in 2..40 }?.let { candidates[it] = 1 }
        for (term in candidates.keys) {
            val at = definition.indexOf(term, ignoreCase = true)
            if (at >= 0) {
                return definition.substring(0, at) + "____" + definition.substring(at + term.length)
            }
        }

        val subject = DEFINITION_SUBJECT.find(definition)?.groupValues?.get(1)?.trim()
        if (!subject.isNullOrBlank()) {
            val at = definition.indexOf(subject)
            if (at >= 0) {
                return definition.substring(0, at) + "____" + definition.substring(at + subject.length)
            }
        }

        // 题干已经是带横线的提问（如「解释为 ____」）就不再重复加
        if (BLANK_MARKERS.any { stem.contains(it) }) return stem
        return "$stem：____"
    }
}
