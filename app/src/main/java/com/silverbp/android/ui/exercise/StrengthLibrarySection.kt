package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.strength.LibraryScreen
import com.silverbp.android.ui.strength.StrengthExerciseDetailScreen
import com.silverbp.android.ui.strength.StrengthRecoveryCard
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun StrengthEntry(
    onOpenTemplates: () -> Unit,
    onStartStrengthSession: () -> Unit,
    onMeasureBp: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        StrengthRecoveryCard(onStartStrengthSession, onMeasureBp)
        ExpressivePrimaryButton(
            text = stringResource(R.string.strength_templates_title),
            icon = Icons.Filled.FitnessCenter,
            fillWidth = true,
            onClick = onOpenTemplates,
        )
    }
}

@Composable
fun StrengthLibrarySection(
    onOpenTemplates: () -> Unit,
    onStartStrengthSession: () -> Unit,
    onMeasureBp: () -> Unit,
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingStart by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val store = ServiceLocator.strengthWorkoutLiveStore
    val live by store.flow.collectAsStateWithLifecycle()
    val current = selectedId
    if (current == null) {
        LibraryScreen(
            onOpenDetail = { selectedId = it },
            header = { StrengthEntry(onOpenTemplates, onStartStrengthSession, onMeasureBp) },
        )
    } else {
        StrengthExerciseDetailScreen(
            exerciseId = current,
            onBack = { selectedId = null },
            onStartWorkout = { pendingStart = it },
            activeWorkout = if (live == null) null else {
                { StrengthRecoveryCard(onStartStrengthSession, onMeasureBp) }
            },
        )
    }
    val exerciseId = pendingStart ?: return
    if (live == null) {
        WorkoutBpGateDialog(
            onProceed = { _, preId ->
                pendingStart = null
                scope.launch {
                    val item = ServiceLocator.exerciseLibraryRepository.observeAll().first()
                        .firstOrNull { it.id == exerciseId } ?: return@launch
                    // Catalog loading may suspend long enough for a new measurement.
                    if (!ServiceLocator.workoutStartCoordinator.current().canStart(null)) {
                        pendingStart = exerciseId
                    } else if (store.start(item, preBpReadingId = preId)) onStartStrengthSession()
                }
            },
            onMeasure = onMeasureBp,
            onDismiss = { pendingStart = null },
        )
    }
}
