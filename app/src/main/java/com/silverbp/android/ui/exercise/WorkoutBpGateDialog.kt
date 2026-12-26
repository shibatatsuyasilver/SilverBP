package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.WorkoutBpGate
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.first

/**
 * Reads the last 24 h of BP and asks the engine whether a workout may start.
 * Conservative by construction (see [CoachEngine.shouldAllowWorkout]): no data
 * yields [WorkoutBpGate.Caution], never a silent allow.
 */
suspend fun evaluateWorkoutBpGate(): WorkoutBpGate {
    val now = Instant.now()
    val from = now.minus(24, ChronoUnit.HOURS)
    // Workout gate is owner-only in Phase 1 (exercise isn't member-scoped).
    val ownerId = ServiceLocator.memberRepository.ownerId()
    val recent = ServiceLocator.bpRepository.observeRange(ownerId, from, now).first()
    return CoachEngine.shouldAllowWorkout(recent, now)
}

/**
 * Small reusable pre-workout gate dialog. [gate] is the engine verdict:
 *  - [WorkoutBpGate.Block]   → warn; only a de-emphasised "仍要開始" can proceed.
 *  - [WorkoutBpGate.Caution] → surface the reason; a clear "開始" proceeds.
 *  - [WorkoutBpGate.Allow]   → never reaches here (caller starts directly).
 *
 * [onMeasure] lets the user go measure BP first; [onProceed] starts the session.
 */
@Composable
fun WorkoutBpGateDialog(
    gate: WorkoutBpGate,
    onProceed: () -> Unit,
    onMeasure: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isBlock = gate is WorkoutBpGate.Block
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
        text = { gate.reasonRes?.let { Text(stringResource(it)) } },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onMeasure, modifier = Modifier.heightIn(min = AppSpacing.buttonHeight)) {
                    Text(stringResource(R.string.bpworkout_gate_measure))
                }
                if (isBlock) {
                    // De-emphasise "start anyway" for a crisis-level reading.
                    TextButton(onClick = onProceed) {
                        Text(stringResource(R.string.bpworkout_gate_start_anyway))
                    }
                } else {
                    OutlinedButton(onClick = onProceed) {
                        Text(stringResource(R.string.bpworkout_gate_start))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.bpworkout_gate_cancel))
            }
        },
    )
}

/**
 * Post-workout BP affordance for the summary screens. When a recent reading
 * exists it is auto-linked on save (see the summary ViewModels) and this card
 * confirms the link; otherwise it offers a "量運動後血壓" button.
 */
@Composable
fun PostWorkoutBpCard(
    hasRecentPostBp: Boolean,
    onMeasureBp: () -> Unit,
) {
    if (hasRecentPostBp) {
        ReadingStatusLabel(
            text = stringResource(R.string.bpworkout_post_linked),
            status = ReadingStatus.Normal,
            pill = true,
        )
    } else {
        ExpressiveSecondaryButton(
            text = stringResource(R.string.bpworkout_post_measure),
            onClick = onMeasureBp,
            icon = Icons.Filled.FavoriteBorder,
            fillWidth = true,
        )
    }
}
