package com.unischedule.review.importer

import com.unischedule.review.json.LiteJson
import com.unischedule.review.model.DuplicateEntry
import com.unischedule.review.model.InvalidQuestion
import com.unischedule.review.model.PackFormatException
import com.unischedule.review.model.PackMeta
import com.unischedule.review.model.ParsedPack
import com.unischedule.review.model.QuestionDraft
import com.unischedule.review.model.QuestionFingerprint
import com.unischedule.review.model.QuestionType
import java.security.MessageDigest

/**
 * 题库 JSON 解析 + 单题校验（纯函数，无 Android / 数据库依赖，可 JVM 单测）。
 *
 * ## 支持的文件形状
 *
 * ```jsonc
 * {
 *   "schema_version": 3,
 *   "pack": { "pack_id": "…", "pack_name": "…", "author": "…", "created_at": "…" },
 *   "questions": [ … ]
 * }
 * ```
 * `pack` 也可以平铺在根上（`pack_id` / `pack_name` / `author` / `created_at`）——
 * 各个 AI 输出的结构并不统一，两种都收，两边都有时以 `pack` 对象为准。
 *
 * ## 容错
 *
 * 用户从微信/QQ 转过来的文件经常带着 Markdown 代码块（```` ```json ````）或说明文字。
 * 首字符不是 `{` 时按 [extractJson] 剥一层；剥完还不是 JSON 才算格式错误。
 *
 * ## 校验（需求 1）
 *
 *  - `schema_version` 必须为 3
 *  - `type` 合法
 *  - 单选 `answer` 必须在 `options` 内
 *  - 多选 `answer` 是 `options` 子集且长度 ≥ 2
 *  - `option_explanations` 的 key 集合 == `options` 集合（知识卡除外）
 *
 * **一道题有任何一条不合格就整题不做**（不猜、不自动修正）——
 * 宁可在预览里明确告诉用户「第 7 题：answer 不在 options 内」，
 * 也不要悄悄修好一道判分注定出错的题。
 */
object QuestionPackParser {

    const val SUPPORTED_SCHEMA_VERSION = 3

    /** 课程名缺失时的兜底值（调度里按课程权重算，这种题永远拿不到课程加权） */
    const val UNKNOWN_COURSE = "未分类"

    private const val MAX_DIFFICULTY = 5

    // ==================== 入口 ====================

    fun parse(rawText: String): ParsedPack {
        val root = parseRootObject(rawText)
        checkSchemaVersion(root)

        val questionsRaw = LiteJson.asArrayOrNull(root["questions"])
            ?: throw PackFormatException("缺少 questions 数组")
        if (questionsRaw.isEmpty()) throw PackFormatException("题库里一道题都没有（questions 为空）")

        val meta = readMeta(root)
        val valid = ArrayList<QuestionDraft>(questionsRaw.size)
        val invalid = ArrayList<InvalidQuestion>()
        val duplicates = ArrayList<DuplicateEntry>()

        val seenIds = HashSet<String>()
        val seenHashes = HashSet<String>()

        questionsRaw.forEachIndexed { index, item ->
            val number = index + 1
            when (val result = validateQuestion(item, seenIds, seenHashes)) {
                is ItemResult.Ok -> valid += result.draft
                is ItemResult.Bad -> invalid += InvalidQuestion(number, result.id, result.reasons)
                is ItemResult.Duplicate -> duplicates += DuplicateEntry(number, result.id, result.reason)
            }
        }

        return ParsedPack(
            meta = meta,
            valid = valid,
            invalid = invalid,
            duplicatesInFile = duplicates,
            totalCount = questionsRaw.size
        )
    }

    /**
     * 把「首字符不是 {」的文本捞成 JSON。
     *
     * 依次尝试：
     *  1. 原样（去掉 BOM / 首尾空白）
     *  2. 第一个 ```` ``` ```` 代码块（语言标记可有可无）
     *  3. 首个 `{` 到最后一个 `}` 之间
     *
     * 三种都捞不出 `{...}` 才抛 [PackFormatException]。
     */
    fun extractJson(text: String): String {
        val cleaned = text.removePrefix("\uFEFF").trim()
        if (cleaned.startsWith("{")) return cleaned

        // 2) Markdown 代码块
        val fence = Regex("```[a-zA-Z]*\\s*\\n?([\\s\\S]*?)```").find(cleaned)
        val fenced = fence?.groupValues?.get(1)?.trim()
        if (fenced != null && fenced.startsWith("{")) return fenced

        // 3) 首尾大括号
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            val sliced = cleaned.substring(start, end + 1)
            if (sliced.contains('"')) return sliced
        }

        throw PackFormatException("文件里找不到 JSON 对象（首字符是「${cleaned.take(1)}」）")
    }

    // ==================== 根对象 ====================

    private fun parseRootObject(rawText: String): Map<String, Any?> {
        val json = extractJson(rawText)
        val parsed = try {
            LiteJson.parse(json)
        } catch (e: LiteJson.JsonException) {
            throw PackFormatException("JSON 格式错误：${e.message}")
        }
        return LiteJson.asObjectOrNull(parsed)
            ?: throw PackFormatException("顶层必须是 JSON 对象（{ … }）")
    }

    private fun checkSchemaVersion(root: Map<String, Any?>) {
        val raw = root["schema_version"] ?: root["schemaVersion"]
            ?: throw PackFormatException("缺少 schema_version（本 App 只支持 $SUPPORTED_SCHEMA_VERSION）")
        val version = when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        } ?: throw PackFormatException("schema_version 不是数字：${LiteJson.stringOrNull(raw)}")
        if (version != SUPPORTED_SCHEMA_VERSION) {
            throw PackFormatException("不支持的 schema_version：$version（本 App 只支持 $SUPPORTED_SCHEMA_VERSION）")
        }
    }

    private fun readMeta(root: Map<String, Any?>): PackMeta {
        val nested = LiteJson.asObjectOrNull(root["pack"]) ?: emptyMap()

        fun pick(vararg keys: String): String? {
            for (k in keys) {
                val v = LiteJson.stringOrNull(nested[k]) ?: LiteJson.stringOrNull(root[k])
                if (!v.isNullOrBlank()) return v.trim()
            }
            return null
        }

        val name = pick("pack_name", "packName", "name") ?: "未命名题库"
        val author = pick("author", "created_by")
        val createdAt = pick("created_at", "createdAt", "date")
        val explicitId = pick("pack_id", "packId", "id")
        val packId = explicitId ?: "pack_" + sha1("$name|${createdAt.orEmpty()}|${author.orEmpty()}").take(16)

        return PackMeta(packId = packId, packName = name, author = author, createdAt = createdAt)
    }

    // ==================== 单题 ====================

    private sealed class ItemResult {
        class Ok(val draft: QuestionDraft) : ItemResult()
        class Bad(val id: String?, val reasons: List<String>) : ItemResult()
        class Duplicate(val id: String?, val reason: String) : ItemResult()
    }

    private fun validateQuestion(
        raw: Any?,
        seenIds: MutableSet<String>,
        seenHashes: MutableSet<String>
    ): ItemResult {
        val obj = LiteJson.asObjectOrNull(raw)
            ?: return ItemResult.Bad(null, listOf("题目必须是 JSON 对象"))

        val reasons = ArrayList<String>(3)

        val explicitId = LiteJson.stringOrNull(obj["id"])?.trim()?.takeIf { it.isNotEmpty() }
        val typeRaw = LiteJson.stringOrNull(obj["type"])
        val type = QuestionType.fromWire(typeRaw)
        if (type == null) {
            reasons += if (typeRaw.isNullOrBlank()) {
                "缺少 type 字段"
            } else {
                "type 非法：$typeRaw（只支持 single_choice / multiple_choice / knowledge_card）"
            }
        }

        val stem = LiteJson.stringOrNull(obj["stem"])?.trim().orEmpty()
        if (stem.isEmpty()) reasons += "缺少题干（stem）"

        val course = LiteJson.stringOrNull(obj["course"])?.trim()
            ?.takeIf { it.isNotEmpty() } ?: UNKNOWN_COURSE

        // ---- options ----
        val optionsRaw = obj["options"]
        var options: List<String> = emptyList()
        if (optionsRaw != null) {
            val arr = LiteJson.asArrayOrNull(optionsRaw)
            if (arr == null) {
                reasons += "options 必须是字符串数组"
            } else {
                options = arr.map { LiteJson.stringOrNull(it)?.trim().orEmpty() }
                if (options.any { it.isEmpty() }) reasons += "options 里有空选项"
                if (options.distinct().size != options.size) reasons += "options 存在重复项"
            }
        }

        // ---- answer ----
        val answerRaw = obj["answer"]
        val answerList: List<String>? = when (answerRaw) {
            null -> null
            is String -> listOf(answerRaw.trim())
            else -> LiteJson.stringListOrNull(answerRaw)?.map { it.trim() }
        }

        // ---- option_explanations ----
        val explanationsRaw = obj["option_explanations"] ?: obj["optionExplanations"]
        val explanations = LinkedHashMap<String, String>()
        if (type != null && type.needsAnswer) {
            val mapObj = when (explanationsRaw) {
                null -> {
                    reasons += "缺少 option_explanations（逐项解析）"
                    null
                }
                else -> LiteJson.asObjectOrNull(explanationsRaw).also {
                    if (it == null) reasons += "option_explanations 必须是对象（选项原文 → 解析）"
                }
            }
            if (mapObj != null) {
                mapObj.forEach { (k, v) -> explanations[k.trim()] = LiteJson.stringOrNull(v).orEmpty() }
            }
        }

        // ---- 按题型细化 ----
        var content: String? = null
        val finalAnswer: List<String> = when (type) {
            null -> emptyList()

            QuestionType.SINGLE -> {
                if (options.isEmpty()) reasons += "选项为空（单选题至少要有一个选项）"
                when {
                    answerList == null -> {
                        reasons += "缺少 answer"
                        emptyList()
                    }
                    answerList.size != 1 -> {
                        reasons += "单选题 answer 必须是一项（当前 ${answerList.size} 项）"
                        emptyList()
                    }
                    answerList[0] !in options -> {
                        reasons += "answer「${answerList[0]}」不在 options 内"
                        emptyList()
                    }
                    else -> answerList
                }
            }

            QuestionType.MULTIPLE -> {
                if (options.isEmpty()) reasons += "选项为空（多选题至少要有一个选项）"
                when {
                    answerList == null -> {
                        reasons += "缺少 answer"
                        emptyList()
                    }
                    answerList.size < 2 -> {
                        reasons += "多选题 answer 至少要有 2 项（当前 ${answerList.size} 项）"
                        emptyList()
                    }
                    answerList.any { it !in options } -> {
                        val bad = answerList.filter { it !in options }
                        reasons += "answer 含不在 options 内的项：${bad.joinToString("、")}"
                        emptyList()
                    }
                    else -> options.filter { it in answerList.toSet() } // 统一按原始选项顺序
                }
            }

            QuestionType.CARD -> {
                // 知识卡：不洗牌、不判分，只展示正文 + 记忆点。
                // 正文缺失时退到题干（AI 常把正文放 stem 里），两者都空才算错。
                val body = LiteJson.stringOrNull(obj["content"])?.trim()
                content = when {
                    !body.isNullOrEmpty() -> body
                    stem.isNotEmpty() -> stem
                    else -> {
                        reasons += "知识卡缺少 content（正文）"
                        ""
                    }
                }
                emptyList()
            }
        }

        if (type != null && type.needsAnswer && options.isNotEmpty() && explanations.isNotEmpty()) {
            val optionSet = options.toSet()
            val keySet = explanations.keys
            val missing = optionSet - keySet
            val extra = keySet - optionSet
            if (missing.isNotEmpty()) {
                reasons += "option_explanations 缺少选项：${missing.joinToString("、")}"
            }
            if (extra.isNotEmpty()) {
                reasons += "option_explanations 多出选项：${extra.joinToString("、")}"
            }
        }

        if (reasons.isNotEmpty()) return ItemResult.Bad(explicitId, reasons)

        val hash = contentHash(course, stem)
        // 完整指纹：同题干但选项/答案/卡背不同的变式必须能各自入库。
        // 看板清单明确要求「先比较 type、选项、标准答案和卡片正文」。
        val fingerprint = QuestionFingerprint.compute(
            course, stem, type!!, options, finalAnswer,
            if (type == QuestionType.CARD) content else null
        )
        // ID 派生保留旧算法，保证老题 id 稳定；无 id 的变式若撞上前面的派生 id，
        // 追加指纹后缀区分，否则同题干变式会主键冲突。
        var id = explicitId ?: ("q_" + hash.take(12))
        if (explicitId == null && !seenIds.add(id)) {
            id = "q_" + fingerprint.take(12)
            seenIds.add(id)
        }

        // ---- 去重：先 id 后完整指纹（看板清单「先比较 type/选项/答案/卡背」）----
        if (explicitId != null && !seenIds.add(explicitId)) {
            return ItemResult.Duplicate(explicitId, "文件内 id 重复")
        }
        if (!seenHashes.add(fingerprint)) {
            return ItemResult.Duplicate(id, "文件内题目重复（题型/选项/答案/正文完全相同）")
        }

        val tags = LiteJson.stringListOrNull(obj["tags"])
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?: emptyList()

        val difficulty = (obj["difficulty"] as? Number)?.toInt()?.coerceIn(1, MAX_DIFFICULTY) ?: 1

        // 知识体系（都可选，老题库不受影响）
        val chapter = LiteJson.stringOrNull(obj["chapter"])
            ?.trim()?.takeIf { it.isNotEmpty() }
        // 课时序号：接受 lesson_index / lessonIndex / lesson / 课时
        val lessonRaw = obj["lesson_index"] ?: obj["lessonIndex"] ?: obj["lesson"]
        val lessonIndex = when (lessonRaw) {
            is Number -> lessonRaw.toInt()
            is String -> lessonRaw.trim().toIntOrNull()
            else -> null
        }?.takeIf { it >= 1 }

        val overallExplanation = (
            LiteJson.stringOrNull(obj["overall_explanation"])
                ?: LiteJson.stringOrNull(obj["overallExplanation"])
                ?: LiteJson.stringOrNull(obj["explanation"])
            )?.trim()?.takeIf { it.isNotEmpty() }

        // 总解析：名词解释（对象 {"词":"解释"} 或数组 [{"term":..,"definition":..}]）
        // + 系统性原理（一段文字）
        val terms = LiteJson.asObjectOrNull(obj["terms"])
            ?.mapNotNull { (key, value) ->
                val definition = when (value) {
                    is String -> value
                    else -> LiteJson.asObjectOrNull(value)?.let { entry ->
                        LiteJson.stringOrNull(entry["definition"])
                            ?: LiteJson.stringOrNull(entry["explanation"])
                            ?: LiteJson.stringOrNull(entry["desc"])
                    }
                }
                val k = key.trim()
                val v = definition?.trim()
                if (k.isEmpty() || v.isNullOrEmpty()) null else k to v
            }
            ?.toMap()
            ?: emptyMap()

        val principle = (
            LiteJson.stringOrNull(obj["principle"])
                ?: LiteJson.stringOrNull(obj["systematic_explanation"])
                ?: LiteJson.stringOrNull(obj["原理"])
            )?.trim()?.takeIf { it.isNotEmpty() }

        val draft = QuestionDraft(
            id = id,
            course = course,
            type = type!!,
            stem = stem,
            options = if (type == QuestionType.CARD) emptyList() else options,
            answer = finalAnswer,
            explanations = if (type == QuestionType.CARD) emptyMap() else explanations,
            content = content,
            tip = LiteJson.stringOrNull(obj["tip"])?.trim()?.takeIf { it.isNotEmpty() },
            tags = tags,
            difficulty = difficulty,
            contentHash = hash,
            fingerprint = fingerprint,
            chapter = chapter,
            lessonIndex = lessonIndex,
            overallExplanation = overallExplanation,
            terms = terms,
            principle = principle
        )
        return ItemResult.Ok(draft)
    }

    // ==================== 工具 ====================

    /** sha1(course + NUL + stem) —— 与「题干 + 课程」的哈希一致 */
    fun contentHash(course: String, stem: String): String {
        val raw = course.trim() + "\u0000" + stem.trim()
        return sha1(raw)
    }

    private fun sha1(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
