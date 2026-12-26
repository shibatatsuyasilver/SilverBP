package com.silverbp.android.ui.strength

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.StrengthRunState
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.WorkoutBpGateDialog
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
fun StrengthRecoveryCard(
    onStartStrengthSession: () -> Unit,
    onMeasureBp: () -> Unit,
    onDiscard: () -> Unit = {},
    store: StrengthWorkoutLiveStore = ServiceLocator.strengthWorkoutLiveStore,
) {
    val state by store.flow.collectAsStateWithLifecycle()
    val workout = state ?: return
    val finished = workout.runState == StrengthRunState.Finished
    var gate by rememberSaveable(workout.id) { mutableStateOf(false) }
    var discard by rememberSaveable(workout.id) { mutableStateOf(false) }
    val palette = LocalSilverBpColors.current
    StandardCard(
        title = stringResource(if (finished) R.string.strength_unsaved_title else R.string.strength_resume_title),
        titleTrailing = { Icon(Icons.Filled.History, null, tint = palette.caution) },
        accent = palette.caution,
    ) {
        val name = workout.templateNameSnapshot ?: workout.currentExercise?.exercise?.name
        name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Text(stringResource(R.string.strength_summary_total_sets, workout.completedSets))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            ExpressivePrimaryButton(
                text = stringResource(if (finished) R.string.strength_view_summary else R.string.exercise_resume),
                icon = Icons.Filled.PlayArrow,
                onClick = { if (finished) onStartStrengthSession() else gate = true },
            )
            ExpressiveSecondaryButton(
                text = stringResource(R.string.strength_summary_discard),
                onClick = { discard = true },
            )
        }
    }
    if (gate) {
        WorkoutBpGateDialog(
            resumeStartedAtMillis = workout.startedAtMillis,
            previousPreId = workout.preBpReadingId,
            onProceed = { _, preId ->
                gate = false
                store.resume(preId)
                onStartStrengthSession()
            },
            onMeasure = onMeasureBp,
            onDismiss = { gate = false },
        )
    }
    if (discard) {
        AlertDialog(
            title = { Text(stringResource(R.string.strength_discard_confirm)) },
            text = { Text(stringResource(R.string.strength_discard_explanation)) },
            onDismissRequest = { discard = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        discard = false
                        store.clear()
                        onDiscard()
                    },
                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                ) {
                    Text(stringResource(R.string.strength_summary_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { discard = false }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                    Text(stringResource(R.string.strength_resume_cancel))
                }
            },
        )
    }
}
