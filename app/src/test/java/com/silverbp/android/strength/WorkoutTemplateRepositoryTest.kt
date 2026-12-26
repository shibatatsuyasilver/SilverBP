package com.silverbp.android.strength

import com.silverbp.android.core.db.toEntity
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeLibraryDao
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeStrengthDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutTemplateRepositoryTest {
    private val templates = FakeWorkoutTemplateDao()
    private val catalog = FakeLibraryDao()
    private val sessions = FakeStrengthDao(templates)
    private val workouts = StrengthWorkoutRepository(sessions, catalog, localize = { it })
    private var clock = 100L
    private val repo = WorkoutTemplateRepository(templates, workouts) { clock++ }

    private val a = ExerciseCatalogItem("a", "A", BodyPart.UpperBody, emptyList(), "")
    private val b = a.copy(id = "b", name = "B")
    private val plan = WorkoutTemplate(
        id = "t", name = "Original", createdAt = 1L,
        exercises = listOf(
            WorkoutTemplateExercise(exerciseId = b.id, orderIndex = 2, plannedSets = 1),
            WorkoutTemplateExercise(exerciseId = a.id, orderIndex = 1, plannedSets = 1, restSeconds = 90),
        ),
    )

    private fun session(id: String, start: Long, reps: Int, linked: Boolean = true) =
        StrengthWorkoutSession(
            id, start, start + 1,
            items = listOf(
                b to listOf(SetLog("$id-b", "b", 1, 10, null, true)),
                a to listOf(
                    SetLog("$id-a1", "a", 1, reps, 5.0, true),
                    SetLog("$id-a2", "a", 2, 20, 10.0, true, skipped = true),
                ),
            ),
            templateId = plan.id.takeIf { linked },
            templateNameSnapshot = plan.name.takeIf { linked },
            plannedSetsTotal = 2,
            plannedExercisesCount = 2,
            plannedSnapshotJson = PlannedWorkoutSnapshot.encode(plan.exercises),
        )

    @Test
    fun saveReorderDuplicateDeletePreservesUsedSessionAndItsTargets() = runTest {
        val saved = repo.save(plan)
        assertEquals(listOf("a", "b"), saved.exercises.map { it.exerciseId })
        assertEquals(listOf(0, 1), saved.exercises.map { it.orderIndex })
        assertTrue(saved.exercises.all { it.templateId == saved.id })
        assertEquals(saved, repo.get(saved.id))
        workouts.upsert(session("s", 2, 5))
        val edited = repo.save(
            saved.copy(
                name = "Edited",
                exercises = saved.exercises.reversed().mapIndexed { index, ex ->
                    ex.copy(orderIndex = index, plannedSets = 4)
                },
            ),
        )
        assertEquals(3L, edited.lastUsedAt)
        assertEquals(listOf("b", "a"), edited.exercises.map { it.exerciseId })
        assertEquals(8, edited.plannedSetsTotal)
        val duplicate = requireNotNull(repo.duplicate(saved.id, "Copy"))
        assertNotEquals(edited.id, duplicate.id)
        assertTrue(duplicate.exercises.none { ex -> edited.exercises.any { it.id == ex.id } })
        assertTrue(duplicate.exercises.all { it.templateId == duplicate.id })
        assertNull(duplicate.lastUsedAt)
        assertEquals(listOf(edited, duplicate), repo.observeAll().first())

        repo.delete(plan.id)
        assertNull(repo.get(plan.id))
        assertEquals(listOf(duplicate), repo.observeAll().first())
        val history = repo.history(plan.id)
        assertEquals("Original", history.sessions.single().templateNameSnapshot)
        assertEquals(2, history.plannedSets)
        assertEquals(100, history.completionPercent)
        assertEquals(25.0, history.volumeKg, 0.0)
        assertEquals(history, repo.observeHistory().first()[plan.id])
        assertEquals(plan.id, workouts.observeAllSessions().first().single().templateId)
    }

    @Test
    fun prefillPrefersMostRecentMatchingSessionThenGlobalExerciseAndKeepsTargets() = runTest {
        assertNull(repo.repeatLastWorkout())
        val saved = repo.save(plan)
        val matching = session("s1", 10, 9)
        workouts.upsert(matching.copy(items = matching.items.filter { it.first.id == "a" }))
        workouts.upsert(session("s2", 20, 4, linked = false))
        // Saving an empty attempt must not displace the most recent completed template workout.
        workouts.upsert(session("empty", 30, 1).copy(items = emptyList()))
        val draft = saved.copy(exercises = saved.exercises.map { it.copy(plannedReps = 1, plannedWeightKg = 2.0) })
        val applied = repo.applyLastWorkout(draft)
        assertEquals(listOf(9, 10), applied.exercises.map { it.plannedReps })
        assertEquals(listOf(5.0, null), applied.exercises.map { it.plannedWeightKg })
        assertEquals(90, applied.exercises.first().restSeconds)
        assertEquals(2, applied.plannedSetsTotal)
        assertEquals(saved.exercises, repo.get(saved.id)?.exercises)
        val repeated = requireNotNull(repo.repeatLastWorkout())
        assertEquals(listOf("a", "b"), repeated.exercises.map { it.exerciseId })
        assertEquals(listOf(4, 10), repeated.exercises.map { it.plannedReps })
        assertEquals(2, repeated.plannedSetsTotal)
        assertEquals(90, repeated.exercises.first().restSeconds)
    }

    @Test
    fun batchRangeIsHalfOpenAndUsesOnlyOneCatalogRead() = runTest {
        catalog.upsertAll(listOf(a.toEntity(1, 2), b.toEntity(1, 2)))
        for (n in 1..4) workouts.upsert(session("s$n", n.toLong(), n))
        val rows = workouts.sessionsWithSets(2, 4)
        assertEquals(listOf("s3", "s2"), rows.map { it.id })
        assertEquals(listOf(a, b), rows.first().items.map { it.first })
        assertEquals(listOf(1, 2), rows.first().items.first().second.map { it.setNumber })
        assertEquals(plan.plannedSetsTotal, rows.first().plannedSetsTotal)
        assertEquals(1, sessions.batchReads)
        assertEquals(0, sessions.singleReads)
        assertEquals(1, catalog.reads)
    }
}
