package com.silverbp.android.ui.training

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.FeedbackSession
import com.silverbp.android.training.ModalityReport
import com.silverbp.android.training.TrainingSnapshot
import com.silverbp.android.training.TrainingWeekMetrics
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@Composable
internal fun TrainingMetrics(state: TrainingSnapshot, onEdit: (FeedbackSession) -> Unit) {
    val report = state.report
    val week = report.weeks.last()
    val unknown = stringResource(R.string.training_unknown)
    StandardCard(title = stringResource(R.string.training_this_week)) {
        Text(stringResource(R.string.training_week_counts, week.trainingDays, week.sessions))
        Text(stringResource(R.string.training_cardio_total, week.cardioMinutes, week.distanceMeters / 1000, week.cardioSessions),
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.training_strength_total, week.effectiveSets, week.strengthSessions),
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.training_average, week.averageRpe?.let { "%.1f".format(it) } ?: unknown))
        Text(stringResource(R.string.training_coverage, week.loadAu?.let { "%.1f".format(it) } ?: unknown,
            week.rpeSessions, week.sessions))
        Text(stringResource(R.string.training_load_help), style = MaterialTheme.typography.bodyMedium)
        if (week.rpeSessions < week.sessions) Text(stringResource(R.string.training_incomplete))
        Text(stringResource(R.string.training_adherence,
            week.cardioAdherence?.let { (it * 100).roundToInt().toString() + "%" } ?: unknown,
            week.strengthAdherence?.let { (it * 100).roundToInt().toString() + "%" } ?: unknown))
        if (report.weeks.takeLast(3).any { it.strengthAdherenceFromTemplates }) {
            Text(stringResource(R.string.training_template_hint))
        }
    }

    StandardCard(title = stringResource(R.string.training_summary)) {
        for (cardio in listOf(true, false)) {
            val modality = if (cardio) report.cardio else report.strength
            if (!cardio) HorizontalDivider()
            Text(stringResource(if (cardio) R.string.training_cardio else R.string.training_strength),
                style = MaterialTheme.typography.titleMedium)
            Estimate(modality)
            Summary(modality, showTarget = state.safety.canProgress)
        }
        if (state.profile.assessmentVersion > 0 && !state.profile.autoProgressionEnabled) {
            Text(stringResource(R.string.training_progression_off), style = MaterialTheme.typography.bodyMedium)
        }
        if (!report.safetyHold) {
            report.cardio.segmentMinutes?.let { Text(stringResource(R.string.training_segment, it)) }
        }
        report.loadAcwr?.let { Text(stringResource(R.string.training_load_change, (it - 1) * 100)) }
        Text(stringResource(R.string.training_baseline_hint), style = MaterialTheme.typography.bodyMedium)
    }

    WeeklyTrends(report.weeks)
    StrengthProgress(report.weeks)

    if (state.sessions.isNotEmpty()) {
        StandardCard(title = stringResource(R.string.training_feedback)) {
            Text(stringResource(R.string.training_feedback_hint), style = MaterialTheme.typography.bodyMedium)
            var count by rememberSaveable { mutableIntStateOf(4) }
            val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            state.sessions.take(count).forEach { session ->
                val date = Instant.ofEpochMilli(session.startedAt).atZone(state.zone).format(format)
                val name = if (session.feedback.sessionType == "cardio") R.string.training_cardio else R.string.training_strength
                ExpressiveSecondaryButton(
                    stringResource(R.string.training_session, date, stringResource(name),
                        session.feedback.sessionRpe?.toString() ?: unknown),
                    { onEdit(session) }, fillWidth = true,
                )
            }
            if (count < state.sessions.size) {
                ExpressiveSecondaryButton(stringResource(R.string.training_more), { count += 6 })
            }
        }
    }
}

@Composable
private fun Summary(modality: ModalityReport, showTarget: Boolean) {
    val adjustment = modality.adjustment
    val suggestion = when (adjustment.kind) {
        AdjustmentKind.PROGRESS -> stringResource(R.string.training_progress, adjustment.percent)
        AdjustmentKind.MAINTAIN -> stringResource(R.string.training_maintain)
        AdjustmentKind.DELOAD -> stringResource(R.string.training_deload, -adjustment.percent)
        AdjustmentKind.RESTART -> stringResource(R.string.training_restart, 100 + adjustment.percent)
        AdjustmentKind.SAFETY_HOLD -> stringResource(R.string.training_no_progress)
    }
    Text(suggestion, fontWeight = FontWeight.Bold)
    if (showTarget && adjustment.kind != AdjustmentKind.SAFETY_HOLD) {
        Text(stringResource(R.string.training_target_rpe, modality.targetRpe.first, modality.targetRpe.last))
    }
    modality.weeklyChangePercent?.let { Text(stringResource(R.string.training_week_change, it)) }
    Text(modality.volumeAcwr?.let { stringResource(R.string.training_volume_change, (it - 1) * 100) }
        ?: stringResource(R.string.training_not_enough), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun WeeklyTrends(weeks: List<TrainingWeekMetrics>) {
    var count by rememberSaveable { mutableIntStateOf(4) }
    val period = weeks.takeLast(count)
    val maxMinutes = period.maxOf { it.cardioMinutes }.coerceAtLeast(1.0)
    val maxSets = period.maxOf { it.effectiveSets }.coerceAtLeast(1)
    StandardCard(title = stringResource(R.string.training_trends)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
            listOf(1, 4, 12).forEach { n ->
                ExpressiveFilterChip(stringResource(R.string.training_weeks, n), count == n, { count = n })
            }
        }
        Text(stringResource(R.string.training_trend_hint), style = MaterialTheme.typography.bodyMedium)
        for (week in period.asReversed()) {
            Text(week.weekStart.toString(), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.training_week_minutes, week.cardioMinutes))
            Box(Modifier.fillMaxWidth((week.cardioMinutes / maxMinutes).toFloat()).height(8.dp)
                .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small))
            Text(stringResource(R.string.training_week_sets, week.effectiveSets))
            Box(Modifier.fillMaxWidth(week.effectiveSets.toFloat() / maxSets).height(8.dp)
                .background(LocalSilverBpColors.current.normal, MaterialTheme.shapes.small))
            Text(stringResource(R.string.training_coverage,
                week.loadAu?.let { "%.1f".format(it) } ?: stringResource(R.string.training_unknown),
                week.rpeSessions, week.sessions), style = MaterialTheme.typography.bodyMedium)
            if (week != period.first()) HorizontalDivider()
        }
    }
}

@Composable
private fun StrengthProgress(weeks: List<TrainingWeekMetrics>) {
    StandardCard(title = stringResource(R.string.training_strength_progress)) {
        val last = weeks.lastOrNull { it.effectiveSets > 0 }
        if (last == null) {
            Text(stringResource(R.string.training_strength_empty))
        } else {
            Text(stringResource(R.string.training_latest, last.weekStart.toString()))
            val previous = weeks.lastOrNull { it.weekStart < last.weekStart && it.effectiveSets > 0 }
            last.exercises.filter { it.effectiveSets > 0 }.sortedByDescending { it.effectiveSets }.forEach { exercise ->
                Text(exercise.name, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.training_exercise_volume, exercise.effectiveSets, exercise.reps,
                    exercise.tonnageKg?.let { stringResource(R.string.training_tonnage, it) }
                        ?: stringResource(R.string.training_bodyweight)))
                previous?.exercises?.firstOrNull { it.exerciseId == exercise.exerciseId }?.let {
                    Text(stringResource(R.string.training_previous, previous.weekStart.toString(), it.reps,
                        it.tonnageKg?.let { kg -> stringResource(R.string.training_tonnage, kg) }
                            ?: stringResource(R.string.training_bodyweight)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (last.muscleGroups.isNotEmpty()) {
                HorizontalDivider()
                Text(stringResource(R.string.training_muscles), style = MaterialTheme.typography.titleSmall)
                Text(last.muscleGroups.entries.sortedByDescending { it.value }.joinToString("  ·  ") { "${it.key} ${it.value}" })
            }
        }
    }
}
