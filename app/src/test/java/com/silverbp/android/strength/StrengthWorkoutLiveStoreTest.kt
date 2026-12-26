package com.silverbp.android.strength

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the [StrengthWorkoutLiveStore.start] live-session guard.
 *
 * Regression target: start() used to unconditionally replace the live state,
 * so re-entering the strength flow silently wiped every logged set of an
 * in-progress (or Finished-but-unsaved) workout.
 */
class StrengthWorkoutLiveStoreTest {

    private val bench = ExerciseCatalogItem(
        id = "st_barbell_bench_press", name = "槓鈴臥推", bodyPart = BodyPart.UpperBody,
        muscleGroups = listOf("胸部"), description = "",
    )
    private val squat = ExerciseCatalogItem(
        id = "st_squat", name = "深蹲", bodyPart = BodyPart.LowerBody,
        muscleGroups = listOf("腿部"), description = "",
    )

    private fun set(number: Int) = SetLog(
        id = "s$number", exerciseId = bench.id, setNumber = number, reps = 10, weightKg = 50.0,
    )

    @Test
    fun `start refuses while a session is Running and keeps logged sets`() {
        val store = StrengthWorkoutLiveStore()
        assertTrue(store.start(listOf(bench), startedAtMillis = 100L))
        store.logSet(bench.id, set(1))
        val before = store.flow.value!!

        assertFalse(store.start(listOf(squat), startedAtMillis = 200L))

        val after = store.flow.value!!
        assertEquals(before, after)
        assertEquals(1, after.totalSets)
        assertEquals(StrengthRunState.Running, after.runState)
    }

    @Test
    fun `start refuses while a Finished snapshot awaits the summary`() {
        val store = StrengthWorkoutLiveStore()
        assertTrue(store.start(listOf(bench), startedAtMillis = 100L))
        store.logSet(bench.id, set(1))
        store.snapshotAndFinish(endedAtMillis = 200L)

        assertFalse(store.start(listOf(squat), startedAtMillis = 300L))

        val after = store.flow.value!!
        assertEquals(StrengthRunState.Finished, after.runState)
        assertEquals(1, after.totalSets)
    }

    @Test
    fun `clear then start begins a fresh session`() {
        val store = StrengthWorkoutLiveStore()
        assertTrue(store.start(listOf(bench), startedAtMillis = 100L))
        val firstId = store.flow.value!!.id
        store.clear()

        assertTrue(store.start(listOf(squat), startedAtMillis = 200L))

        val fresh = store.flow.value!!
        assertNotEquals(firstId, fresh.id)
        assertEquals(StrengthRunState.Running, fresh.runState)
        assertEquals(listOf(squat.id), fresh.exercises.map { it.exercise.id })
        assertEquals(0, fresh.totalSets)
    }

    @Test fun templateLaunchFreezesTheOrderAndAllTargetsEvenForUnloggedExercises() {
        val source = mutableListOf(
            WorkoutTemplateExercise(exerciseId = squat.id, orderIndex = 1, plannedSets = 2, restSeconds = 45),
            WorkoutTemplateExercise(exerciseId = bench.id, orderIndex = 0, plannedReps = 8, plannedWeightKg = 12.5),
        )
        val template = WorkoutTemplate(name = "Original", defaultRestSeconds = 90, exercises = source)
        val store = StrengthWorkoutLiveStore()
        assertTrue(store.start(template, listOf(squat, bench), 10L, "bp"))
        source.clear()
        val live = requireNotNull(store.flow.value)
        assertEquals(bench.id, live.currentExercise?.exercise?.id)
        assertEquals(5, live.plannedSetsTotal)
        assertEquals("bp", live.preBpReadingId)
        store.logSet(bench.id, set(1).copy(isCompleted = true))
        store.setCurrentIndex(1)
        store.setCurrentIndex(-1)
        assertEquals(squat.id, store.flow.value?.currentExercise?.exercise?.id)
        store.skipExercise(squat.id)
        val draft = requireNotNull(store.snapshotAndFinish(300L))
        assertEquals(template.id, draft.templateId)
        assertEquals("Original", draft.templateNameSnapshot)
        assertEquals(2, draft.plannedExercisesCount)
        assertEquals(5, draft.plannedSetsTotal)
        assertEquals(1, draft.items.size)
        val targets = PlannedWorkoutSnapshot.decode(draft.plannedSnapshotJson)
        assertEquals(listOf(bench.id, squat.id), targets.map { it.exerciseId })
        assertEquals(listOf(90, 45), targets.map { it.restSeconds })
        assertEquals(8, targets.first().plannedReps)
        assertEquals(12.5, targets.first().plannedWeightKg)
        store.logSet(bench.id, set(2))
        store.setDifficulty(DifficultyFeedback.TooEasy)
        val again = store.snapshotAndFinish(800L)
        assertEquals(draft.copy(difficulty = DifficultyFeedback.TooEasy), again)
    }

    @Test fun adHocPlansUseListOrderAndRefuseMissingOrAmbiguousExercises() {
        val catalog = listOf(bench, squat)
        val plans = listOf(squat, bench).map { PlannedStrengthExercise(exerciseId = it.id) }
        val store = StrengthWorkoutLiveStore()
        assertFalse(store.startPlanned(emptyList(), catalog))
        assertFalse(store.startPlanned(plans, listOf(bench)))
        assertFalse(store.startPlanned(plans + plans.first(), catalog))
        assertFalse(store.startPlanned(listOf(plans.first().copy(plannedSets = 0)), catalog))
        assertNull(store.flow.value)
        assertTrue(store.startPlanned(plans, catalog, 75))
        assertEquals(squat.id, store.flow.value?.currentExercise?.exercise?.id)
        val finished = requireNotNull(store.snapshotAndFinish())
        assertNull(finished.templateId)
        assertNull(finished.templateNameSnapshot)
        assertEquals(6, finished.plannedSetsTotal)
        assertEquals(listOf(75, 75), PlannedWorkoutSnapshot.decode(finished.plannedSnapshotJson).map { it.restSeconds })
        store.clear()
        assertTrue(store.start(bench, 1L, "link"))
        assertNull(store.flow.value?.plannedSetsTotal)
        assertNull(store.snapshotAndFinish(2L)?.plannedSnapshotJson)
    }

    @Test fun countdownFollowsTheClockAndIsIndependentOfExerciseSelection() {
        var now = 100L
        val store = StrengthWorkoutLiveStore { now }
        val plans = listOf(
            PlannedStrengthExercise(exerciseId = bench.id, restSeconds = 30),
            PlannedStrengthExercise(exerciseId = squat.id),
        )
        store.startPlanned(plans, listOf(bench, squat), defaultRestSeconds = 75)
        fun left() = store.flow.value?.rest?.remainingMillis(now)
        store.logSet(bench.id, set(1))
        assertNull(left())
        store.markSetComplete(bench.id, 1)
        assertEquals(30_000L, left())
        now += 1_250
        store.pauseRest()
        store.setCurrentIndex(1)
        now += 80_000
        assertEquals(28_750L, left())
        store.adjustRest(15)
        assertEquals(43_750L, left())
        store.resumeRest()
        now += 750L
        store.adjustRest(-15)
        assertEquals(28_000L, left())
        now += 28_000
        assertEquals(0L, left())
        store.expireRest()
        assertNull(left())
        store.logSet(squat.id, SetLog("a", squat.id, 1, 8, isCompleted = true))
        assertEquals(75_000L, left())
        store.markSetComplete(bench.id, 1, false)
        assertEquals(75_000L, left())
        store.skipRest()
        assertNull(left())
        store.markSetComplete(bench.id, 1)
        store.markSetComplete(bench.id, 1, false)
        assertNull(left())
    }
}
