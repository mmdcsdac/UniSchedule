package com.unischedule.review.importer

import com.unischedule.review.json.LiteJson
import com.unischedule.review.model.PackFormatException
import java.security.MessageDigest

/**
 * Study Agent 完整学习包（mobile-preview-v1.zip）的**纯 JVM 解析与安全核验**。
 *
 * 不碰 Android / ZIP / Room —— 这里只吃「已经从 ZIP 里按路径读出的字节」，
 * 于是全部逻辑都能在 JVM 单测里跑（解压在 Android 层做，见 MobilePackReader）。
 *
 * 核验项（README 第 6 节第 6 条「先核验再写入」）：
 *  - manifest.format == study-agent-mobile、format_version == 1、revision 正整数
 *  - files[] 的 path 必须在白名单内：questions.json / resources.json / assets/slide-N.png
 *  - 拒绝绝对路径、路径穿越（..）、重复文件名、意外嵌套目录
 *  - 每个文件的 bytes 与 sha256 必须与实测一致（发现传输损坏）
 *  - resources.json 必须有；questions.json 可省（纯阅读包，此时 question_links 必须为空）
 *  - resources 的 item.id 唯一、related_ids 与 resource_ids 不得悬空
 *
 * 校验和只用于发现损坏，**不表示作者身份**——不做签名校验。
 */
object MobilePackParser {

    const val FORMAT = "study-agent-mobile"
    const val FORMAT_VERSION = 1

    /** 单包解压后总量上限：样本 171KB，给 20 倍余量，防 zip 炸弹 */
    const val MAX_UNCOMPRESSED_BYTES = 32 * 1024 * 1024

    /** 允许的最大修订号，防止恶意超大整数 */
    private const val MAX_REVISION = 1_000_000

    data class ManifestFile(
        val path: String,
        val bytes: Int,
        val sha256: String
    )

    data class Manifest(
        val packId: String,
        val revision: Int,
        val files: List<ManifestFile>
    )

    /** 一条阅读资源（对应 resources.json 的 items[]） */
    data class ResourceDraft(
        val id: String,
        val kind: String,
        val course: String,
        val chapter: String,
        val title: String,
        val bodyMd: String,
        val sourceLabel: String,
        val page: Int?,
        val asset: String?,
        val outline: List<String>,
        val relatedIds: List<String>,
        val english: String?,
        val answerMd: String?,
        val recall: List<RecallItem>
    ) {
        data class RecallItem(val question: String, val answer: String)
    }

    /** 题目 ↔ 资源关联（对应 question_links[]） */
    data class QuestionLinkDraft(
        val questionId: String,
        val chapter: String,
        val resourceIds: List<String>,
        val origin: String,
        val answerSource: String,
        val originalType: String,
        val sourceLabel: String,
        val originalAnswer: String?
    )

    data class Resources(
        val items: List<ResourceDraft>,
        val questionLinks: List<QuestionLinkDraft>
    )

    /** 校验通过的完整包：原始字节留给上层交给原解析器 / 写库 */
    data class ParsedMobilePack(
        val manifest: Manifest,
        val questionsJson: String?,
        val resources: Resources,
        /** path → 原始字节（只有 assets/ 下的图片） */
        val assets: Map<String, ByteArray>
    )

    // ==================== manifest ====================

    /**
     * @param raw Manifest 的 UTF-8 文本
     * @param actualBytes 包内每个文件的实际字节（path → bytes），用于核对 bytes/sha256
     * @param allPaths ZIP 里实际存在的所有条目名（含 manifest.json）
     */
    fun parseManifest(
        raw: String,
        actualBytes: Map<String, ByteArray>,
        allPaths: Set<String>
    ): Manifest {
        val obj = LiteJson.asObjectOrNull(LiteJson.parse(raw))
            ?: throw PackFormatException("manifest.json 顶层必须是对象")

        val format = LiteJson.stringOrNull(obj["format"])
        if (format != FORMAT) {
            throw PackFormatException("不是学习包：format=${format ?: "缺失"}（应为 $FORMAT）")
        }
        val version = (obj["format_version"] as? Number)?.toInt()
        if (version != FORMAT_VERSION) {
            throw PackFormatException(
                "不支持的包格式版本：$version（本端只支持 $FORMAT_VERSION）"
            )
        }
        val packId = LiteJson.stringOrNull(obj["pack_id"])?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw PackFormatException("manifest 缺少 pack_id")
        val revision = (obj["revision"] as? Number)?.toInt()
            ?: throw PackFormatException("manifest 缺少 revision")
        if (revision < 1 || revision > MAX_REVISION) {
            throw PackFormatException("revision 必须是 1..$MAX_REVISION 的正整数（当前 $revision）")
        }

        val filesRaw = LiteJson.asArrayOrNull(obj["files"])
            ?: throw PackFormatException("manifest 缺少 files 数组")
        if (filesRaw.isEmpty()) throw PackFormatException("manifest.files 为空")

        val files = ArrayList<ManifestFile>(filesRaw.size)
        val seen = HashSet<String>()
        var totalBytes = 0L
        for (entry in filesRaw) {
            val f = LiteJson.asObjectOrNull(entry)
                ?: throw PackFormatException("files[] 元素必须是对象")
            val path = LiteJson.stringOrNull(f["path"])?.trim()
                ?: throw PackFormatException("files[] 缺少 path")
            validatePath(path)

            if (!seen.add(path)) throw PackFormatException("files[] 路径重复：$path")
            val declaredBytes = (f["bytes"] as? Number)?.toLong()
                ?: throw PackFormatException("$path 缺少 bytes")
            if (declaredBytes < 0) throw PackFormatException("$path 的 bytes 为负")
            totalBytes += declaredBytes
            if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                throw PackFormatException("解压后总量超过 ${MAX_UNCOMPRESSED_BYTES / 1024 / 1024} MB")
            }

            val sha = LiteJson.stringOrNull(f["sha256"])?.trim()?.lowercase()
                ?: throw PackFormatException("$path 缺少 sha256")
            if (!Regex("[0-9a-f]{64}").matches(sha)) {
                throw PackFormatException("$path 的 sha256 不是 64 位小写十六进制")
            }

            val actual = actualBytes[path]
                ?: throw PackFormatException("ZIP 里缺少清单声明的文件：$path")
            if (actual.size.toLong() != declaredBytes) {
                throw PackFormatException("$path 字节数不符：清单 $declaredBytes，实际 ${actual.size}")
            }
            val actualSha = sha256(actual)
            if (actualSha != sha) {
                throw PackFormatException("$path 校验和不符：清单 $sha，实际 $actualSha（文件可能已损坏）")
            }

            files += ManifestFile(path, declaredBytes.toInt(), sha)
        }

        // 清单不列自己；ZIP 里除了清单列出的文件，不应有额外条目
        if (allPaths != (seen + "manifest.json")) {
            val extra = allPaths - seen - "manifest.json"
            val missing = seen - allPaths
            throw PackFormatException(
                "ZIP 条目与清单不一致：多出=${extra.sorted()}，缺少=${missing.sorted()}"
            )
        }
        if (!seen.contains("resources.json")) {
            throw PackFormatException("学习包缺少 resources.json")
        }

        return Manifest(packId, revision, files)
    }

    /** 路径白名单 + 穿越防护。只收 questions.json / resources.json / assets/slide-N.png */
    private fun validatePath(path: String) {
        if (path.startsWith("/") || path.startsWith("\\") || path.contains(":")) {
            throw PackFormatException("拒绝绝对路径：$path")
        }
        if (path.split('/', '\\').any { it == ".." || it == "." }) {
            throw PackFormatException("拒绝路径穿越：$path")
        }
        val legal = path == "questions.json" || path == "resources.json" ||
            Regex("assets/slide-[1-9][0-9]*\\.png").matches(path)
        if (!legal) throw PackFormatException("非法包内路径：$path")
    }

    // ==================== resources.json ====================

    fun parseResources(raw: String, questionIds: Set<String>): Resources {
        val root = LiteJson.asObjectOrNull(LiteJson.parse(raw))
            ?: throw PackFormatException("resources.json 顶层必须是对象")
        val itemsRaw = LiteJson.asArrayOrNull(root["items"])
            ?: throw PackFormatException("resources.json 缺少 items 数组")

        val items = ArrayList<ResourceDraft>(itemsRaw.size)
        val ids = HashSet<String>()
        for ((index, entry) in itemsRaw.withIndex()) {
            val obj = LiteJson.asObjectOrNull(entry)
                ?: throw PackFormatException("items[$index] 必须是对象")
            fun str(key: String, default: String = ""): String =
                LiteJson.stringOrNull(obj[key])?.trim()?.takeIf { it.isNotEmpty() } ?: default

            val id = str("id")
            if (id.isEmpty()) throw PackFormatException("items[$index] 缺少 id")
            if (!ids.add(id)) throw PackFormatException("阅读资源 id 重复：$id")

            val body = str("body_md")
            if (body.isEmpty()) throw PackFormatException("资源 $id 缺少 body_md")

            val related = LiteJson.stringListOrNull(obj["related_ids"])?.map { it.trim() }
                ?.filter { it.isNotEmpty() } ?: emptyList()

            val page = (obj["page"] as? Number)?.toInt()?.takeIf { it >= 1 }
            val asset = str("asset").takeIf { it.isNotEmpty() }

            val outline = LiteJson.stringListOrNull(obj["outline"])?.map { it.trim() }
                ?.filter { it.isNotEmpty() } ?: emptyList()

            val recallRaw = LiteJson.asArrayOrNull(obj["recall"]) ?: emptyList()
            val recall = recallRaw.mapNotNull { r ->
                val ro = LiteJson.asObjectOrNull(r) ?: return@mapNotNull null
                val q = LiteJson.stringOrNull(ro["q"])?.trim()
                val a = LiteJson.stringOrNull(ro["a"])?.trim()
                if (q.isNullOrEmpty() || a == null) null else ResourceDraft.RecallItem(q, a)
            }

            items += ResourceDraft(
                id = id,
                kind = str("kind", "unknown"),
                course = str("course", "未分类"),
                // 未归章统一落「待归章」，不留空字符串
                chapter = str("chapter", "待归章"),
                title = str("title", id),
                bodyMd = body,
                sourceLabel = str("source_label"),
                page = page,
                asset = asset,
                outline = outline,
                relatedIds = related,
                english = str("english").takeIf { it.isNotEmpty() },
                answerMd = str("answer_md").takeIf { it.isNotEmpty() },
                recall = recall
            )
        }

        // related_ids 不得悬空（允许相互引用，但目标必须在本包内）
        for (item in items) {
            val dangling = item.relatedIds.filter { it !in ids }
            if (dangling.isNotEmpty()) {
                throw PackFormatException("资源 ${item.id} 的 related_ids 指向不存在的条目：$dangling")
            }
        }

        val linksRaw = LiteJson.asArrayOrNull(root["question_links"]) ?: emptyList()
        val links = ArrayList<QuestionLinkDraft>(linksRaw.size)
        val seenQuestions = HashSet<String>()
        for ((index, entry) in linksRaw.withIndex()) {
            val obj = LiteJson.asObjectOrNull(entry)
                ?: throw PackFormatException("question_links[$index] 必须是对象")
            val questionId = LiteJson.stringOrNull(obj["question_id"])?.trim()
                ?: throw PackFormatException("question_links[$index] 缺少 question_id")
            if (!seenQuestions.add(questionId)) {
                throw PackFormatException("question_links 里题目重复：$questionId")
            }
            if (questionId !in questionIds) {
                throw PackFormatException("question_links 指向不存在的题目：$questionId")
            }
            val resourceIds = LiteJson.stringListOrNull(obj["resource_ids"])
                ?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
            val dangling = resourceIds.filter { it !in ids }
            if (dangling.isNotEmpty()) {
                throw PackFormatException("题目 $questionId 的 resource_ids 指向不存在的资源：$dangling")
            }
            links += QuestionLinkDraft(
                questionId = questionId,
                chapter = LiteJson.stringOrNull(obj["chapter"])?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "待归章",
                resourceIds = resourceIds,
                origin = LiteJson.stringOrNull(obj["origin"])?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "original",
                answerSource = LiteJson.stringOrNull(obj["answer_source"])?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: "none",
                originalType = LiteJson.stringOrNull(obj["original_type"])?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: "unknown",
                sourceLabel = LiteJson.stringOrNull(obj["source_label"])?.trim() ?: "",
                originalAnswer = LiteJson.stringOrNull(obj["original_answer"])?.trim()
                    ?.takeIf { it.isNotEmpty() }
            )
        }

        return Resources(items, links)
    }

    /** 纯阅读包（无 questions.json）要求 question_links 为空 */
    fun validateReadingOnly(resources: Resources) {
        if (resources.questionLinks.isNotEmpty()) {
            throw PackFormatException("纯阅读包不含 questions.json，但 question_links 非空")
        }
    }

    // ==================== 工具 ====================

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
