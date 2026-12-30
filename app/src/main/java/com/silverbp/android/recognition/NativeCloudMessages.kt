package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal class NativeChatTurns(messages: List<ChatMessage>) {
    val system = messages.filter { it.role == ChatMessage.Role.System }.joinToString("\n\n") { it.text }

    // A trimmed history may start with a synthetic assistant marker. Claude needs a user first.
    val turns = messages.filter { it.role != ChatMessage.Role.System }.dropWhile { it.role != ChatMessage.Role.User }

    init {
        require(turns.lastOrNull()?.role == ChatMessage.Role.User)
    }
}

/** Chat Completions and Messages share text turns, but differ in options, system and image placement. */
internal fun nativeRequestBody(
    provider: RecognitionBackend,
    model: String,
    system: String,
    turns: List<ChatMessage>,
    jpeg: ByteArray?,
    effort: ReasoningEffort = ReasoningEffort.Low,
    stream: Boolean = false,
): String = buildJsonObject {
    put("model", model)
    if (stream) put("stream", true)
    when (provider) {
        RecognitionBackend.OpenAI -> {
            put("store", false)
            if (supportsReasoning(provider, model)) {
                put("max_completion_tokens", effort.tokenLimit)
                put("reasoning_effort", effort.wireValue)
            } else {
                put("max_completion_tokens", 4096)
            }
        }
        RecognitionBackend.Anthropic -> {
            // Adaptive thinking shares the output budget. Keep legacy and custom model requests unchanged.
            if (supportsReasoning(provider, model)) {
                put("max_tokens", effort.tokenLimit)
                putJsonObject("output_config") { put("effort", effort.wireValue) }
            } else {
                put("max_tokens", 2048)
            }
            if (system.isNotBlank()) put("system", system)
        }
        RecognitionBackend.XAI -> {
            require(model == XaiConfig.TEXT_MODEL && jpeg == null && turns.none { it.imagePath != null })
            put("max_completion_tokens", 4096)
        }
        else -> error("Unsupported cloud provider")
    }
    putJsonArray("messages") {
        if (provider != RecognitionBackend.Anthropic && system.isNotBlank()) addJsonObject {
            put("role", "system")
            put("content", system)
        }
        turns.forEachIndexed { index, turn ->
            val image = jpeg.takeIf { index == turns.lastIndex }
            require(turn.text.isNotBlank() || image != null)
            addJsonObject {
                put("role", turn.role.raw)
                if (image == null) {
                    put("content", turn.text)
                } else {
                    val encoded = Base64.getEncoder().encodeToString(image)
                    putJsonArray("content") {
                        addJsonObject {
                            when (provider) {
                                RecognitionBackend.OpenAI -> {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$encoded") }
                                }
                                RecognitionBackend.Anthropic -> {
                                    put("type", "image")
                                    putJsonObject("source") {
                                        put("type", "base64")
                                        put("media_type", "image/jpeg")
                                        put("data", encoded)
                                    }
                                }
                                else -> error("Unsupported image provider")
                            }
                        }
                        if (turn.text.isNotBlank()) addJsonObject {
                            put("type", "text")
                            put("text", turn.text)
                        }
                    }
                }
            }
        }
    }
}.toString()

/** Reject refusals, truncated turns and non-text answers before the feature-specific validators. */
internal fun nativeResponseText(provider: RecognitionBackend, raw: String): String = try {
    val response = Json.parseToJsonElement(raw).jsonObject
    require("error" !in response)
    val answer = when (provider) {
        RecognitionBackend.OpenAI, RecognitionBackend.XAI -> {
            val choice = response.getValue("choices").jsonArray.first().jsonObject
            require(choice.string("finish_reason") == "stop")
            val message = choice.getValue("message").jsonObject
            require((message["refusal"] ?: JsonNull) == JsonNull)
            message.string("content")
        }
        RecognitionBackend.Anthropic -> {
            requireAnthropicStop(response.string("stop_reason"))
            response.getValue("content").jsonArray.mapNotNull { part ->
                val block = part.jsonObject
                if (block.string("type") == "text") block.string("text") else null
            }.joinToString("")
        }
        else -> error("Unsupported cloud provider")
    }
    answer.also { require(it.isNotBlank()) }
} catch (_: Exception) {
    // JSON decoders can include the response body in an error message or cause.
    throw SerializationException("Invalid cloud response")
}

internal fun requireAnthropicStop(reason: String) {
    require(reason == "end_turn" || reason == "stop_sequence")
}

internal fun JsonObject.string(name: String): String =
    getValue(name).jsonPrimitive.also { require(it.isString) }.content
