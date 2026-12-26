package com.silverbp.android.training

import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthWorkoutSession

internal object StrengthVolumeCalculator {
    fun effective(set: SetLog) = set.isCompleted && !set.skipped && set.reps > 0

    data class Volume(val exercises: List<ExerciseVolume>, val muscleGroups: Map<String, Int>) {
        val tonnageKg: Double? = exercises.mapNotNull { it.tonnageKg }.takeIf { it.isNotEmpty() }?.sum()
    }

    fun total(workouts: List<StrengthWorkoutSession>): Volume {
        val groups = mutableMapOf<String, Int>()
        val exercises = workouts.flatMap { it.items }.groupBy { it.first.id }.map { (id, rows) ->
            val item = rows.first().first
            val sets = rows.flatMap { it.second }
            val completed = sets.filter(::effective)
            // An exercise can work several groups. Each group gets credit once per effective set.
            if (completed.isNotEmpty()) {
                for (group in item.muscleGroups.distinct()) {
                    groups[group] = groups.getOrDefault(group, 0) + completed.size
                }
            }
            val loads = completed.mapNotNull { set ->
                set.weightKg?.times(set.reps)?.takeIf { it.isFinite() && it > 0 }
            }
            ExerciseVolume(
                exerciseId = id,
                name = item.name,
                effectiveSets = completed.size,
                reps = completed.sumOf { it.reps },
                tonnageKg = loads.takeIf { it.isNotEmpty() }?.sum(),
                skippedSets = sets.count { it.skipped },
            )
        }
        return Volume(exercises.sortedByDescending { it.effectiveSets }, groups)
    }
}
