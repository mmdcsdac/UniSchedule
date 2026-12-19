package com.unischedule.parser.io

import java.io.Closeable

/**
 * 表格读取抽象 —— 让解析器完全不关心底层是 .xlsx 还是 .csv。
 *
 * 所有实现都要把单元格统一成 `String?`（null = 空单元格），
 * 数字日期（Excel 序列号）在这一层就转成可读文本，避免上层到处判断。
 */
interface TableReader : Closeable {

    /** 工作表名列表。CSV 只有一个，名字固定为文件名 */
    val sheetNames: List<String>

    /** 当前选中的工作表名 */
    val currentSheet: String

    /** 切换到指定工作表。名字不存在则返回 false */
    fun selectSheet(name: String): Boolean

    /** 当前工作表的行数 */
    val rowCount: Int

    /** 当前工作表的列数 */
    val columnCount: Int

    /**
     * 取第 [index] 行（0-based）的全部单元格。
     * 越界返回空列表，不抛异常——解析过程中大量探测性读取，抛异常会让代码很难看。
     */
    fun row(index: Int): List<String?>

    /** 取某行某列，越界或空返回 null */
    fun cell(rowIndex: Int, colIndex: Int): String? =
        row(rowIndex).getOrNull(colIndex)?.takeIf { it.isNotBlank() }

    /**
     * 前 [n] 行的快照，用于表头探测。
     * 默认实现直接循环取行；XLSX 实现可覆盖以避免重复解析。
     */
    fun head(n: Int): List<List<String?>> = (0 until minOf(n, rowCount)).map { row(it) }
}

/**
 * 读取过程中出现的、需要展示给用户的错误。
 * 用受检异常风格的密封类，避免上层 catch 一大坨 Exception。
 */
sealed class TableReadException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

    /** 文件格式不认识 */
    class UnsupportedFormat(detail: String) :
        TableReadException("不支持的文件格式：$detail")

    /** 文件损坏或加密 */
    class Corrupted(detail: String, cause: Throwable? = null) :
        TableReadException("文件无法读取，可能已损坏或加密：$detail", cause)

    /** 文件里没有任何工作表 */
    class EmptyDocument : TableReadException("文件里没有找到任何工作表")
}
