package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpValue
import com.silverbp.android.coach.TaskIntensity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WorkoutStartCoordinator
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Instant
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

@Composable
internal fun rememberTrainingSafety(): TrainingSafety {
    val coordinator = ServiceLocator.workoutStartCoordinator
    val safety by remember(coordinator) { coordinator.observe() }
        .collectAsStateWithLifecycle(initialValue = TrainingSafety.MeasureFirst)
    return safety
}

@Composable
internal fun WorkoutSafetyBanner(safety: TrainingSafety, onMeasure: (() -> Unit)? = null) {
    val reason = safety.reasonRes ?: return
    val light = safety.intensityCap == TaskIntensity.Light
    val palette = LocalSilverBpColors.current
    val accent = if (light || safety == TrainingSafety.MeasureFirst) palette.caution else palette.danger
    StandardCard(
        title = stringResource(if (light) R.string.training_gate_light else R.string.training_gate_hold),
        titleTrailing = { Icon(Icons.Filled.Warning, null, tint = accent) },
        accent = accent,
    ) {
        Text(stringResource(reason), style = MaterialTheme.typography.bodyLarge)
        if (light) Text(stringResource(R.string.training_light_only))
        if (safety == TrainingSafety.Block || safety == TrainingSafety.Review) {
            Text(stringResource(R.string.training_warning_emergency), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.training_disclaimer), style = MaterialTheme.typography.bodySmall)
        }
        if (onMeasure != null && safety != TrainingSafety.Emergency) {
            ExpressiveSecondaryButton(
                text = stringResource(R.string.bpworkout_gate_measure),
                onClick = onMeasure,
                fillWidth = true,
            )
        }
    }
}

private data class GateData(val safety: TrainingSafety, val candidates: List<WorkoutBpValue>)

/**
 * All workouts, including checkpoint resumes, need a live verdict and explicit
 * symptom confirmation. Candidate selection affects pairing only. A measurement
 * during a break can affect safety but cannot replace the original pre-reading.
 */
@Composable
fun WorkoutBpGateDialog(
    onProceed: (WorkoutStartCoordinator.Clearance, String?) -> Unit,
    onMeasure: () -> Unit,
    onDismiss: () -> Unit,
    activity: ActivityKind? = null,
    resumeStartedAtMillis: Long? = null,
    previousPreId: String? = null,
    allowLightWalk: Boolean = true,
    /** Finish any schedule or catalog reads before the final, synchronous handoff. */
    beforeAuthorize: suspend () -> Boolean = { true },
) {
    val coordinator = ServiceLocator.workoutStartCoordinator
    val data by remember(coordinator, resumeStartedAtMillis) {
        combine(coordinator.observe(), observeWorkoutBpEngine()) { safety, engine ->
            val before = resumeStartedAtMillis?.let(Instant::ofEpochMilli) ?: Instant.now()
            GateData(safety, engine.preCandidates(before))
        }.catch { emit(GateData(TrainingSafety.MeasureFirst, emptyList())) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val candidates = data?.candidates.orEmpty()
    var checkedAgain by remember(data) { mutableStateOf<TrainingSafety?>(null) }
    val safety = checkedAgain ?: data?.safety
    val canStart = safety?.canStart(activity) == true &&
        (allowLightWalk || safety.intensityCap != TaskIntensity.Light)
    val resuming = resumeStartedAtMillis != null
    var selected by remember(candidates, previousPreId) {
        mutableStateOf(previousPreId ?: candidates.firstOrNull()?.bpReadingId)
    }
    var affirmed by remember(activity, safety) { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Keep controls scrollable with the full warnings at 200% text scale.
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(AppSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Icon(Icons.Filled.Warning, null, tint = LocalSilverBpColors.current.caution)
                    Text(stringResource(R.string.training_gate_title), style = MaterialTheme.typography.titleLarge)
                }
                if (safety == null) Text(stringResource(R.string.training_safety_checking))
                safety?.reasonRes?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
                if (safety?.intensityCap == TaskIntensity.Light) {
                    Text(stringResource(R.string.training_light_only), style = MaterialTheme.typography.titleMedium)
                }
                if (safety != TrainingSafety.Emergency) {
                    Text(stringResource(R.string.training_warning_emergency), style = MaterialTheme.typography.bodyLarge)
                }
                Text(stringResource(R.string.training_disclaimer), style = MaterialTheme.typography.bodyMedium)

                if (canStart && (!resuming || activity == null)) {
                    Text(
                        stringResource(
                            if (resuming) R.string.strength_resume_bp_hint else R.string.bpworkout_gate_hint,
                            WorkoutBpComparisonEngine.WINDOW_MINUTES,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (candidates.isEmpty()) Text(stringResource(R.string.bpworkout_no_candidates))
                    Column(Modifier.selectableGroup()) {
                        candidates.forEach { value ->
                            val checked = selected == value.bpReadingId
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                                    .selectable(checked, role = Role.RadioButton, onClick = { selected = value.bpReadingId }),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                            ) {
                                RadioButton(selected = checked, onClick = null)
                                Column { WorkoutBpReading(value) }
                            }
                        }
                    }
                }
                if (canStart) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                            .toggleable(affirmed, role = Role.Checkbox) { affirmed = it },
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(affirmed, onCheckedChange = null)
                        Text(stringResource(R.string.training_confirm_safe))
                    }
                    ExpressivePrimaryButton(
                        text = stringResource(if (resuming) R.string.exercise_resume else R.string.bpworkout_gate_start),
                        enabled = affirmed && !checking,
                        fillWidth = true,
                        onClick = {
                            if (!checking) {
                                checking = true
                                scope.launch {
                                    if (beforeAuthorize()) {
                                        checkedAgain = coordinator.authorize(activity, safety) { onProceed(it, selected) }
                                    }
                                    checking = false
                                }
                            }
                        },
                    )
                }
                if (safety != TrainingSafety.Emergency) {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.bpworkout_gate_measure),
                        fillWidth = true,
                        enabled = !checking,
                        onClick = onMeasure,
                    )
                }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)) {
                    Text(stringResource(R.string.bpworkout_gate_cancel))
                }
            }
        }
    }
}
