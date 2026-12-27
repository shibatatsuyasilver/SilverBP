package com.silverbp.android.training.ai

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.training.TrainingAlternative
import com.silverbp.android.training.TrainingIntent
import com.silverbp.android.training.TrainingIntentParser
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSnapshot
import com.silverbp.android.training.WeeklyPlan
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class TrainingAuthorization(
    val policy: HealthContextPolicy,
    val backend: RecognitionBackend,
    val enabled: Boolean,
    val cloudConsent: Boolean,
    val needsPaidConfirmation: Boolean,
    val activeXaiKeyVersion: Long,
) {
    val allowed get() = enabled && HealthCategory.Exercise in policy.enabledCategories &&
        (!backend.isCloud || cloudConsent) && !needsPaidConfirmation
}

private fun UserSettings.authorization() =
    TrainingAuthorization(
        coachHealthPolicy, recognitionBackend, enableCoach, trainingCloudConsent,
        needsPaidConfirmation = !GeminiUsagePolicy.allows(this),
        activeXaiKeyVersion = activeXaiKeyVersion,
    )

internal data class TrainingResult<T>(
    val value: T,
    val backend: RecognitionBackend? = null,
    val safetyOverride: TrainingSafety? = null,
)

/** The UI starts with [fallback]. Neither a response stream nor a prompt is persisted. */
internal class TrainingRequest<T>(
    val fallback: T,
    val preview: HealthContextPreview?,
    private val run: suspend () -> TrainingResult<T>,
) {
    private val consumed = AtomicBoolean()

    suspend fun send(reviewed: HealthContextPreview? = null): TrainingResult<T> {
        if (preview == null || (preview.policy.reviewBeforeSend && reviewed !== preview) ||
            !consumed.compareAndSet(false, true)
        ) return TrainingResult(fallback)
        return run()
    }
}

/** Uses Coach's pinned factory, never its lifestyle records or weekly backend override. */
internal class TrainingNarrator(
    private val settings: Flow<UserSettings>,
    private val recognizer: (UserSettings, RecognitionBackend) -> ChatRecognizer,
    private val safety: suspend () -> TrainingSafety,
    private val current: suspend (TrainingSnapshot, WeeklyPlan?) -> Boolean,
    private val timeoutMillis: Long = 20_000,
) {
    // Zero completed sessions and unknown ratings are distinct, even on the wire.
    private val json = Json { encodeDefaults = true }

    val authorization = settings.map { it.authorization() }.distinctUntilChanged()
        .catch { emit(UserSettings(enableCoach = false).authorization()) }

    fun review(
        auth: TrainingAuthorization,
        snapshot: TrainingSnapshot,
        plan: WeeklyPlan?,
        alternatives: List<TrainingAlternative>,
        text: (Int) -> String,
    ): TrainingRequest<TrainingResponse> {
        val context = TrainingContextBuilder.build(snapshot, plan, alternatives)
        val phrases = TrainingFallbackText.phrases(context, text)
        val short = auth.backend == RecognitionBackend.AICore
        return prepare(
            auth, snapshot, plan, TrainingPrompts.explain(short),
            json.encodeToString(TrainingReview(context, phrases)),
            fallback = { TrainingFallbackText.render(context, it, text) },
        ) { TrainingResponseValidator.validate(it, context, phrases, short) }
    }

    fun adjustment(
        auth: TrainingAuthorization,
        snapshot: TrainingSnapshot,
        plan: WeeklyPlan,
        input: String,
    ): TrainingRequest<TrainingIntent?> {
        val tokens = TrainingIntentParser.tokens(input, snapshot.today)
        val local = TrainingIntentParser.parse(input, snapshot.today)
        // Only closed-vocabulary schedule symbols leave this function. No raw text or history.
        return prepare(
            auth, snapshot, plan, TrainingPrompts.INTENT,
            if (local == null) "" else json.encodeToString(tokens),
            fallback = { if (it.canSchedule && it == snapshot.safety && !snapshot.report.safetyHold) local else null },
        ) { TrainingResponseValidator.intent(it, tokens) }
    }

    private fun <T> prepare(
        auth: TrainingAuthorization,
        snapshot: TrainingSnapshot,
        plan: WeeklyPlan?,
        system: String,
        data: String,
        fallback: (TrainingSafety) -> T,
        validate: (String) -> T?,
    ): TrainingRequest<T> {
        val initial = fallback(snapshot.safety)
        val preview = if (auth.allowed && snapshot.safety == TrainingSafety.Allow &&
            !snapshot.report.safetyHold && data.isNotBlank()
        ) HealthContextPreview(
            auth.policy.copy(categories = setOf(HealthCategory.Exercise), includeNotes = false, includeIdentifiers = false),
            auth.backend, listOf(HealthContextSection(HealthCategory.Exercise, 1, data)),
        ) else null
        return TrainingRequest(initial, preview) {
            var live = snapshot.safety
            val result = try {
                withTimeoutOrNull(timeoutMillis) {
                    live = safety()
                    if (preview == null || live != TrainingSafety.Allow || !current(snapshot, plan)) {
                        return@withTimeoutOrNull null
                    }
                    val latest = settings.first()
                    if (latest.authorization() != auth) return@withTimeoutOrNull null
                    val model = recognizer(latest, auth.backend)
                    if (!model.isReady()) return@withTimeoutOrNull null
                    val raw = collect(model, auth, system, preview.renderedText)
                    currentCoroutineContext().ensureActive()
                    if (authorization.first() != auth || !current(snapshot, plan)) return@withTimeoutOrNull null
                    validate(raw)
                }
            } catch (_: Exception) {
                // Preserve cancellation of the screen/request, including replacement by a newer plan.
                currentCoroutineContext().ensureActive()
                null
            } catch (_: OutOfMemoryError) {
                // A loaded on-device model may run out of memory during inference.
                null
            }
            // A timeout or failed stream can race a new BP reading too. Never restore an
            // earlier recommendation when the final check fails or a hold is already known.
            if (live == TrainingSafety.Allow) live = try {
                withTimeoutOrNull(timeoutMillis) { safety() } ?: TrainingSafety.MeasureFirst
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                TrainingSafety.MeasureFirst
            }
            when {
                live != snapshot.safety -> TrainingResult(fallback(live), safetyOverride = live)
                result == null -> TrainingResult(initial)
                else -> TrainingResult(result, auth.backend)
            }
        }
    }

    private suspend fun collect(
        model: ChatRecognizer,
        auth: TrainingAuthorization,
        system: String,
        data: String,
    ): String = coroutineScope {
        val generation = async {
            if (authorization.first() != auth || safety() != TrainingSafety.Allow) return@async ""
            val result = StringBuilder()
            model.chat(listOf(
                ChatMessage(role = ChatMessage.Role.System, text = system),
                ChatMessage(role = ChatMessage.Role.User, text = data),
            )).collect {
                require(it.length <= TrainingResponseValidator.MAX_CHARS - result.length)
                result.append(it)
            }
            result.toString()
        }
        val revocation = launch {
            authorization.collect { if (it != auth) generation.cancel() }
        }
        try {
            generation.await()
        } finally {
            revocation.cancel()
        }
    }
}
