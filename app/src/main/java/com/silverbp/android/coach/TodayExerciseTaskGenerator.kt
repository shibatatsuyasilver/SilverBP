package com.silverbp.android.coach

import com.silverbp.android.R
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Clock
import java.time.temporal.ChronoUnit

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
    private val bp: BpRepository? = null,
    private val clock: Clock = Clock.systemDefaultZone(),
    // Lazy so the seam stays Context-free in tests: only the BP-gate path
    // resolves it, and only at runtime (when ServiceLocator is initialised).
    private val measureHint: () -> String = {
        ServiceLocator.context.getString(R.string.today_bp_measure_hint)
    },
) {

    suspend fun generate(baseTask: CoachTask): TodayTaskOverlay {
        // BP-aware "measure first" hint, shown whenever recent BP does not clear
        // the workout gate (not ALLOW). Takes precedence over the LLM subtitle so
        // the safety nudge is never paraphrased away. Null = no hint.
        val bpHint = bpGateHint()

        if (baseTask.safetyHold || baseTask.module != LifestyleModule.Exercise) {
            return TodayTaskOverlay(
                title = baseTask.title,
                subtitle = bpHint,
                isLlmGenerated = false,
            )
        }

        // The title is automatic and has no approval UI. The narrator only
        // permits its exercise-only preview when per-send review is off.
        val raw = chatOptional {
            val sb = StringBuilder()
            narrator.dailyTask(baseTask, titleOnly = true).narrate().collect { sb.append(it) }
            sb.toString()
        } ?: return fallback(baseTask, bpHint)

        val parsed = parseJson(raw) ?: return fallback(baseTask, bpHint)
        val title = parsed.title.trim().takeIf { it.isNotEmpty() } ?: return fallback(baseTask, bpHint)
        val subtitle = bpHint ?: parsed.subtitle?.trim()?.takeIf { it.isNotEmpty() }
        return TodayTaskOverlay(
            title = title,
            subtitle = subtitle,
            isLlmGenerated = true,
        )
    }

    /**
     * "先量血壓再開始" when the last 24 h of BP do not clear the workout gate
     * (any verdict other than [WorkoutBpGate.Allow], which includes missing
     * data). Returns null when BP is unavailable or the gate is ALLOW.
     */
    private suspend fun bpGateHint(): String? {
        val repo = bp ?: return null
        val now = clock.instant()
        // Workout gate is owner-only in Phase 1 (exercise isn't member-scoped).
        val recent: List<BpReading> = chatOptional {
            repo.observeRange(repo.ownerId(), now.minus(24, ChronoUnit.HOURS), now).first()
        } ?: return null
        return if (CoachEngine.shouldAllowWorkout(recent, now) is WorkoutBpGate.Allow) null
        else measureHint()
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
