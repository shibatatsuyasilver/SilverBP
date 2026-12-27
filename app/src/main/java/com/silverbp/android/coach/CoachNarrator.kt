package com.silverbp.android.coach

import com.silverbp.android.R
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.HealthContextSource
import com.silverbp.android.chat.forWeeklyReport
import com.silverbp.android.chat.whileAuthorized
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.ai.TrainingNarrator
import com.silverbp.android.ui.chat.RecordsContextBuilder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

internal class CoachModelUnavailable(val backend: RecognitionBackend) : IllegalStateException()

internal data class CoachAuthorization(
    val policy: HealthContextPolicy,
    val backend: RecognitionBackend,
    val enabled: Boolean,
    val weeklyFallback: Boolean,
    val activeXaiKeyVersion: Long,
)

/**
 * Every Coach prompt uses one frozen, category-filtered block. A report or task
 * is never interpolated separately in another message. The rule engine remains
 * solely responsible for intensities, frequencies and doses.
 */
class CoachNarrator(
    private val recordsBuilder: HealthContextSource = RecordsContextBuilder(),
    private val settings: Flow<UserSettings> = ServiceLocator.userSettings.flow,
    private val recognizer: (UserSettings, RecognitionBackend) -> ChatRecognizer =
        ChatRecognizerFactory::forSettings,
    private val label: (Int, Array<out Any>) -> String = { id, args ->
        ServiceLocator.context.getString(id, *args)
    },
    private val safety: suspend () -> TrainingSafety = { ServiceLocator.workoutStartCoordinator.current() },
) {
    /** F12 shares the backend factory but cannot access the general records builder. */
    internal val training by lazy {
        TrainingNarrator(settings, recognizer, safety, current = { snapshot, plan ->
            val fresh = ServiceLocator.trainingAnalytics.load()
            fresh == snapshot && (plan == null || ServiceLocator.trainingRepository.let { repository ->
                val week = repository.revisions(plan.week.weekStartLocalDate)
                    .firstOrNull { it.statusRaw == plan.week.statusRaw }
                week == plan.week && repository.tasks(week).toSet() == plan.tasks.toSet()
            })
        })
    }

    internal enum class Role { Daily, Weekly, Anomaly, ExerciseTitle }

    // A hard stop also suppresses legacy Coach prompts. A missing pre-workout
    // measurement alone must not disable unrelated lifestyle reports.
    private suspend fun blocked(): Boolean = when (safety()) {
        TrainingSafety.Block, TrainingSafety.Emergency, TrainingSafety.Restricted -> true
        else -> false
    }

    /** Plan titles, phase and BP-derived intensity/safety flags stay local. */
    internal fun dailyTask(today: CoachTask?, titleOnly: Boolean = false): Request =
        Request(if (titleOnly) Role.ExerciseTitle else Role.Daily) { category ->
            if (category == HealthCategory.Exercise && today?.module == LifestyleModule.Exercise &&
                !today.safetyHold && today.targetValue != null
            ) label(R.string.coach_ai_target_minutes, arrayOf(today.targetValue.toInt())) else null
        }

    /**
     * Append only the additional structured metrics for the authorized category.
     * Sleep, diet and revision-aware medication progress are already in the
     * records summary. Free-form report highlights and focus are never attached.
     */
    internal fun weeklyReport(report: WeeklyReport): Request = Request(Role.Weekly) { category ->
        when (category) {
            HealthCategory.BloodPressure -> if (report.sbpMean > 0) {
                label(R.string.coach_ai_sbp_delta, arrayOf(report.sbpDelta))
            } else null
            HealthCategory.Exercise -> label(
                R.string.coach_ai_week_minutes,
                arrayOf(report.aerobicMin, report.aerobicTarget),
            )
            else -> null
        }
    }

    /** Programmatic callers have no review UI. These paths never bypass per-send review. */
    @Suppress("UNUSED_PARAMETER")
    fun narrateDailyTask(plan: CoachPlan, today: CoachTask): Flow<String> = dailyTask(today).narrate()

    fun narrateWeeklyReport(report: WeeklyReport): Flow<String> = weeklyReport(report).narrate()

    fun narrateAnomalyTip(event: CoachEvent.Anomaly): Flow<String> = Request(Role.Anomaly) { category ->
        if (category == HealthCategory.BloodPressure) CoachPrompts.buildAnomalyPrompt(event) else null
    }.narrate()

    /** Each opened sheet has its own request. Only its last reviewed snapshot can be sent. */
    internal inner class Request internal constructor(
        private val role: Role,
        private val detail: (HealthCategory) -> String?,
    ) : HealthContextSource {
        private var lastPreview: HealthContextPreview? = null

        /** Keep drafts scoped to the sheet, even when its screen stays in the back stack. */
        fun forReview() = Request(role, detail)

        fun discardPreview() {
            lastPreview = null
        }

        fun authorization(s: UserSettings): CoachAuthorization = CoachAuthorization(
            policy = s.coachHealthPolicy,
            enabled = s.enableCoach,
            activeXaiKeyVersion = s.activeXaiKeyVersion,
            weeklyFallback = role == Role.Weekly && s.recognitionBackend == RecognitionBackend.AICore,
            backend = if (role == Role.Weekly) s.recognitionBackend.forWeeklyReport() else s.recognitionBackend,
        )

        override suspend fun build(policy: HealthContextPolicy, backend: RecognitionBackend): HealthContextPreview {
            lastPreview = null
            if (policy.enabledCategories.isEmpty()) return HealthContextPreview(policy, backend)
            val base = recordsBuilder.build(policy, backend)
            currentCoroutineContext().ensureActive()
            check(base.policy == policy && base.backend == backend)
            val sections = base.sections.filter { it.category in policy.enabledCategories }.map { section ->
                val extra = detail(section.category)
                if (extra == null) section else section.copy(text = section.text + "\n" + extra)
            }
            return base.copy(sections = sections).also { lastPreview = it }
        }

        fun narrate(
            expected: CoachAuthorization? = null,
            reviewed: HealthContextPreview? = null,
        ): Flow<String> = flow {
            val current = settings.first()
            val auth = authorization(current)
            if (!auth.enabled || blocked()) return@flow
            if (expected != null) check(expected == auth)
            val preview = if (reviewed != null) {
                check(expected != null && reviewed === lastPreview && reviewed.backend == auth.backend)
                reviewed
            } else {
                if (auth.policy.reviewBeforeSend || auth.policy.enabledCategories.isEmpty()) return@flow
                val policy = when (role) {
                    Role.ExerciseTitle -> {
                        if (HealthCategory.Exercise !in auth.policy.enabledCategories) return@flow
                        auth.policy.copy(categories = setOf(HealthCategory.Exercise), includeNotes = false)
                    }
                    Role.Anomaly -> {
                        if (HealthCategory.BloodPressure !in auth.policy.enabledCategories) return@flow
                        auth.policy.copy(categories = setOf(HealthCategory.BloodPressure))
                    }
                    else -> auth.policy
                }
                build(policy, auth.backend)
            }
            lastPreview = null
            if (preview.renderedText.isBlank()) return@flow
            // A local edit, restore or LAN revocation during the read cancels the send.
            val latest = settings.first()
            check(authorization(latest) == auth)
            if (blocked()) return@flow
            currentCoroutineContext().ensureActive()
            if (!GeminiUsagePolicy.allows(latest)) throw GeminiPaidTierRequired()
            val model = recognizer(latest, preview.backend)
            if (!model.isReady()) throw CoachModelUnavailable(preview.backend)
            val persona = when (role) {
                Role.Daily -> CoachPrompts.dailyPersona
                Role.Weekly -> CoachPrompts.weeklyPersona
                Role.Anomaly -> CoachPrompts.anomalyPersona
                Role.ExerciseTitle -> CoachPrompts.exerciseTitlePersona
            }
            val messages = listOf(
                ChatMessage(role = ChatMessage.Role.System, text = persona + "\n\n" + CoachPrompts.safetySuffix),
                ChatMessage(role = ChatMessage.Role.User, text = preview.renderedText),
            )
            settings.whileAuthorized(latest, HealthContextScope.Coach) {
                emitAll(model.chat(messages))
            }
        }
    }
}
