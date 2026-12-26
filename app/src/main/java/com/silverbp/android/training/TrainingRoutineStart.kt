package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.WorkoutTemplate

/** Only the name may come from the live template. Edits and deletion cannot change accepted targets. */
internal fun StrengthWorkoutLiveStore.startScheduled(
    clearance: WorkoutStartCoordinator.Clearance,
    task: TrainingTaskDetailEntity,
    catalog: List<ExerciseCatalogItem>,
    name: String,
    preBpReadingId: String?,
): Boolean {
    if (clearance.activity != null || task.trainingTypeRaw != "strength" || task.statusRaw != "planned") return false
    val exercises = PlannedWorkoutSnapshot.decode(task.exercisePlanJson)
    if (exercises.size < 2 || exercises.sumOf { it.plannedSets } != task.targetSets) return false
    val id = task.workoutTemplateId
        ?: return startPlanned(exercises, catalog, preBpReadingId = preBpReadingId)
    val routine = WorkoutTemplate(id = id, name = name, exercises = exercises)
    return start(routine, catalog, preBpReadingId = preBpReadingId)
}
