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

/** Chat Completions and Messages share text turns, but differ in system and image placement. */
internal fun nativeRequestBody(
    openAi: Boolean,
    model: String,
    system: String,
    turns: List<ChatMessage>,
    jpeg: ByteArray?,
): String = buildJsonObject {
    put("model", model)
    if (openAi) {
        put("store", false)
        put("max_completion_tokens", 4096)
        if (model in NativeCloudClient.OPENAI_MODELS) put("reasoning_effort", "low")
    } else {
        // Adaptive thinking shares the output budget. Keep legacy and custom model requests unchanged.
        if (model in NativeCloudClient.ANTHROPIC_MODELS) {
            put("max_tokens", 4096)
            putJsonObject("output_config") { put("effort", "low") }
        } else {
            put("max_tokens", 2048)
        }
        if (system.isNotBlank()) put("system", system)
    }
    putJsonArray("messages") {
        if (openAi && system.isNotBlank()) addJsonObject {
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
                            if (openAi) {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$encoded") }
                            } else {
                                put("type", "image")
                                putJsonObject("source") {
                                    put("type", "base64")
                                    put("media_type", "image/jpeg")
                                    put("data", encoded)
                                }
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
internal fun nativeResponseText(openAi: Boolean, raw: String): String = try {
    val response = Json.parseToJsonElement(raw).jsonObject
    require("error" !in response)
    val answer = if (openAi) {
        val choice = response.getValue("choices").jsonArray.first().jsonObject
        require(choice.string("finish_reason") == "stop")
        val message = choice.getValue("message").jsonObject
        require((message["refusal"] ?: JsonNull) == JsonNull)
        message.string("content")
    } else {
        require(response.string("stop_reason") in setOf("end_turn", "stop_sequence"))
        response.getValue("content").jsonArray.mapNotNull { part ->
            val block = part.jsonObject
            if (block.string("type") == "text") block.string("text") else null
        }.joinToString("")
    }
    answer.also { require(it.isNotBlank()) }
} catch (_: Exception) {
    // JSON decoders can include the response body in an error message or cause.
    throw SerializationException("Invalid cloud response")
}

private fun JsonObject.string(name: String): String =
    getValue(name).jsonPrimitive.also { require(it.isString) }.content
