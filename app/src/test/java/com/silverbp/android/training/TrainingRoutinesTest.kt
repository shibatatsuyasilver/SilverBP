package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.settings.ExperienceLevel.Advanced
import com.silverbp.android.settings.ExperienceLevel.Intermediate
import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutSession
import com.silverbp.android.strength.WorkoutTemplate
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingRoutinesTest {
    private val profile = TrainingProfileEntity(
        ownerId = "me", autoProgressionEnabled = true, equipmentJson = """["dumbbell"]""",
    )
    private val catalog = StrengthSeed.items
    private val template = WorkoutTemplate(
        id = "saved", name = "A", defaultRestSeconds = 90,
        exercises = listOf("st_biceps_curl", "st_goblet_squat").mapIndexed { i, id ->
            PlannedStrengthExercise(
                id = "item-$i", templateId = "saved", exerciseId = id,
                orderIndex = i, plannedSets = 2, plannedReps = 12, plannedWeightKg = 10.0,
            )
        }.reversed(),
    )

    private fun TrainingRoutine.task() = TrainingTaskDetailEntity(
        taskId = "task", trainingWeekId = "week", effectiveDate = "2026-12-21",
        trainingTypeRaw = "strength", workoutTemplateId = templateId,
        exercisePlanJson = snapshot, targetMinutes = minutes, targetSets = sets, updatedAt = 0,
    )

    private fun attempt(id: Int, items: List<PlannedStrengthExercise>, skipped: Boolean = false) =
        StrengthWorkoutSession(
            id = "workout-$id", startedAt = id * 1000L, endedAt = id * 1000L + 500L,
            items = items.map { plan ->
                catalog.first { it.id == plan.exerciseId } to List(plan.plannedSets) { index ->
                    SetLog(
                        "set-${plan.id}-$index", plan.exerciseId, index + 1, plan.plannedReps,
                        weightKg = plan.plannedWeightKg, isCompleted = true, skipped = skipped,
                    )
                }
            },
        )

    @Test fun templateOrderAndRestAreFrozenAndCountTowardsBudget() {
        val selector = TrainingRoutines(listOf(template))
        val plan = requireNotNull(selector.plan(profile, Intermediate, sets = 4, minutes = 11))
        val exercises = PlannedWorkoutSnapshot.decode(plan.snapshot)
        assertEquals(template.id, plan.templateId)
        assertEquals(template.orderedExercises.map { it.exerciseId }, exercises.map { it.exerciseId })
        assertTrue(exercises.all { it.restSeconds == 90 && it.plannedWeightKg == null })
        assertTrue(plan.minutes <= 11 && plan.sets == 3)
        assertTrue(plan == selector.plan(profile, Intermediate, sets = 4, minutes = 11))
        assertNull(selector.plan(profile, Intermediate, sets = 2, minutes = 6))
        // Shorter than even the template's two-set minimum. A generated routine can fit.
        val brief = requireNotNull(selector.plan(profile, Intermediate, sets = 2, minutes = 7))
        assertNull(brief.templateId)
        assertTrue(brief.minutes <= 7 && brief.sets == 2)
    }

    @Test fun excludesUnavailableEquipmentAndExcludedExercisesEvenOnRegeneration() {
        val selector = TrainingRoutines(listOf(template))
        val original = requireNotNull(selector.plan(profile, Intermediate, 4, 20))
        val restricted = profile.copy(
            equipmentJson = "[]", excludedExerciseIdsJson = """["st_dead_bug"]""", gentleMode = true,
        )
        val next = requireNotNull(selector.plan(restricted, Intermediate, 4, 20, previous = original.task()))
        assertNull(next.templateId)
        val moves = PlannedWorkoutSnapshot.decode(next.snapshot)
        assertEquals(setOf("st_glute_bridge", "st_calf_raise"), moves.map { it.exerciseId }.toSet())
        assertTrue(moves.all { it.plannedSets == 1 && it.plannedWeightKg == null })
        assertNull(selector.plan(profile.copy(excludedExerciseIdsJson = "{"), Intermediate, 4, 20))
        assertNull(TrainingRoutines(library = emptyList()).plan(profile, Intermediate, 4, 20))
    }

    @Test fun increasesRepetitionsWithinLimitWithoutChangingSetsOrLoad() {
        val base = requireNotNull(TrainingRoutines().plan(profile, Intermediate, 8, 30))
        val items = PlannedWorkoutSnapshot.decode(base.snapshot)
        val selector = TrainingRoutines(history = listOf(attempt(1, items)))
        val next = requireNotNull(selector.plan(profile, Intermediate, 8, 30, previous = base.task(), progressPercent = 5.0))
        assertTrue(next.progressed)
        val changed = PlannedWorkoutSnapshot.decode(next.snapshot)
        assertTrue(items.zip(changed).all { (a, b) -> a == b.copy(plannedReps = a.plannedReps) })
        fun reps(list: List<PlannedStrengthExercise>) = list.sumOf { it.plannedSets * it.plannedReps }
        assertTrue((100.0 * reps(changed) / reps(items) - 100) in 2.5..5.0)
        val reduced = selector.plan(profile, Intermediate, 6, 30, previous = base.task(), progressPercent = 5.0, reducing = true)
        assertFalse(requireNotNull(reduced).progressed)
        assertTrue(reduced.sets <= 6)
        val skipped = TrainingRoutines(history = listOf(attempt(2, items, skipped = true)))
        assertFalse(requireNotNull(skipped.plan(profile, Intermediate, 8, 30, previous = base.task(), progressPercent = 5.0)).progressed)
    }

    @Test fun loadingRequiresTwoDistinctCompletedAttemptsAtCeilingAndAFeasibleIncrement() {
        val first = attempt(1, template.exercises)
        val second = attempt(2, template.exercises)
        val baseline = requireNotNull(TrainingRoutines(listOf(template), history = listOf(first))
            .plan(profile, Intermediate, 4, 20))
        fun next(history: List<StrengthWorkoutSession>, limit: Double = 5.0) = requireNotNull(
            TrainingRoutines(history = history).plan(
                profile, Intermediate, 4, 20, previous = baseline.task(), progressPercent = limit,
            ),
        )
        assertFalse(next(listOf(first, first)).progressed)
        assertFalse(next(listOf(first, second), 3.0).progressed)
        val progressed = next(listOf(first, second))
        assertTrue(progressed.progressed)
        assertTrue(PlannedWorkoutSnapshot.decode(progressed.snapshot).all {
            it.plannedWeightKg == 10.5 && it.plannedSets == 2 && it.plannedReps == 12
        })
    }

    @Test fun advancedRoutineAllowsASmallStepOnlyWithComparableTraining() {
        val initial = requireNotNull(TrainingRoutines().plan(profile, Advanced, 8, 20))
        val workout = attempt(1, PlannedWorkoutSnapshot.decode(initial.snapshot))
        fun next(active: Boolean, attempts: List<StrengthWorkoutSession>) = requireNotNull(
            TrainingRoutines(history = attempts).plan(
                profile.copy(autoProgressionEnabled = active), Advanced, 8, 20,
                previous = initial.task(), progressPercent = 3.0,
            ),
        )
        assertFalse(next(false, listOf(workout)).progressed)
        assertFalse(next(true, emptyList()).progressed)
        assertTrue(next(true, listOf(workout)).progressPercent in 2.5..3.0)
    }

    @Test fun liveGateLaunchesFrozenTemplateOrAdHocSnapshotAndRetainsPreMeasurement() = runTest {
        val frozen = requireNotNull(TrainingRoutines(listOf(template)).plan(profile, Intermediate, 4, 20))
        val adHoc = requireNotNull(TrainingRoutines().plan(profile, Intermediate, 4, 20))
        var verdict = TrainingSafety.Caution
        val coordinator = WorkoutStartCoordinator({ flowOf(Unit) }) { verdict }
        for (plan in listOf(frozen, adHoc)) {
            val store = StrengthWorkoutLiveStore(now = { 1000 })
            verdict = TrainingSafety.Caution
            coordinator.authorize(null, TrainingSafety.Allow) { error("Stale verdict allowed strength") }
            coordinator.authorize(null, verdict) { error("Light-only verdict allowed strength") }
            verdict = TrainingSafety.Allow
            coordinator.authorize(ActivityKind.Walking, verdict) {
                assertFalse(store.startScheduled(it, plan.task(), catalog, "A", null))
            }
            coordinator.authorize(null, verdict) {
                assertFalse(store.startScheduled(it, plan.task().copy(statusRaw = "completed"), catalog, "A", null))
                assertFalse(store.startScheduled(it, plan.task().copy(exercisePlanJson = "["), catalog, "A", null))
                assertTrue(store.startScheduled(it, plan.task(), catalog, "A", "pre"))
                assertFalse(store.startScheduled(it, plan.task(), catalog, "A", "other"))
            }
            assertEquals("pre", store.flow.value?.preBpReadingId)
            val session = requireNotNull(store.snapshotAndFinish(2000))
            assertEquals(plan.templateId, session.templateId)
            assertTrue(session.plannedSnapshotJson == plan.snapshot)
        }
    }
}
