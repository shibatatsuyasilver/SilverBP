package com.silverbp.android.ui.strength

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

@OptIn(ExperimentalCoroutinesApi::class)
class TemplateEditorViewModelTest {
    private val data = TemplateViewModelFixture()
    private fun model() = TemplateEditorViewModel(data.repo) { data.catalog }

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun dragUsesMeasuredRowCentersAndTracksScrollWithoutMovingTheFinger() {
        var scroll = 100
        val drag = TemplateDrag { scroll }
        val ids = listOf("a", "b", "c")
        drag.centers.putAll(mapOf("a" to 200f, "b" to 420f, "c" to 750f))
        drag.handles["a"] = 160f
        drag.viewportTop = 40f
        drag.begin("a", 20f)
        drag.dy = 115f
        assertEquals(1, drag.target(ids))
        assertEquals(255f, drag.pointerY, 0f)
        scroll += 300
        assertEquals(2, drag.target(ids))
        assertEquals(255f, drag.pointerY, 0f)
        assertEquals(415f, drag.translation, 0f)
        drag.id = null
        assertEquals(-1, drag.target(ids))
    }

    @Test fun validatesAndPersistsEditedTargetsAfterReorderAndRemoval() = runTest {
        val vm = model()
        vm.load(null)
        runCurrent()
        assertFalse(vm.state.value.canSave)
        vm.setName("   ")
        vm.addExercises(data.ids + data.ids + "unknown")
        val plans = requireNotNull(vm.state.value.draft).exercises
        assertEquals(data.ids, plans.map { it.exerciseId })
        assertFalse(vm.state.value.canSave)
        vm.setName("  Morning  ")
        vm.setNotes("Notes")
        vm.setRest("")
        assertFalse(vm.state.value.canSave)
        vm.setRest("301")
        vm.save()
        runCurrent()
        assertTrue(data.repo.observeAll().first().isEmpty())
        vm.setRest("45")
        vm.move(plans.last().id, -1)
        vm.move(plans.last().id, 0)
        vm.remove(plans[1].id)
        vm.updateTargets(plans.last().copy(plannedSets = 5, plannedReps = 7, plannedWeightKg = 15.5, restSeconds = 60))
        vm.load(null) // Re-entering the screen after rotation must retain unsaved edits.
        assertTrue(vm.state.value.canSave)
        vm.save()
        vm.save()
        runCurrent()
        assertTrue(vm.state.value.saved)
        val saved = data.repo.observeAll().first().single()
        assertEquals("Morning", saved.name)
        assertEquals("Notes", saved.notes)
        assertEquals(45, saved.defaultRestSeconds)
        assertEquals(listOf(data.ids.last(), data.ids.first()), saved.exercises.map { it.exerciseId })
        assertEquals(listOf(0, 1), saved.exercises.map { it.orderIndex })
        assertEquals(8, saved.plannedSetsTotal)
        assertEquals(60, saved.exercises.first().restSeconds)
        assertEquals(7, saved.exercises.first().plannedReps)
        assertEquals(15.5, requireNotNull(saved.exercises.first().plannedWeightKg), 0.0)
    }

    @Test fun appliesHistoryOnlyToDraftAndRetainsUnrelatedChanges() = runTest {
        data.seedHistory()
        val vm = model()
        vm.load(data.saved.id)
        runCurrent()
        vm.setRest("120")
        vm.setName("Updated")
        vm.applyLastWorkout()
        runCurrent()
        val updated = requireNotNull(vm.state.value.draft)
        assertEquals("Updated", updated.name)
        assertEquals("120", vm.state.value.rest)
        assertEquals(data.saved.plannedSetsTotal, updated.plannedSetsTotal)
        assertEquals(8, updated.exercises.first().plannedReps)
        assertEquals(12.5, requireNotNull(updated.exercises.first().plannedWeightKg), 0.0)
        assertNull(data.repo.get(data.saved.id)?.exercises?.first()?.plannedWeightKg)
        vm.save()
        runCurrent()
        val saved = requireNotNull(data.repo.get(data.saved.id))
        assertEquals(120, saved.defaultRestSeconds)
        assertEquals(8, saved.exercises.first().plannedReps)
        assertEquals(10, saved.exercises.last().plannedReps)
    }

    @Test fun missingTemplateCannotAccidentallyBeSavedAsANewOne() = runTest {
        val vm = model()
        vm.load("deleted")
        runCurrent()
        assertNull(vm.state.value.draft)
        assertFalse(vm.state.value.canSave)
        assertFalse(vm.state.value.busy)
    }
}
