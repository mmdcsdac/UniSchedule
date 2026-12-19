package com.unischedule.parser.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.opencsv.CSVReaderBuilder
import com.opencsv.RFC4180ParserBuilder
import java.io.InputStream
import java.io.InputStreamReader

/**
 * 按 URI 打开合适的读取器。
 *
 * 格式判定优先看**文件名后缀**，其次看 MIME 类型 ——
 * 国产网盘/微信传文件时 MIME 经常是 `application/octet-stream`，
 * 只信 MIME 会认不出 .xlsx。
 */
object TableReaders {

    private val XLSX_EXT = setOf("xlsx", "xlsm")
    private val XLS_EXT = setOf("xls")
    private val CSV_EXT = setOf("csv", "txt")

    /** 支持的文件后缀，用于 Phase 3 的文件选择器过滤 */
    val SUPPORTED_EXTENSIONS = XLSX_EXT + XLS_EXT + CSV_EXT

    fun open(context: Context, uri: Uri): TableReader {
        val name = displayName(context, uri)
        val ext = name.substringAfterLast('.', "").lowercase()

        val stream = context.contentResolver.openInputStream(uri)
            ?: throw TableReadException.Corrupted("无法打开文件，可能是权限已失效，请重新选择")

        return try {
            when (ext) {
                in XLSX_EXT -> XlsxTableReader.open(stream, isXls = false)
                in XLS_EXT -> XlsxTableReader.open(stream, isXls = true)
                in CSV_EXT -> CsvTableReader.open(stream, name)
                else -> {
                    // 后缀不认识时按 MIME 再试一次
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    when {
                        mime.contains("sheet") || mime.contains("excel") ->
                            XlsxTableReader.open(stream, isXls = mime.contains("ms-excel"))
                        mime.contains("csv") -> CsvTableReader.open(stream, name)
                        else -> throw TableReadException.UnsupportedFormat(
                            if (name.isBlank()) "未知文件" else name
                        )
                    }
                }
            }
        } catch (e: TableReadException) {
            runCatching { stream.close() }
            throw e
        } catch (e: Exception) {
            runCatching { stream.close() }
            throw TableReadException.Corrupted(e.message ?: "读取失败", e)
        }
    }

    /** 取文件显示名。SAF 给的 URI 末段常常是一串数字，必须查 ContentResolver */
    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) {
                    return c.getString(idx) ?: ""
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }
}

/**
 * CSV 读取器。
 *
 * 用 opencsv 而不是 `split(",")`：真实的 CSV 里有引号包裹的逗号
 * （如教学内容「绪论, 药物效应动力学」），手写分割一定会切错。
 *
 * 另外中文 CSV 的编码是个坑：Excel 导出默认 GBK，
 * 而 UTF-8 的 BOM 又会让第一个表头变成 `﻿周次` 导致匹配失败。
 * 这里两者都处理。
 */
class CsvTableReader private constructor(
    private val rows: List<List<String?>>,
    private val stream: InputStream,
    override val currentSheet: String
) : TableReader {

    override val sheetNames: List<String> = listOf(currentSheet)
    override fun selectSheet(name: String): Boolean = name == currentSheet
    override val rowCount: Int get() = rows.size
    override val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    override fun row(index: Int): List<String?> =
        rows.getOrElse(index) { emptyList() }

    override fun head(n: Int): List<List<String?>> = rows.take(n)

    override fun close() {
        runCatching { stream.close() }
    }

    companion object {
        fun open(stream: InputStream, name: String): CsvTableReader {
            val bytes = stream.readBytes()
            if (bytes.isEmpty()) throw TableReadException.Corrupted("文件是空的")

            val text = decode(bytes)
            val data = try {
                CSVReaderBuilder(InputStreamReader(text.byteInputStream(), Charsets.UTF_8))
                    .withCSVParser(RFC4180ParserBuilder().build())
                    .build()
                    .use { it.readAll() }
            } catch (e: Exception) {
                throw TableReadException.Corrupted("CSV 解析失败：${e.message}", e)
            }

            val rows = data.map { arr ->
                arr.map { v -> v?.trim()?.takeIf { it.isNotEmpty() } }
            }
            if (rows.isEmpty()) throw TableReadException.EmptyDocument()
            return CsvTableReader(rows, stream, name.ifBlank { "CSV" })
        }

        /**
         * 解码。顺序很重要：
         *  1. UTF-8 BOM → 按 UTF-8 解并**去掉 BOM**，否则首个表头会带上 `﻿`
         *  2. UTF-16 BOM → 按 UTF-16 解
         *  3. 无 BOM → 先试 UTF-8，解出来有替换字符（U+FFFD）就改按 GBK 解
         */
        fun decode(bytes: ByteArray): String {
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            ) {
                return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
            if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }

            val utf8 = String(bytes, Charsets.UTF_8)
            if (utf8.contains('�')) {
                // 出现替换字符，说明不是合法 UTF-8，多半是 Excel 存的 GBK
                runCatching { return String(bytes, charset("GBK")) }
            }
            return utf8
        }
    }
}
