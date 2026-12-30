package com.silverbp.android.recognition

import com.silverbp.android.core.network.MAX_CLOUD_RESPONSE_BYTES
import com.silverbp.android.core.network.readLimitedLine
import java.io.EOFException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okio.BufferedSource

/** Dispatch on blank lines, not network reads. Charge comments and CRLF to the same byte budget. */
internal suspend fun BufferedSource.readNativeStream(
    provider: RecognitionBackend,
    emit: suspend (String) -> Unit,
) {
    var remaining = MAX_CLOUD_RESPONSE_BYTES
    var event = ""
    val data = StringBuilder()
    var hasText = false
    while (true) {
        currentCoroutineContext().ensureActive()
        val eof = exhausted()
        if (!eof) {
            val (raw, consumed) = readLimitedLine(remaining, allowUnterminated = true)
            // Only the start of the stream may contain a BOM. Its bytes still count.
            val line = if (remaining == MAX_CLOUD_RESPONSE_BYTES) raw.removePrefix("\uFEFF") else raw
            remaining -= consumed
            if (line.isNotEmpty()) {
                when (line.substringBefore(':')) {
                    "event" -> event = line.substringAfter(':', "").removePrefix(" ")
                    "data" -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(line.substringAfter(':', "").removePrefix(" "))
                    }
                    // Comments, id, retry and unknown fields do not carry answer text.
                }
                continue
            }
        }

        // Also dispatch a final event without a trailing newline, including a bare [DONE].
        val chunk = decodeEvent(provider, event, data.toString().trim())
        for (text in chunk.deltas) {
            if (text.isEmpty()) continue
            if (text.isNotBlank()) hasText = true
            emit(text)
        }
        if (chunk.done) break
        // An interrupted transfer can close cleanly, even before the first answer delta.
        if (eof) throw EOFException("Incomplete chat response")
        event = ""
        data.clear()
    }
    if (!hasText) throw SerializationException("Empty chat response")
}

private class StreamChunk(val deltas: List<String> = emptyList(), val done: Boolean = false)

private fun decodeEvent(provider: RecognitionBackend, event: String, data: String): StreamChunk = try {
    require(event != "error")
    when {
        data.isEmpty() -> StreamChunk(done = provider == RecognitionBackend.Anthropic && event == "message_stop")
        data == "[DONE]" && provider != RecognitionBackend.Anthropic -> StreamChunk(done = true)
        else -> {
            val message = Json.parseToJsonElement(data).jsonObject
            require("error" !in message)
            if (provider == RecognitionBackend.Anthropic) message.anthropicChunk(event)
            else message.completionChunk()
        }
    }
} catch (_: Exception) {
    // Decoder errors can quote health data. Provider error payloads are never displayed or retried.
    throw SerializationException("Invalid chat response")
}

private fun JsonObject.anthropicChunk(event: String): StreamChunk = when (optionalString("type") ?: event) {
    "error" -> throw SerializationException("Invalid chat response")
    "message_stop" -> StreamChunk(done = true)
    "message_delta" -> {
        getValue("delta").jsonObject.optionalString("stop_reason")?.let(::requireAnthropicStop)
        StreamChunk()
    }
    "content_block_delta" -> {
        val delta = getValue("delta").jsonObject
        if (delta.string("type") == "text_delta") StreamChunk(listOf(delta.string("text"))) else StreamChunk()
    }
    else -> StreamChunk()
}

private fun JsonObject.completionChunk(): StreamChunk {
    var done = false
    val deltas = getValue("choices").jsonArray.mapNotNull {
        val choice = it.jsonObject
        choice.optionalString("finish_reason")?.let { reason ->
            require(reason == "stop")
            done = true
        }
        val delta = choice["delta"]?.jsonObject ?: return@mapNotNull null
        require((delta["refusal"] ?: JsonNull) == JsonNull)
        delta.optionalString("content")
    }
    return StreamChunk(deltas, done)
}

private fun JsonObject.optionalString(name: String): String? =
    if (this[name] == null || this[name] == JsonNull) null else string(name)
