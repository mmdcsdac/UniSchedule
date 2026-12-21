package com.unischedule.review.model

import com.unischedule.review.json.LiteJson

/**
 * 学习资料「怎么显示」的纯逻辑——不碰 Android UI，直接在 JVM 上测。
 *
 * 资料条目自带 kind（类型）、outline（课件目录）、related_ids（回看关联）、
 * recall（先问后展开）、answer_md（核对答案）、english（双语词条）等字段。
 * 之前整页只显示「标题 + 正文 + 一张图」，这些字段全被吞了。
 */
object ResourcePresentation {

    enum class Kind {
        /** 课件：按目录分组、上一页/下一页 */
        LECTURE,
        /** 双语词条：标题补英文，但标题里已有英文就不重复 */
        TERM,
        /** 速记 / 考点：用 related_ids 回看原页 */
        LINKED,
        /** 自查 / 教材预习：recall 先问后展开、answer_md 核对展开 */
        RECALL,
        /** 只读正文 / 多图摘录 / 未知类型 */
        READ_ONLY
    }

    fun kindOf(raw: String?): Kind = when (raw) {
        "lecture" -> Kind.LECTURE
        "term" -> Kind.TERM
        "memory", "exam_focus" -> Kind.LINKED
        "textbook", "preview", "selftest" -> Kind.RECALL
        else -> Kind.READ_ONLY
    }

    /** 课件目录（JSON 字符串数组），非法内容按空目录处理 */
    fun outline(json: String?): List<String> = LiteJson.decodeListOrEmpty(json)

    data class Recall(val question: String, val answer: String)

    /**
     * 解析 recall[].q/a。看板导出的格式是对象数组，字段可能大小写不一，
     * 缺答案的条目也保留（用户点了只显示空答案，好过静默吞掉题目）。
     */
    fun recall(json: String?): List<Recall> {
        if (json.isNullOrBlank()) return emptyList()
        val arr = runCatching { LiteJson.asArrayOrNull(LiteJson.parse(json)) }.getOrNull()
            ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = LiteJson.asObjectOrNull(item) ?: return@mapNotNull null
            val q = LiteJson.stringOrNull(obj["q"] ?: obj["question"]).orEmpty()
            val a = LiteJson.stringOrNull(obj["a"] ?: obj["answer"]).orEmpty()
            if (q.isBlank() && a.isBlank()) null else Recall(q, a)
        }
    }

    /** 标题已含英文时不重复拼接；忽略大小写与全半角空格差异 */
    fun displayTitle(title: String, english: String?): String {
        if (english.isNullOrBlank()) return title
        val normalized = title.replace(" ", "")
        if (normalized.contains(english.trim().replace(" ", ""), ignoreCase = true)) return title
        return if (title.isBlank()) english.trim() else "$title · ${english.trim()}"
    }

    /**
     * 课件翻页：同一 sourceLabel 视为同一套课件，按页码升序。
     * 返回 (上一页 id, 下一页 id)，没有则 null。章节序号不等于课时，这里只认页码。
     */
    fun pageNeighbors(
        currentId: String,
        currentSourceLabel: String,
        pages: List<Page>
    ): Pair<String?, String?> {
        val sameDeck = pages
            .filter { it.sourceLabel == currentSourceLabel && it.page != null }
            .sortedBy { it.page }
        val index = sameDeck.indexOfFirst { it.id == currentId }
        if (index < 0) return null to null
        val prev = if (index > 0) sameDeck[index - 1].id else null
        val next = if (index < sameDeck.size - 1) sameDeck[index + 1].id else null
        return prev to next
    }

    data class Page(val id: String, val sourceLabel: String, val page: Int?)

    /**
     * 按原图尺寸与目标显示宽高算采样倍率。先读 inJustDecodeBounds（只解析头，不占内存），
     * 再按 2 的幂降采样，避免详情页直接解码大图导致 OOM。
     */
    fun sampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || reqW <= 0 || reqH <= 0) return 1
        var size = 1
        while (srcW / size >= reqW * 2 && srcH / size >= reqH * 2) size *= 2
        return size.coerceAtLeast(1)
    }
}
