package com.silverbp.android.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingWeekMetrics
import com.silverbp.android.training.WeeklyPlan
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.ScheduledStartButton
import com.silverbp.android.ui.exercise.WorkoutSafetyBanner
import com.silverbp.android.ui.exercise.labelResForKind
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.LocalDate
import kotlin.math.roundToInt

@Composable
internal fun WeeklyTrainingViewModel.weeklyState(): WeeklyUiState {
    LifecycleResumeEffect(this) {
        start()
        onPauseOrDispose { stop() }
    }
    val current by state.collectAsStateWithLifecycle()
    return current
}

@Composable
internal fun WeeklyCoachCard(
    onOpenSchedule: () -> Unit,
    onOpenReview: () -> Unit,
    onMeasure: () -> Unit,
    onStartExercise: () -> Unit,
    onStartStrengthSession: () -> Unit,
    vm: WeeklyTrainingViewModel,
    state: WeeklyUiState,
    legacy: @Composable () -> Unit,
) {
    val overview = state.overview
    WeeklyLoadStatus(state, vm::start)
    if (overview == null) return
    val snapshot = overview.snapshot
    if (snapshot.profile.assessmentVersion == 0) {
        legacy()
        ExpressiveSecondaryButton(stringResource(R.string.schedule_title), onOpenSchedule,
            icon = Icons.Default.CalendarMonth, fillWidth = true)
        return
    }
    val report = snapshot.report
    val plan = overview.active
    WorkoutSafetyBanner(snapshot.safety, onMeasure)
    StandardCard(title = stringResource(R.string.schedule_today), accent = MaterialTheme.colorScheme.primary) {
        Text(stringResource(R.string.schedule_levels,
            stringResource(report.cardio.level.labelRes), stringResource(report.strength.level.labelRes)))
        if (snapshot.safety == TrainingSafety.Allow) StatusLine(stringResource(R.string.training_clear))
        if (plan == null) {
            Text(stringResource(
                if (overview.draft == null) R.string.schedule_empty else R.string.schedule_waiting,
            ))
        } else {
            Text(stringResource(R.string.schedule_active, plan.week.revision), style = MaterialTheme.typography.titleMedium)
            PlanBadges(plan)
            if (snapshot.profile.gentleMode) Text(stringResource(R.string.training_gentle_hint))
            if (state.todayTasks.isEmpty()) Text(stringResource(R.string.schedule_rest))
            state.todayTasks.forEach { task ->
                key(task.taskId) {
                    HorizontalDivider()
                    val showStart = state.showStart(task)
                    TaskSummary(task, showIntensity = showStart, gentle = snapshot.profile.gentleMode)
                    if (showStart) {
                        ScheduledStartButton(task, onMeasure, onStartExercise, onStartStrengthSession)
                    } else if (!state.saving && task.statusRaw == "planned" && snapshot.safety.canSchedule) {
                        Text(stringResource(R.string.schedule_swap_hint))
                    }
                }
            }
            HorizontalDivider()
            WeekProgress(plan, report.weeks.last(), snapshot.today)
            if (overview.draft != null) Text(stringResource(R.string.schedule_waiting))
        }
        ExpressiveSecondaryButton(stringResource(R.string.schedule_title), onOpenSchedule,
            icon = Icons.Default.CalendarMonth, fillWidth = true)
        ExpressiveSecondaryButton(stringResource(R.string.schedule_review), onOpenReview,
            icon = Icons.Default.BarChart, fillWidth = true)
    }
    LevelPrompts(snapshot, state.saving, vm::respond)
    TrainingAiCard(snapshot, plan ?: overview.draft, brief = true)
}

@Composable
internal fun WeeklyLoadStatus(state: WeeklyUiState, retry: () -> Unit) {
    when {
        state.error -> StandardCard(accent = MaterialTheme.colorScheme.error) {
            Text(stringResource(if (state.overview == null) R.string.training_unavailable else R.string.schedule_changed),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (state.overview == null) ExpressiveSecondaryButton(stringResource(R.string.retry), retry)
        }
        state.overview == null || state.saving -> CircularProgressIndicator()
    }
}

@Composable
internal fun StatusLine(label: String, caution: Boolean = false) {
    val palette = LocalSilverBpColors.current
    val tint = if (caution) palette.caution else palette.normal
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        Icon(if (caution) Icons.Default.Warning else Icons.Default.CheckCircle, null, tint = tint)
        Text(label, color = tint, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun PlanBadges(plan: WeeklyPlan) {
    if ("light" in plan.reasons) StatusLine(stringResource(R.string.training_gate_light), caution = true)
    val modes = setOf(plan.cardio.kind, plan.strength.kind)
    if (AdjustmentKind.DELOAD in modes) StatusLine(stringResource(R.string.schedule_deload), caution = true)
    if (AdjustmentKind.RESTART in modes) StatusLine(stringResource(R.string.schedule_restart), caution = true)
}

@Composable
internal fun WeekProgress(plan: WeeklyPlan, metrics: TrainingWeekMetrics, today: LocalDate) {
    if (plan.total > 0) {
        Text(stringResource(R.string.schedule_completed, plan.completed, plan.total),
            style = MaterialTheme.typography.titleLarge)
    }
    plan.adherence?.let { rate ->
        LinearProgressIndicator(progress = { rate.toFloat() }, modifier = Modifier.fillMaxWidth().height(8.dp))
    }
    plan.adherenceToDate(today)?.let {
        Text(stringResource(R.string.schedule_due, plan.due(today), (it * 100).roundToInt()))
    }
    Text(stringResource(R.string.schedule_cardio_progress, metrics.cardioMinutes, plan.week.cardioTargetMinutes))
    Text(stringResource(R.string.schedule_strength_progress, metrics.effectiveSets, plan.week.strengthTargetSets))
}

@Composable
internal fun taskLabel(task: TrainingTaskDetailEntity): String {
    val kind = ActivityKind.entries.find { it.raw == task.activityKindRaw }
    return if (task.trainingTypeRaw == "strength") {
        stringResource(R.string.schedule_strength_task, task.targetSets ?: 0, task.targetMinutes ?: 0)
    } else {
        val name = stringResource(kind?.let(::labelResForKind) ?: R.string.training_cardio)
        stringResource(R.string.schedule_cardio_task, name, task.targetMinutes ?: 0)
    }
}

@Composable
internal fun TaskSummary(task: TrainingTaskDetailEntity, showIntensity: Boolean = true, gentle: Boolean = false) {
    Text(taskLabel(task), style = MaterialTheme.typography.titleLarge)
    when (task.statusRaw) {
        "completed" -> StatusLine(stringResource(R.string.calendar_complete))
        "skipped" -> Text(stringResource(R.string.coach_weekly_plan_skipped))
        "partial" -> Text(stringResource(R.string.schedule_partial))
        "planned" -> if (task.held) StatusLine(stringResource(R.string.training_gate_hold), caution = true)
            else Text(stringResource(if (task.manualLocked) R.string.schedule_fixed else R.string.schedule_planned))
        else -> StatusLine(stringResource(R.string.training_gate_hold), caution = true)
    }
    if (showIntensity && !task.held && task.statusRaw in setOf("planned", "partial")) {
        val minutes = task.targetMinutes ?: 0
        if (gentle && task.trainingTypeRaw == "cardio" && minutes > 10) {
            Text(stringResource(R.string.schedule_segments, (minutes + 9) / 10))
        }
        val min = task.targetRpeMin
        val max = task.targetRpeMax
        if (min != null && max != null) {
            Text(stringResource(if (task.intensityRaw == "light") R.string.schedule_easy else R.string.schedule_moderate, min, max))
        }
    }
}
