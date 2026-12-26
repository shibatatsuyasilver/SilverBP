package com.silverbp.android.exchange

import java.io.IOException
import java.io.InputStream

class CsvFileTooLargeException : IOException()

/**
 * Tokenize before mapping, so users can change the column assignments and retry
 * without reading the document again. An empty list marks a malformed record.
 * Row numbers are logical spreadsheet rows (a quoted line break stays in its cell).
 */
class CsvTable internal constructor(
    val headers: List<String>,
    internal val rows: List<List<String>>,
    internal val hasBom: Boolean,
)

private const val MAX_BYTES = 8 * 1024 * 1024
private const val MAX_ROWS = 50_000
private const val MAX_COLUMNS = 256
private const val MAX_CELLS = 1_000_000

/** Bound both bytes and allocations (a small file of commas can create millions of cells). */
internal fun readCsvTable(input: InputStream): CsvTable {
    val bytes = input.readNBytes(MAX_BYTES + 1)
    if (bytes.size > MAX_BYTES) throw CsvFileTooLargeException()
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    val rows = mutableListOf<List<String>>()
    var headers: List<String>? = null
    var cells = mutableListOf<String>()
    val cell = StringBuilder()
    var cellCount = 0
    var malformed = false
    var quoted = false
    var inQuotes = false

    fun finishCell() {
        if (cells.size >= MAX_COLUMNS || ++cellCount > MAX_CELLS) throw CsvFileTooLargeException()
        cells.add(cell.toString())
        cell.clear()
        quoted = false
    }

    fun finishRow() {
        finishCell()
        if (headers == null) {
            if (malformed || inQuotes || cells.all { it.isBlank() } || cells.any { '\u0000' in it }) throw IOException()
            headers = cells
        } else {
            if (rows.size >= MAX_ROWS) throw CsvFileTooLargeException()
            rows.add(if (malformed || inQuotes) emptyList() else cells)
        }
        cells = mutableListOf()
        malformed = false
    }

    val hasBom = text.startsWith('\uFEFF')
    var index = if (hasBom) 1 else 0
    while (index < text.length) {
        val char = text[index++]
        when {
            inQuotes && char == '"' -> {
                if (text.getOrNull(index) == '"') {
                    cell.append('"')
                    index++
                } else {
                    inQuotes = false
                }
            }
            inQuotes -> cell.append(char)
            char == ',' -> finishCell()
            char == '\r' || char == '\n' -> {
                if (char == '\r' && text.getOrNull(index) == '\n') index++
                finishRow()
            }
            char == '"' && cell.isEmpty() && !quoted -> {
                quoted = true
                inQuotes = true
            }
            else -> {
                if (quoted || char == '"') malformed = true
                cell.append(char)
            }
        }
        if (headers == null && cell.length > 512) throw CsvFileTooLargeException()
    }
    if (quoted || cells.isNotEmpty() || cell.isNotEmpty()) finishRow()
    return CsvTable(headers ?: throw IOException(), rows, hasBom)
}
