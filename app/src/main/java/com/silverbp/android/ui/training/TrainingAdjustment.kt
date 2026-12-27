package com.silverbp.android.ui.training

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.training.TrainingIntentParser
import com.silverbp.android.training.TrainingPreview
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WeeklyOverview
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import java.time.DayOfWeek
import java.time.format.TextStyle

@Composable
internal fun AdjustmentEntry(overview: WeeklyOverview, state: WeeklyUiState, vm: WeeklyTrainingViewModel) {
    val narrator = ServiceLocator.coachNarrator.training
    val auth by narrator.authorization.collectAsStateWithLifecycle(initialValue = null)
    val access = auth
    val snapshot = overview.snapshot
    val base = overview.active ?: overview.draft ?: return
    // No saved state, history, analytics or logging of the original request.
    var input by remember(base.week.id) { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    if (!expanded) {
        ExpressiveSecondaryButton(stringResource(R.string.training_ai_change), { expanded = true }, fillWidth = true)
        return
    }
    StandardCard(title = stringResource(R.string.training_ai_change)) {
        Text(stringResource(R.string.training_ai_change_hint))
        if (overview.active != null && overview.draft != null) Text(stringResource(R.string.training_ai_replace_draft))
        OutlinedTextField(
            value = input,
            onValueChange = {
                if (it.length <= 512) {
                    input = it
                    if (state.noMatch) vm.discardPreview()
                }
            },
            label = { Text(stringResource(R.string.training_ai_request)) },
            minLines = 2, maxLines = 5, enabled = !state.saving,
        )
        Text(stringResource(R.string.training_ai_example), style = MaterialTheme.typography.bodyMedium)
        val enabled = input.isNotBlank() && state.canGenerate
        ExpressivePrimaryButton(stringResource(R.string.training_ai_local_preview), {
            vm.preview(TrainingIntentParser.parse(input, snapshot.today), overview)
        }, enabled = enabled, fillWidth = true)
        if (access?.needsPaidConfirmation == true) {
            StatusLine(stringResource(R.string.gemini_paid_required), true)
        } else if (access != null && access.allowed && snapshot.safety == TrainingSafety.Allow && !snapshot.report.safetyHold) {
            key(overview, access, input) {
                RequestButton(
                    access, stringResource(R.string.training_ai_parse, backendName(access.backend)),
                    { narrator.adjustment(access, snapshot, base, input) }, enabled,
                ) {
                    vm.preview(it.value, overview, Interpretation(access.backend, it.backend != null, it.safetyOverride))
                }
            }
        }
        if (state.noMatch) {
            val warning = state.interpretation?.safetyOverride?.reasonRes
            if (warning == null) state.interpretation?.let { InterpretationStatus(it) }
            StatusLine(stringResource(warning ?: R.string.training_ai_no_match), true)
        }
        ExpressiveSecondaryButton(stringResource(R.string.cancel), {
            expanded = false
            input = ""
            vm.discardPreview()
        }, enabled = !state.saving, fillWidth = true)
    }
}

@Composable
private fun InterpretationStatus(source: Interpretation) {
    val backend = backendName(source.requested)
    if (source.verified) StatusLine(backend)
    else StatusLine(stringResource(R.string.training_ai_fallback, backend), true)
}

@Composable
internal fun AdjustmentPreview(
    preview: TrainingPreview,
    overview: WeeklyOverview,
    vm: WeeklyTrainingViewModel,
    state: WeeklyUiState,
) {
    StandardCard(title = stringResource(R.string.training_ai_compare), accent = MaterialTheme.colorScheme.primary) {
        state.interpretation?.let { InterpretationStatus(it) } ?: StatusLine(stringResource(R.string.training_ai_local))
        val intent = preview.intent
        if (intent.availableDays.isNotEmpty()) {
            val locale = LocalConfiguration.current.locales[0]
            Text(stringResource(R.string.training_ai_days, intent.availableDays.joinToString(" · ") {
                DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale)
            }))
        }
        intent.maxSessionMinutes?.let { Text(stringResource(R.string.training_ai_limit, it)) }
        if (intent.gentle) Text(stringResource(R.string.training_gentle))
        if (intent.action == "skip") Text(stringResource(R.string.schedule_skip_hint))
        Text(stringResource(R.string.training_ai_confirm_hint))
        if (overview.active != null && overview.draft != null) Text(stringResource(R.string.training_ai_replace_draft))
        PlanSummary(preview.plan, preview.before)
        ExpressiveSecondaryButton(stringResource(R.string.cancel), vm::discardPreview, fillWidth = true)
    }
    WeekDays(preview.plan, overview.copy(active = preview.before))
    ExpressivePrimaryButton(stringResource(R.string.training_ai_apply), { vm.applyPreview(preview) },
        enabled = state.canGenerate, fillWidth = true)
}
