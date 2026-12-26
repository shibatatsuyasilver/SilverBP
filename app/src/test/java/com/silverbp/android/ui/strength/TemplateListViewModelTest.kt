package com.silverbp.android.ui.strength

import com.silverbp.android.R
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.strength.FakeWorkoutTemplateDao
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeLibraryDao
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeStrengthDao
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateExercise
import com.silverbp.android.strength.WorkoutTemplateRepository
import com.silverbp.android.strength.SetLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal class TemplateViewModelFixture {
    val catalog = StrengthSeed.items.take(3)
    val ids = catalog.map { it.id }
    val saved = WorkoutTemplate(
        name = "Routine",
        defaultRestSeconds = 90,
        exercises = ids.take(2).mapIndexed { index, id ->
            WorkoutTemplateExercise(exerciseId = id, orderIndex = index, plannedSets = 2)
        },
    )
    private val templates = FakeWorkoutTemplateDao()
    private val workouts = FakeStrengthDao(templates)
    val repo = WorkoutTemplateRepository(templates, StrengthWorkoutRepository(workouts, FakeLibraryDao(), localize = { it }))

    suspend fun seedHistory() {
        repo.save(saved)
        val store = StrengthWorkoutLiveStore()
        check(store.start(saved, catalog, startedAtMillis = 1L))
        store.logSet(ids.first(), SetLog("s", ids.first(), 1, 8, 12.5, isCompleted = true))
        val session = requireNotNull(store.snapshotAndFinish(100L))
        workouts.insertSessionWithSets(
            session.toEntity(100L, 100L),
            session.items.flatMap { (_, sets) -> sets.map { it.toEntity(session.id, 100L) } },
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TemplateListViewModelTest {
    private val data = TemplateViewModelFixture()
    private val live = StrengthWorkoutLiveStore()
    private fun model(gate: TrainingSafety = TrainingSafety.Allow) =
        TemplateListViewModel(data.repo, live, safety = { gate }) { data.catalog }

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun listShowsHistoricalTargetsAndManagesCopies() = runTest {
        data.seedHistory()
        val vm = model()
        val state = vm.state.first { !it.loading }
        assertEquals(data.saved.id, state.templates.single().id)
        val history = state.history.getValue(data.saved.id)
        assertEquals(25, history.completionPercent)
        assertEquals(100L, history.sessions.single().endedAt)
        vm.duplicate(data.saved.id, "Copy")
        runCurrent()
        assertEquals(2, data.repo.observeAll().first().size)
        vm.delete(data.saved.id)
        runCurrent()
        assertEquals("Copy", data.repo.observeAll().first().single().name)
        assertEquals(1, data.repo.history(data.saved.id).sessions.size)
    }

    @Test fun newSafetyRestrictionsApplyToTemplatesAndRepeatAfterCatalogLoads() = runTest {
        data.seedHistory()
        for (safety in TrainingSafety.entries.filter { it != TrainingSafety.Allow }) {
            val vm = model(safety)
            assertFalse(vm.start(data.saved.id, null))
            assertFalse(vm.start(null, null))
            assertNull(live.flow.value)
            assertEquals(safety.reasonRes, vm.notice.value)
        }
    }

    @Test fun templateStartForwardsBpAndWillNotOverwriteAnotherWorkout() = runTest {
        data.repo.save(data.saved)
        val vm = model()
        assertTrue(vm.start(data.saved.id, "before"))
        val workout = requireNotNull(live.flow.value)
        assertEquals("before", workout.preBpReadingId)
        assertEquals(data.saved.id, workout.templateId)
        assertEquals(data.ids.take(2), workout.exercises.map { it.exercise.id })
        assertFalse(vm.start(data.saved.id, null))
        assertEquals(workout, live.flow.value)
    }

    @Test fun repeatUsesCompletedSetsAsANewPlanEvenAfterTemplateDeletion() = runTest {
        val vm = model()
        assertFalse(vm.start(null, null))
        assertEquals(R.string.template_no_workout, vm.notice.value)
        vm.noticeShown()
        data.seedHistory()
        data.repo.delete(data.saved.id)
        assertTrue(vm.start(null, "latest"))
        val workout = requireNotNull(live.flow.value)
        assertNull(workout.templateId)
        assertEquals("latest", workout.preBpReadingId)
        val plan = requireNotNull(workout.exercises.single().plan)
        assertEquals(1, plan.plannedSets)
        assertEquals(8, plan.plannedReps)
        assertEquals(12.5, requireNotNull(plan.plannedWeightKg), 0.0)
        assertEquals(90, plan.restSeconds)
    }
}
