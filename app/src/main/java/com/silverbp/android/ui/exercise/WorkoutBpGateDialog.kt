package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.WorkoutBpGate
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Keep the original gate verdict over all recent owner readings independent of
 * which eligible reading the user chooses to pair. Refresh both after capture.
 */
@Composable
fun WorkoutBpGateDialog(
    onProceed: (preBpReadingId: String?) -> Unit,
    onMeasure: () -> Unit,
    onDismiss: () -> Unit,
    resumeStartedAtMillis: Long? = null,
    previousPreId: String? = null,
) {
    // A reading taken during a break may change the gate verdict, but can never
    // replace the pre-workout reading with a measurement after the original start.
    val data by remember(resumeStartedAtMillis) {
        observeWorkoutBpData(ServiceLocator.bpRepository, ServiceLocator.bpWorkoutAssociationRepository) { engine, readings ->
            val now = Instant.now()
            val from = now.minus(24, ChronoUnit.HOURS)
            val gate = CoachEngine.shouldAllowWorkout(readings.filter { it.timestamp in from..now }, now)
            gate to engine.preCandidates(resumeStartedAtMillis?.let(Instant::ofEpochMilli) ?: now)
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    val (gate, candidates) = data ?: return
    val isBlock = gate is WorkoutBpGate.Block
    val resuming = resumeStartedAtMillis != null
    var selected by remember(candidates, previousPreId) {
        mutableStateOf(previousPreId ?: candidates.firstOrNull()?.bpReadingId)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isBlock) R.string.bpworkout_gate_block_title
                    else R.string.bpworkout_gate_caution_title,
                ),
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                gate.reasonRes?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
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
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                Button(onClick = onMeasure, modifier = Modifier.heightIn(min = AppSpacing.buttonHeight)) {
                    Text(stringResource(R.string.bpworkout_gate_measure))
                }
                if (isBlock) {
                    TextButton(onClick = { onProceed(selected) }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                        Text(stringResource(if (resuming) R.string.strength_resume_anyway else R.string.bpworkout_gate_start_anyway))
                    }
                } else {
                    OutlinedButton(onClick = { onProceed(selected) }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                        Text(stringResource(if (resuming) R.string.exercise_resume else R.string.bpworkout_gate_start))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.bpworkout_gate_cancel))
            }
        },
    )
}
