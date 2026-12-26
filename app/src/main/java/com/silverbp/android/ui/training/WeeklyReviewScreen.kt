package com.silverbp.android.ui.training

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.LoadAdjustment
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard

@Composable
fun WeeklyReviewScreen(
    onBack: () -> Unit,
    onMeasure: () -> Unit,
    onTraining: () -> Unit,
    onOpenSchedule: () -> Unit,
    vm: WeeklyTrainingViewModel = viewModel(),
    onSettings: () -> Unit = {},
) {
    WeeklyPage(R.string.schedule_review, vm, onBack, onMeasure, onTraining) { state, overview ->
        val snapshot = overview.snapshot
        val report = snapshot.report
        val current = report.weeks.last()
        // Keep the completed week visible after the Monday rollover.
        overview.previous?.let { previous ->
            report.weeks.find { it.weekStart.toString() == previous.week.weekStartLocalDate }?.let { metrics ->
                StandardCard(title = stringResource(R.string.schedule_last_week)) {
                    WeekProgress(previous, metrics, snapshot.today)
                    Effort(metrics.averageRpe)
                }
            }
        }
        StandardCard(title = stringResource(R.string.training_this_week)) {
            val active = overview.active
            if (active != null) {
                WeekProgress(active, current, snapshot.today)
                Text(stringResource(R.string.schedule_matching), style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(stringResource(R.string.training_week_counts, current.trainingDays, current.sessions))
                Text(stringResource(R.string.training_week_minutes, current.cardioMinutes))
                Text(stringResource(R.string.training_week_sets, current.effectiveSets))
            }
            Effort(current.averageRpe)
            if (overview.draft != null) {
                Text(stringResource(R.string.schedule_waiting))
                ExpressivePrimaryButton(stringResource(R.string.schedule_title), onOpenSchedule, fillWidth = true)
            }
        }
        LevelPrompts(snapshot, state.saving, vm::respond)
        val next = overview.next
        TrainingAiCard(snapshot, next ?: overview.active ?: overview.draft, onSettings)
        StandardCard(title = stringResource(R.string.schedule_next_week), accent = MaterialTheme.colorScheme.primary) {
            if (next != null) PlanSummary(next, overview.active)
            if (snapshot.safety.canProgress) {
                Adjustment(R.string.training_cardio, next?.cardio ?: report.cardio.adjustment)
                Adjustment(R.string.training_strength, next?.strength ?: report.strength.adjustment)
            } else Text(stringResource(R.string.training_no_progress))
            if (state.canGenerate && next?.accepted != true) {
                ExpressiveSecondaryButton(stringResource(R.string.schedule_suggest),
                    { vm.generate(nextWeek = true) }, fillWidth = true)
                if (snapshot.safety.canProgress) {
                    ExpressiveSecondaryButton(stringResource(R.string.schedule_maintain),
                        { vm.generate(true, AdjustmentKind.MAINTAIN) }, fillWidth = true)
                    ExpressiveSecondaryButton(stringResource(R.string.schedule_easier),
                        { vm.generate(true, AdjustmentKind.DELOAD) }, fillWidth = true)
                }
            }
        }
        if (next != null) {
            if (snapshot.profile.gentleMode) Text(stringResource(R.string.training_gentle_hint))
            WeekDays(next, overview)
            if (state.canAccept(next)) {
                ExpressivePrimaryButton(stringResource(R.string.schedule_accept_next),
                    { vm.accept(next) }, fillWidth = true)
            }
        }
    }
}

@Composable
private fun Effort(average: Double?) {
    val value = average?.let { "%.1f".format(it) } ?: stringResource(R.string.training_unknown)
    Text(stringResource(R.string.training_average, value))
}

@Composable
internal fun Adjustment(name: Int, adjustment: LoadAdjustment) {
    val text = when (adjustment.kind) {
        AdjustmentKind.PROGRESS -> stringResource(R.string.schedule_progress, adjustment.percent)
        AdjustmentKind.MAINTAIN -> stringResource(R.string.training_maintain)
        AdjustmentKind.DELOAD -> stringResource(R.string.training_deload, -adjustment.percent)
        AdjustmentKind.RESTART -> stringResource(R.string.training_restart, 100 + adjustment.percent)
        AdjustmentKind.SAFETY_HOLD -> stringResource(R.string.training_no_progress)
    }
    Text(stringResource(name), style = MaterialTheme.typography.titleMedium)
    Text(text)
}
