package com.silverbp.android.ui.chat

import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelOption
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.supportsExtraHigh
import kotlin.math.roundToInt

internal enum class CelestialBody { Moon, Planet, Sun, Galaxy, BlackHole, ElementTile, Nebula }

internal data class ElementTileSpec(
    val symbol: String,
    val atomicNumber: Int,
    val shortLabel: String,
    val accentColorArgb: Long,
)

private val elements = mapOf(
    "gemini-helium" to ElementTileSpec("He", 2, "Helium", 0xFFFFD678),
    "gemini-4-carbon" to ElementTileSpec("C", 6, "Carbon", 0xFFBEC8D7),
    "gemini-4-neon" to ElementTileSpec("Ne", 10, "Neon", 0xFFFF6E5A),
)

private data class Tier(val id: String, val title: String, val body: CelestialBody)

// Order here is visual tier, independent of the providers' default/preferred model order.
private val tiers = mapOf(
    RecognitionBackend.OpenAI to listOf(
        Tier("gpt-6-luna", "GPT-6 Luna", CelestialBody.Moon),
        Tier("gpt-6.1-terra", "GPT-6.1 Terra", CelestialBody.Planet),
        Tier("gpt-6.2-sol", "GPT-6.2 Sol", CelestialBody.Sun),
        Tier("gpt-6.3-astra", "GPT-6.3 Astra", CelestialBody.Galaxy),
    ),
    RecognitionBackend.Anthropic to listOf(
        Tier("claude-haiku-5-5", "Claude Haiku 5.5", CelestialBody.Moon),
        Tier("claude-sonnet-5-6", "Claude Sonnet 5.6", CelestialBody.Planet),
        Tier("claude-opus-5-6", "Claude Opus 5.6", CelestialBody.Galaxy),
    ),
    RecognitionBackend.XAI to listOf(Tier("grok-4.7", "Grok 4.7", CelestialBody.BlackHole)),
    RecognitionBackend.Cloud to listOf(
        Tier("gemini-helium", "Gemini Helium", CelestialBody.ElementTile),
        Tier("gemini-4-carbon", "Gemini 4 Carbon", CelestialBody.ElementTile),
        Tier("gemini-4-neon", "Gemini 4 Neon", CelestialBody.ElementTile),
    ),
    RecognitionBackend.Local to listOf(
        Tier("gemma-4-E2B-it", "Gemma 4 E2B", CelestialBody.Moon),
        Tier("gemma-3n-E4B-it", "Gemma 3n E4B", CelestialBody.Planet),
        Tier("gemma-4-E4B-it", "Gemma 4 E4B", CelestialBody.Sun),
    ),
    RecognitionBackend.AICore to listOf(Tier("gemini-nano", "Gemini Nano", CelestialBody.Moon)),
)

internal val ChatModelOption.title: String
    get() = if (custom) model.id else tiers[model.backend]?.find { it.id == model.id }?.title ?: model.id

internal val ChatModelOption.body: CelestialBody
    get() = celestialBodyFor(model.id, model.backend, custom)

internal fun celestialBodyFor(
    modelId: String,
    backend: RecognitionBackend,
    custom: Boolean = false,
): CelestialBody {
    if (custom) return CelestialBody.Nebula
    return tiers[backend]?.find { it.id == modelId }?.body ?: CelestialBody.Nebula
}

internal fun elementSpecFor(modelId: String): ElementTileSpec? = elements[modelId]

// Sort one provider at a time. Preserve the directory order of saved custom IDs.
internal fun orderedCelestialOptions(options: List<ChatModelOption>): List<ChatModelOption> =
    options.sortedBy { option ->
        if (option.custom) Int.MAX_VALUE
        else tiers[option.model.backend]?.indexOfFirst { it.id == option.model.id }
            ?.takeIf { it >= 0 } ?: Int.MAX_VALUE
    }

private val standardLevels = ReasoningEffort.entries.dropLast(1)

internal fun effortLevelsFor(model: ChatModel, hasEffort: Boolean): List<ReasoningEffort> = when {
    !hasEffort -> emptyList()
    supportsExtraHigh(model.backend, model.id) -> ReasoningEffort.entries
    else -> standardLevels
}

internal fun effortToProgress(effort: ReasoningEffort, levels: List<ReasoningEffort>): Float {
    if (levels.size <= 1) return 0f
    // A legacy ExtraHigh selection on a three-level model displays as High.
    return levels.indexOfLast { it <= effort }.coerceAtLeast(0).toFloat() / levels.lastIndex
}

internal fun progressToEffort(progress: Float, levels: List<ReasoningEffort>): ReasoningEffort {
    if (levels.isEmpty()) return ReasoningEffort.Low
    if (!progress.isFinite()) return levels.first()
    return levels[(progress.coerceIn(0f, 1f) * levels.lastIndex).roundToInt()]
}

internal fun applyScrubDelta(startProgress: Float, dragPx: Float, scrubSpanPx: Float): Float {
    if (!startProgress.isFinite()) return 0f
    if (!dragPx.isFinite() || !scrubSpanPx.isFinite() || scrubSpanPx <= 0f) return startProgress.coerceIn(0f, 1f)
    return (startProgress + dragPx / scrubSpanPx).coerceIn(0f, 1f)
}
