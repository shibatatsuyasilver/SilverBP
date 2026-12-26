package com.silverbp.android.ui.strength

import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.StrengthRunState
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutSessionViewModelTest {
    @Test fun loggingEditingSkippingAndFinishingUseOneSharedSession() {
        var now = 1_000L
        val store = StrengthWorkoutLiveStore { now }
        val catalog = StrengthSeed.items.take(2)
        val first = catalog.first().id
        val second = catalog.last().id
        store.startPlanned(catalog.map { PlannedStrengthExercise(exerciseId = it.id) }, catalog)
        val vm = WorkoutSessionViewModel(store)
        fun state() = requireNotNull(vm.state.value)
        vm.addSet(first, 10, 5.0)
        val logged = state().currentExercise!!.sets.single()
        assertTrue(logged.isCompleted)
        val deadline = state().rest?.deadlineMillis
        now += 500
        vm.editSet(logged, 9, null)
        assertEquals(deadline, state().rest?.deadlineMillis)
        assertNull(state().currentExercise!!.sets.first().weightKg)
        vm.pauseRest()
        vm.adjustRest(15)
        vm.resumeRest()
        assertEquals(74_500L, state().rest?.remainingMillis(now))
        vm.addSet(first, 8, null)
        vm.deleteSet(logged)
        assertEquals(1, state().currentExercise!!.sets.single().setNumber)
        assertEquals(8, state().currentExercise!!.sets.single().reps)
        vm.addNote("notes")
        vm.setCurrentIndex(1)
        vm.addSet(second, 12, null)
        assertEquals(2, state().completedSets)
        vm.skipExercise(second)
        assertEquals(1, state().completedSets)
        assertNull(state().rest)
        val recreated = WorkoutSessionViewModel(store)
        assertEquals(state(), recreated.state.value)
        recreated.finish()
        now += 50_000
        recreated.finish()
        assertEquals(StrengthRunState.Finished, state().runState)
        assertEquals(1_500L, state().endedAtMillis)
        assertEquals("notes", state().finishedSession().note)
        assertTrue(state().finishedSession().items.last().second.single().skipped)
    }
}
