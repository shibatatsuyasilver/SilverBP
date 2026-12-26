package com.silverbp.android.chat

/** Derive the title on-device. An AI-generated answer may quote private records. */
object ChatTitleGenerator {
    private const val MAX_CODE_POINTS = 20
    private val decoration = setOf(
        '"', '\'', '“', '”', '「', '」', '『', '』', '`', '*', '#', '。', '!', '?', '！', '？', '.',
    )

    fun generate(firstMessage: String): String? {
        val line = firstMessage.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val text = line.filterNot { it in decoration }.trim().ifBlank { return null }
        val length = text.codePointCount(0, text.length).coerceAtMost(MAX_CODE_POINTS)
        return text.substring(0, text.offsetByCodePoints(0, length))
    }
}
