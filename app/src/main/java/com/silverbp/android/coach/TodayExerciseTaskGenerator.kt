package com.silverbp.android.coach

import com.silverbp.android.R
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.di.ServiceLocator
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Live, per-page generator for the Coach tab's "今日任務" headline.
 *
 * **Safety contract** (matches [CoachNarrator]): the LLM must NOT decide
 * minutes, intensity, kind, or whether today is a rest day. Those come from
 * [CoachEngine] inside [baseTask]. The LLM only re-words the [CoachTask.title]
 * so the headline references the user's recent exercise records (yesterday's
 * walk, weekly progress, last-walked-N-days-ago) and feels personal.
 *
 * If the chat backend isn't ready, the response is malformed JSON, the call
 * times out, or [baseTask.safetyHold] is set, we fall back to the deterministic
 * [baseTask.title] ("散步 X 分鐘") so the screen never blocks on the LLM.
 */
class TodayExerciseTaskGenerator(
    private val narrator: CoachNarrator,
    private val safety: suspend () -> TrainingSafety,
    // Lazy so the seam stays Context-free in tests: only the BP-gate path
    // resolves it, and only at runtime (when ServiceLocator is initialised).
    private val measureHint: () -> String = {
        ServiceLocator.context.getString(R.string.today_bp_measure_hint)
    },
) {

    suspend fun generate(baseTask: CoachTask): TodayTaskOverlay {
        val gate = chatOptional { safety() } ?: TrainingSafety.MeasureFirst
        if (gate != TrainingSafety.Allow) return fallback(baseTask, measureHint())
        if (baseTask.safetyHold || baseTask.module != LifestyleModule.Exercise) return fallback(baseTask)

        // The title is automatic and has no approval UI. The narrator only
        // permits its exercise-only preview when per-send review is off.
        val raw = chatOptional {
            val sb = StringBuilder()
            narrator.dailyTask(baseTask, titleOnly = true).narrate().collect { sb.append(it) }
            sb.toString()
        } ?: return fallback(baseTask)

        val parsed = parseJson(raw) ?: return fallback(baseTask)
        val title = parsed.title.trim().takeIf { it.isNotEmpty() } ?: return fallback(baseTask)
        val subtitle = parsed.subtitle?.trim()?.takeIf { it.isNotEmpty() }
        return TodayTaskOverlay(
            title = title,
            subtitle = subtitle,
            isLlmGenerated = true,
        )
    }

    private fun fallback(baseTask: CoachTask, bpHint: String? = null): TodayTaskOverlay = TodayTaskOverlay(
        title = baseTask.title,
        subtitle = bpHint,
        isLlmGenerated = false,
    )

    private fun parseJson(raw: String): TitleJson? {
        val cleaned = stripFence(raw).trim()
        if (cleaned.isEmpty()) return null
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            JSON.decodeFromString(TitleJson.serializer(), cleaned.substring(start, end + 1))
        }.getOrNull()
    }

    private fun stripFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val withoutOpen = trimmed.removePrefix("```json").removePrefix("```").trimStart()
        val closeAt = withoutOpen.lastIndexOf("```")
        return if (closeAt >= 0) withoutOpen.substring(0, closeAt) else withoutOpen
    }

    @Serializable
    private data class TitleJson(
        val title: String = "",
        val subtitle: String? = null,
    )

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

data class TodayTaskOverlay(
    val title: String,
    val subtitle: String?,
    val isLlmGenerated: Boolean,
)
