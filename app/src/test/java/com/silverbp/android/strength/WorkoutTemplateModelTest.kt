package com.silverbp.android.strength

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutTemplateModelTest {
    private val item = WorkoutTemplateExercise(exerciseId = "a")
    private val template = WorkoutTemplate(name = "Routine", exercises = listOf(item))

    @Test
    fun requiresNameAndDistinctExercises() {
        assertTrue(template.isValid())
        assertFalse(template.copy(name = "  ").isValid())
        assertFalse(template.copy(exercises = emptyList()).isValid())
        assertFalse(template.copy(exercises = listOf(item, item.copy(id = "other"))).isValid())
        assertFalse(template.copy(exercises = listOf(item, item.copy(exerciseId = "b"))).isValid())
        assertFalse(item.copy(exerciseId = "").isValid())
        assertFalse(item.copy(orderIndex = -1).isValid())
    }

    @Test
    fun boundsAndBodyweight() {
        assertTrue(item.copy(plannedSets = 1, plannedReps = 1, restSeconds = 30).isValid())
        assertTrue(item.copy(plannedSets = 20, plannedReps = 100, plannedWeightKg = 1000.0, restSeconds = 300).isValid())
        for (sets in listOf(0, 21)) assertFalse(item.copy(plannedSets = sets).isValid())
        for (reps in listOf(0, 101)) assertFalse(item.copy(plannedReps = reps).isValid())
        for (kg in listOf(-1.0, 1000.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFalse(item.copy(plannedWeightKg = kg).isValid())
        }
        for (seconds in listOf(29, 301)) {
            assertFalse(item.copy(restSeconds = seconds).isValid())
            assertFalse(template.copy(defaultRestSeconds = seconds).isValid())
        }
    }

    @Test
    fun orderedTargetsSurviveSnapshotAndInvalidDataIsIgnored() {
        val extra = WorkoutTemplateExercise(exerciseId = "b", orderIndex = 2, plannedSets = 4, restSeconds = 90)
        val plan = template.copy(exercises = listOf(extra, item))
        assertEquals(listOf(item, extra), plan.orderedExercises)
        assertEquals(7, plan.plannedSetsTotal)
        val snapshot = PlannedWorkoutSnapshot.encode(plan.exercises)
        assertEquals(plan.orderedExercises, PlannedWorkoutSnapshot.decode(snapshot))
        assertTrue(PlannedWorkoutSnapshot.decode(null).isEmpty())
        assertTrue(PlannedWorkoutSnapshot.decode("broken").isEmpty())
    }
}
