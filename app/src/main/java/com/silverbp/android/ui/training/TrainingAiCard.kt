package com.silverbp.android.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.training.InsightType
import com.silverbp.android.training.TrainingAlternative
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSnapshot
import com.silverbp.android.training.VerifiedInsight
import com.silverbp.android.training.WeeklyPlan
import com.silverbp.android.training.ai.TrainingAuthorization
import com.silverbp.android.training.ai.TrainingRequest
import com.silverbp.android.training.ai.TrainingResponse
import com.silverbp.android.training.ai.TrainingResult
import com.silverbp.android.ui.chat.backendLabel
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.labelResForKind
import com.silverbp.android.ui.theme.AppSpacing
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun backendName(backend: RecognitionBackend) =
    if (backend == RecognitionBackend.AICore) stringResource(R.string.training_ai_nano) else backendLabel(backend)

@Composable
internal fun TrainingAiCard(
    snapshot: TrainingSnapshot,
    plan: WeeklyPlan?,
    onSettings: (() -> Unit)? = null,
    alternatives: List<TrainingAlternative> = emptyList(),
    onApply: ((TrainingAlternative) -> Unit)? = null,
    replacesDraft: Boolean = false,
    brief: Boolean = false,
) {
    val narrator = ServiceLocator.coachNarrator.training
    val auth by narrator.authorization.collectAsStateWithLifecycle(initialValue = null)
    val access = auth ?: return
    val resources = LocalResources.current
    // Forget old responses and cancel in-flight work on revision, evidence or authorization changes.
    key(snapshot, plan, alternatives, access, LocalConfiguration.current.locales[0]) {
        val prepare = { narrator.review(access, snapshot, plan, alternatives, resources::getString) }
        val fallback = remember { prepare().fallback }
        var result by remember { mutableStateOf<TrainingResult<TrainingResponse>?>(null) }
        var details by remember { mutableStateOf(false) }
        val review = result?.value ?: fallback
        val allowed = (result?.safetyOverride ?: snapshot.safety) == TrainingSafety.Allow && !snapshot.report.safetyHold
        StandardCard(title = stringResource(R.string.training_ai_title), accent = MaterialTheme.colorScheme.primary) {
            val backend = result?.backend
            when {
                !allowed -> StatusLine(stringResource(R.string.training_ai_rules), caution = true)
                access.needsPaidConfirmation -> StatusLine(stringResource(R.string.gemini_paid_required), caution = true)
                backend != null -> StatusLine(backendName(backend))
                result != null -> StatusLine(stringResource(R.string.training_ai_fallback, backendName(access.backend)), true)
                access.allowed -> Text(stringResource(R.string.training_ai_optional, backendName(access.backend)))
                else -> Text(stringResource(R.string.training_ai_off))
            }
            Text(review.headline, style = MaterialTheme.typography.titleLarge)
            Text(review.summary)
            if (brief) return@StandardCard
            if (allowed) Text(review.explanation)
            val trends = snapshot.report.trends
            val facts = trends.insights.sortedBy {
                review.referencedInsightIds.indexOf(it.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE
            }
            if (facts.isNotEmpty()) {
                Text(stringResource(R.string.training_ai_window), style = MaterialTheme.typography.titleMedium)
                facts.take(if (details || !allowed) facts.size else 2).forEach { Text(factText(it)) }
            }
            // A hold removes recommendations and requests, never the user's own historical facts.
            if (!allowed) return@StandardCard
            ExpressiveSecondaryButton(
                stringResource(if (details) R.string.schedule_hide else R.string.training_ai_why),
                { details = !details }, fillWidth = true,
            )
            if (details) {
                val summary = trends.summary
                Text(stringResource(R.string.training_ai_totals, summary.cardioMinutesLast7Days, summary.strengthSetsLast7Days))
                if (summary.due > 0) Text(stringResource(R.string.schedule_completed, summary.completed, summary.due))
                summary.cardioWeeklyBaseline?.let { Text(stringResource(R.string.training_ai_baseline, it)) }
                summary.strengthWeeklyBaseline?.let { Text(stringResource(R.string.training_ai_strength_baseline, it)) }
                if (facts.isEmpty()) Text(stringResource(R.string.training_ai_sparse))
                if (plan == null) {
                    Adjustment(R.string.training_cardio, snapshot.report.cardio.adjustment)
                    Adjustment(R.string.training_strength, snapshot.report.strength.adjustment)
                } else PlanSummary(plan, null)
            }
            if (access.allowed) {
                RequestButton(access, stringResource(R.string.training_ai_explain), prepare) { result = it }
            }
            if (onSettings != null && (!access.allowed || result != null && backend == null)) {
                ExpressiveSecondaryButton(stringResource(R.string.training_ai_settings), onSettings, fillWidth = true)
            }
            val choice = alternatives.firstOrNull { it.id == review.suggestedAlternativeId }
            val before = plan?.tasks?.firstOrNull { it.taskId == choice?.taskId }
            if (choice != null && before != null && onApply != null) {
                Text(stringResource(R.string.training_ai_alternative), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.schedule_before, dayLabel(LocalDate.parse(before.effectiveDate)) + " · " + taskLabel(before)))
                Text(dayLabel(LocalDate.parse(choice.preview.effectiveDate)))
                TaskSummary(choice.preview)
                if (replacesDraft) Text(stringResource(R.string.training_ai_replace_draft))
                ExpressivePrimaryButton(stringResource(R.string.training_ai_apply_option), { onApply(choice) }, fillWidth = true)
            }
        }
    }
}

@Composable
private fun factText(fact: VerifiedInsight): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (fact.type) {
        InsightType.WeekdayCompletion -> stringResource(R.string.training_ai_completed,
            DayOfWeek.of(checkNotNull(fact.weekday)).getDisplayName(TextStyle.FULL, locale), fact.count, fact.total)
        InsightType.ActivityCompletion -> {
            val kind = ActivityKind.entries.firstOrNull { it.raw == fact.activity }
            stringResource(R.string.training_ai_completed,
                stringResource(kind?.let(::labelResForKind) ?: R.string.training_strength), fact.count, fact.total)
        }
        InsightType.HigherRpeOver45Min -> stringResource(R.string.training_ai_long,
            checkNotNull(fact.longAverageRpe), fact.count, checkNotNull(fact.shortAverageRpe), fact.total)
        InsightType.FatigueAfterStrength -> stringResource(R.string.training_ai_tired, fact.count, fact.total)
    }
}

/** One exact F06 preview per click. Requests are never started on navigation or recomposition. */
@Composable
internal fun <T> RequestButton(
    access: TrainingAuthorization,
    label: String,
    prepare: () -> TrainingRequest<T>,
    enabled: Boolean = true,
    done: (TrainingResult<T>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<TrainingRequest<T>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose {
            job?.cancel()
            job = null
            pending = null
        }
    }
    fun submit(request: TrainingRequest<T>, confirmed: Boolean) {
        pending = null
        job = scope.launch(start = CoroutineStart.LAZY) {
            done(request.send(if (confirmed) request.preview else null))
            job = null
        }
        job?.start()
    }
    ExpressiveSecondaryButton(
        if (job == null) label else stringResource(R.string.training_ai_wait),
        {
            val request = prepare()
            if (request.preview?.policy?.reviewBeforeSend == true) pending = request
            else submit(request, false)
        }, enabled = enabled && job == null, fillWidth = true,
    )
    if (job != null) {
        ExpressiveSecondaryButton(stringResource(R.string.cancel), { job?.cancel(); job = null }, fillWidth = true)
    }
    val request = pending ?: return
    val preview = request.preview ?: return
    AlertDialog(
        onDismissRequest = { pending = null },
        title = { Text(backendName(access.backend)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                Text(stringResource(R.string.training_ai_preview))
                Text(preview.renderedText, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            TextButton(onClick = { submit(request, true) }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.ai_data_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = { pending = null }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
