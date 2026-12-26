package com.silverbp.android.strength

import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateAdherenceCalculatorTest {
    private val a = ExerciseCatalogItem("a", "A", BodyPart.UpperBody, emptyList(), "")
    private val b = a.copy(id = "b")
    private val plans = listOf(
        WorkoutTemplateExercise(exerciseId = a.id, plannedSets = 2),
        WorkoutTemplateExercise(exerciseId = b.id, plannedSets = 1, orderIndex = 1),
    )
    private val session = StrengthWorkoutSession(
        "s", 1L, 10L, templateId = "t", templateNameSnapshot = "Snapshot",
        difficulty = DifficultyFeedback.JustRight,
        items = listOf(
            a to listOf(
                SetLog("a1", "a", 1, 5, 2.5, true),
                SetLog("a2", "a", 2, 10, 3.0, true),
                SetLog("a3", "a", 3, 10, null, true),
            ),
            b to listOf(
                SetLog("b1", "b", 1, 4, 8.0, isCompleted = false),
                SetLog("b2", "b", 2, 4, 8.0, isCompleted = true, skipped = true),
            ),
        ),
        plannedSnapshotJson = PlannedWorkoutSnapshot.encode(plans),
    )

    @Test
    fun partialCompletionCreditsOnlyTheTargetForEachExerciseAndCountsAllActualVolume() {
        val result = TemplateAdherenceCalculator.calculate(session)
        assertEquals(3, result.completedSets)
        assertEquals(3, result.plannedSets)
        assertEquals(67, result.completionPercent)
        assertEquals(1, result.exercisesCompleted)
        assertEquals(2, result.plannedExercises)
        assertEquals(42.5, result.volumeKg, 0.0)
        assertEquals(DifficultyFeedback.JustRight, result.difficulty)
        assertEquals("Snapshot", result.templateNameSnapshot)
    }

    @Test
    fun noPlanNeverDividesByZeroOrInfersAdherenceFromAnUnrelatedTemplate() {
        val result = TemplateAdherenceCalculator.calculate(
            session.copy(plannedSnapshotJson = null, plannedSetsTotal = 0),
        )
        assertEquals(0, result.completionPercent)
        assertEquals(3, result.completedSets)
    }

    @Test
    fun historyWeightsByTotalPlannedSetsAndUsesEachHistoricalSnapshot() {
        val second = session.copy(
            id = "s2", endedAt = 20L, templateNameSnapshot = "Renamed", plannedSetsTotal = 1,
            plannedSnapshotJson = PlannedWorkoutSnapshot.encode(listOf(plans.first().copy(plannedSets = 1))),
        )
        val history = TemplateAdherenceCalculator.history(listOf(session, second))
        assertEquals(listOf("Renamed", "Snapshot"), history.sessions.map { it.templateNameSnapshot })
        assertEquals(100, history.sessions.first().completionPercent)
        assertEquals(4, history.plannedSets)
        assertEquals(6, history.completedSets)
        assertEquals(75, history.completionPercent)
        assertEquals(85.0, history.volumeKg, 0.0)
    }

    @Test
    fun roundingNeverTurnsAnIncompleteHistoryIntoFullAdherence() {
        val result = TemplateAdherenceCalculator.calculate(session)
        val history = TemplateHistory(listOf(result.copy(plannedSets = 200, completedSets = 199, creditedSets = 199)))
        assertEquals(99, history.completionPercent)
    }
}
