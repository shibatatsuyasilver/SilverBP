package com.silverbp.android.strength

import kotlin.math.roundToInt

data class SessionAdherence(
    val sessionId: String,
    val endedAt: Long,
    val templateNameSnapshot: String?,
    val difficulty: DifficultyFeedback?,
    val completedSets: Int,
    val plannedSets: Int,
    val creditedSets: Int,
    val exercisesCompleted: Int,
    val plannedExercises: Int,
    val volumeKg: Double,
) {
    val completionPercent: Int get() = percentage(creditedSets, plannedSets)
}

data class TemplateHistory(val sessions: List<SessionAdherence>) {
    val completedSets = sessions.sumOf { it.completedSets }
    val plannedSets = sessions.sumOf { it.plannedSets }
    val completionPercent = percentage(sessions.sumOf { it.creditedSets }, plannedSets)
    val volumeKg = sessions.sumOf { it.volumeKg }
    val exercisesCompleted = sessions.sumOf { it.exercisesCompleted }
    val plannedExercises = sessions.sumOf { it.plannedExercises }
}

private fun percentage(completed: Int, planned: Int): Int = when {
    planned <= 0 -> 0
    completed >= planned -> 100
    // A rounded percentage drives the completion indicator. Reserve 100% for a full plan.
    else -> (100.0 * completed / planned).roundToInt().coerceIn(0, 99)
}

object TemplateAdherenceCalculator {
    /** Extra sets add volume but cannot compensate for a different skipped exercise. */
    fun calculate(session: StrengthWorkoutSession): SessionAdherence {
        val targets = PlannedWorkoutSnapshot.decode(session.plannedSnapshotJson)
        val completed = session.items.flatMap { it.second }.filter { it.isCompleted && !it.skipped }
        val counts = completed.groupingBy { it.exerciseId }.eachCount()
        val planned = (session.plannedSetsTotal ?: targets.sumOf { it.plannedSets }).coerceAtLeast(0)
        val credited = if (targets.isEmpty()) completed.size else targets.sumOf {
            minOf(counts[it.exerciseId] ?: 0, it.plannedSets)
        }
        return SessionAdherence(
            sessionId = session.id,
            endedAt = session.endedAt,
            templateNameSnapshot = session.templateNameSnapshot,
            difficulty = session.difficulty,
            completedSets = completed.size,
            plannedSets = planned,
            creditedSets = minOf(credited, planned),
            exercisesCompleted = if (targets.isEmpty()) counts.size else targets.count {
                (counts[it.exerciseId] ?: 0) >= it.plannedSets
            },
            plannedExercises = session.plannedExercisesCount ?: targets.size,
            volumeKg = completed.sumOf { (it.weightKg ?: 0.0) * it.reps },
        )
    }

    fun history(sessions: List<StrengthWorkoutSession>): TemplateHistory =
        TemplateHistory(sessions.sortedByDescending { it.endedAt }.map(::calculate))
}
