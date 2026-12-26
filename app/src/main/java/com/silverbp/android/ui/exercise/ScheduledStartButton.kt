package com.silverbp.android.ui.exercise

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.coach.TaskIntensity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.training.startScheduled
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.strength.loadStrengthCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Both coach and schedule use this gate. Never carry authorization across permissions or DB reads. */
@Composable
internal fun ScheduledStartButton(
    task: TrainingTaskDetailEntity,
    onMeasure: () -> Unit,
    onStartExercise: () -> Unit,
    onStartStrengthSession: () -> Unit,
) {
    val activity = when (task.trainingTypeRaw) {
        "cardio" -> ActivityKind.entries.find { it.raw == task.activityKindRaw && it.isGpsTrackable } ?: return
        "strength" -> null
        else -> return
    }
    var gate by remember(task) { mutableStateOf(false) }
    var error by remember(task) { mutableStateOf(false) }
    val (permissions, request) = rememberExercisePermissionState()
    ExpressivePrimaryButton(
        text = stringResource(R.string.schedule_start),
        icon = Icons.Filled.PlayArrow,
        fillWidth = true,
        onClick = {
            error = false
            if (activity == null) gate = true else request { gate = true }
        },
    )
    if (activity != null && permissions.locationDenied && !permissions.hasFineLocation) {
        Text(stringResource(R.string.exercise_location_denied), color = MaterialTheme.colorScheme.error)
        ExpressiveSecondaryButton(
            stringResource(R.string.exercise_settings_open_app_settings), permissions::openAppSettings,
        )
    }
    if (error) Text(stringResource(R.string.schedule_start_error), color = MaterialTheme.colorScheme.error)
    if (!gate) return

    val fallbackName = stringResource(R.string.training_strength)
    var name by remember(task) { mutableStateOf(fallbackName) }
    var catalog by remember(task) { mutableStateOf<List<ExerciseCatalogItem>>(emptyList()) }
    WorkoutBpGateDialog(
        activity = activity,
        allowLightWalk = task.intensityRaw == TaskIntensity.Light.raw,
        beforeAuthorize = {
            val ready = try {
                if (activity == null) {
                    catalog = loadStrengthCatalog()
                    name = task.workoutTemplateId?.let { ServiceLocator.workoutTemplateRepository.get(it)?.name }
                        ?: fallbackName
                }
                // Keep the original live or recoverable workout until the user handles it.
                val clear = withContext(Dispatchers.IO) {
                    ServiceLocator.exerciseController.recoverableCheckpoint() == null
                }
                clear && ServiceLocator.weeklyTraining.startableTask(task.taskId) == task
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!ready) {
                gate = false
                error = true
            }
            ready
        },
        onProceed = { clearance, preId ->
            gate = false
            val strength = ServiceLocator.strengthWorkoutLiveStore
            when {
                ServiceLocator.exerciseLiveStore.flow.value != null || strength.flow.value != null -> error = true
                activity != null -> {
                    ServiceLocator.exerciseController.start(clearance, preId)
                    onStartExercise()
                }
                strength.startScheduled(clearance, task, catalog, name, preId) -> onStartStrengthSession()
                else -> error = true
            }
        },
        onDismiss = { gate = false },
        onMeasure = { gate = false; onMeasure() },
    )
}
