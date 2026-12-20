package com.unischedule.review.importer

import android.content.ContentResolver
import android.net.Uri
import com.unischedule.review.model.PackFormatException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Android 层：从 content URI 读 ZIP 字节 → 解压 → 交给 [MobilePackParser] 核验。
 *
 * 职责边界：这里只做「I/O + 解压 + zip 炸弹防护」，所有格式判定与业务校验
 * 都在纯 JVM 的 [MobilePackParser] 里，因此核验逻辑能在单测里完整覆盖。
 *
 * 安全点：
 *  - 单文件解压上限 + 总量上限，防 zip 炸弹
 *  - 路径白名单在 Parser 里做（这里先按 ZipEntry.name 收集）
 *  - 拒绝嵌套 ZIP（名字以 .zip 结尾的条目）
 */
object MobilePackReader {

    /** ZIP 文件本身的上限（比解压后小，样本 133KB） */
    const val MAX_ZIP_BYTES = 16 * 1024 * 1024

    /** 单个条目解压上限 */
    private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024

    class ZipTooLargeException(message: String) : IOException(message)

    /** 从 URI 读取完整的 ZIP 字节 */
    fun readZipBytes(resolver: ContentResolver, uri: Uri): ByteArray {
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("无法打开文件")
        if (bytes.size > MAX_ZIP_BYTES) {
            throw ZipTooLargeException("ZIP 超过 ${MAX_ZIP_BYTES / 1024 / 1024} MB")
        }
        // ZIP 头 PK\x03\x04；空 ZIP 是 PK\x05\x06
        if (bytes.size < 4 || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte()) {
            throw PackFormatException("这不是 ZIP 文件（请选择 .zip 学习包）")
        }
        return bytes
    }

    /**
     * 解析 ZIP 字节流（纯 JVM 可测，不依赖 Android）。
     *
     * 这里把「解压 + 收集」独立出来，是为了端到端测试能直接吃真实
     * mobile-preview-v1.zip 的字节，验证哈希/路径/内容全链路。
     * Android 侧 [readZipBytes] 只负责从 content URI 拿到字节。
     */
    fun unzip(bytes: ByteArray): Unzipped {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry: ZipEntry?
            while (true) {
                entry = zis.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                if (name.endsWith(".zip", ignoreCase = true)) {
                    throw PackFormatException("拒绝嵌套 ZIP：$name")
                }
                if (entries.containsKey(name)) {
                    throw PackFormatException("ZIP 内文件名重复：$name")
                }
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var n: Int
                var entrySize = 0L
                while (true) {
                    n = zis.read(chunk)
                    if (n <= 0) break
                    entrySize += n
                    if (entrySize > MAX_ENTRY_BYTES || entrySize + total > MobilePackParser.MAX_UNCOMPRESSED_BYTES) {
                        throw ZipTooLargeException("解压后内容过大：$name")
                    }
                    buf.write(chunk, 0, n)
                }
                total += entrySize
                entries[name] = buf.toByteArray()
                zis.closeEntry()
            }
        }
        val manifestBytes = entries["manifest.json"]
            ?: throw PackFormatException("ZIP 里缺少 manifest.json")
        return Unzipped(
            manifestRaw = String(manifestBytes, Charsets.UTF_8).removePrefix("\uFEFF"),
            paths = entries.keys.toSet(),
            files = entries.filterKeys { it != "manifest.json" }
        )
    }

    data class Unzipped(
        val manifestRaw: String,
        val paths: Set<String>,
        /** 除 manifest.json 外的所有条目（path → bytes） */
        val files: Map<String, ByteArray>
    )

    /**
     * 一站式：读 ZIP → 解压 → 核验 manifest → 解析题目与资源。
     * @param validateQuestions 传题目解析器解析 questions.json 得到的 id→hash；
     *                          为 null 时跳过题目关联校验（先只看 manifest）
     */
    fun parse(
        unzipped: Unzipped
    ): MobilePackParser.ParsedMobilePack {
        val manifest = MobilePackParser.parseManifest(
            raw = unzipped.manifestRaw,
            actualBytes = unzipped.files,
            allPaths = unzipped.paths
        )

        val questionsBytes = unzipped.files["questions.json"]
        val questionsJson = questionsBytes?.let { String(it, Charsets.UTF_8) }

        val resourcesBytes = unzipped.files["resources.json"]
            ?: throw PackFormatException("缺少 resources.json")
        val resourcesRaw = String(resourcesBytes, Charsets.UTF_8)

        // 先解析题目 id（若有），用于校验 question_links 不指向幽灵题
        val questionIds = if (questionsJson != null) {
            val root = com.unischedule.review.json.LiteJson.asObjectOrNull(
                com.unischedule.review.json.LiteJson.parse(questionsJson)
            ) ?: throw PackFormatException("questions.json 顶层不是对象")
            val arr = com.unischedule.review.json.LiteJson.asArrayOrNull(root["questions"])
                ?: throw PackFormatException("questions.json 缺少 questions 数组")
            arr.mapNotNull { q ->
                com.unischedule.review.json.LiteJson.asObjectOrNull(q)?.let { o ->
                    com.unischedule.review.json.LiteJson.stringOrNull(o["id"])
                }
            }.toSet()
        } else emptySet()

        val resources = MobilePackParser.parseResources(resourcesRaw, questionIds)
        if (questionsJson == null) MobilePackParser.validateReadingOnly(resources)

        val assets = unzipped.files.filterKeys { it.startsWith("assets/") }

        return MobilePackParser.ParsedMobilePack(
            manifest = manifest,
            questionsJson = questionsJson,
            resources = resources,
            assets = assets
        )
    }
}
