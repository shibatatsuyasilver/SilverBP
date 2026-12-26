package com.silverbp.android.training.ai

import com.silverbp.android.training.TrainingIntent
import com.silverbp.android.training.TrainingIntentParser
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class TrainingResponse(
    val headline: String,
    val summary: String,
    val explanation: String,
    val referencedInsightIds: List<String>,
    val suggestedAlternativeId: String?,
)

internal object TrainingResponseValidator {
    const val MAX_CHARS = 4096
    private val json = Json { encodeDefaults = true }

    /** Both schemas are flat objects with scalar values and flat arrays. Reject duplicate
     * keys (normally last wins), excessive nesting, coercions such as "20" and extra fields. */
    private inline fun <reified T> decode(raw: String): T? {
        if (raw.length !in 2..MAX_CHARS) return null
        var quoted = false
        var escaped = false
        var fields = 0
        var depth = 0
        for (ch in raw) {
            when {
                escaped -> escaped = false
                quoted && ch == '\\' -> escaped = true
                ch == '"' -> quoted = !quoted
                quoted -> if (ch.code < 32) return null
                ch == ':' -> fields++
                ch == '{' || ch == '[' -> if (++depth > 2) return null
                ch == '}' || ch == ']' -> depth--
            }
        }
        return try {
            val tree = json.parseToJsonElement(raw).jsonObject
            if (fields != tree.size) return null
            json.decodeFromJsonElement<T>(tree).takeIf { json.encodeToJsonElement(it) == tree }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun validate(
        raw: String,
        context: TrainingAnalysisContext,
        phrases: TrainingPhrases,
        short: Boolean = false,
    ): TrainingResponse? {
        if (context.trainingState == "hold") return null
        val response = decode<TrainingResponse>(raw) ?: return null
        val ids = response.referencedInsightIds
        if (ids.distinct().size != ids.size || ids.size > (if (short) 1 else 3) ||
            ids.any { id -> context.verifiedInsights.none { it.id == id } }
        ) return null
        val choice = response.suggestedAlternativeId
        if (choice != null && context.alternatives.none { it.id == choice }) return null
        if (response.headline !in phrases.headlines) return null
        fun supported(value: String, allowed: List<String>) = value in allowed || !short && allowed.any { first ->
            value.startsWith(first) && value.removePrefix(first).trimStart().let { it != first && it in allowed }
        }
        if (!supported(response.summary, phrases.summaries)) return null
        val reason = choice?.let { phrases.alternativeReasons[it] }
        if (!supported(response.explanation, phrases.explanations + listOfNotNull(reason))) return null
        if (reason != null && !response.explanation.contains(reason)) return null
        return response
    }

    fun intent(raw: String, tokens: List<String>): TrainingIntent? {
        val intent = decode<TrainingIntent>(raw) ?: return null
        return TrainingIntentParser.validate(intent)?.takeIf { TrainingIntentParser.supported(it, tokens) }
    }
}
