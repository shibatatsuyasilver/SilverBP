package com.silverbp.android.ui.strength

import androidx.lifecycle.ViewModel
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthWorkoutLive
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow

class WorkoutSessionViewModel(
    internal val liveStore: StrengthWorkoutLiveStore = ServiceLocator.strengthWorkoutLiveStore,
) : ViewModel() {
    val state: StateFlow<StrengthWorkoutLive?> = liveStore.flow

    fun setCurrentIndex(index: Int) = liveStore.setCurrentIndex(index)

    fun addSet(exerciseId: String, reps: Int, weightKg: Double?) {
        val sets = state.value?.exercises?.firstOrNull { it.exercise.id == exerciseId }?.sets ?: return
        liveStore.logSet(
            exerciseId,
            SetLog(
                id = UUID.randomUUID().toString(),
                exerciseId = exerciseId,
                setNumber = sets.size + 1,
                reps = reps,
                weightKg = weightKg,
                isCompleted = true,
            ),
        )
    }

    fun editSet(set: SetLog, reps: Int, weightKg: Double?) =
        liveStore.logSet(set.exerciseId, set.copy(reps = reps, weightKg = weightKg))

    fun deleteSet(set: SetLog) = liveStore.deleteSet(set.exerciseId, set.setNumber)

    fun markSetComplete(exerciseId: String, setNumber: Int, completed: Boolean) =
        liveStore.markSetComplete(exerciseId, setNumber, completed)

    fun skipExercise(exerciseId: String, skipped: Boolean = true) = liveStore.skipExercise(exerciseId, skipped)
    fun addNote(note: String) = liveStore.addNote(note)
    fun pauseRest() = liveStore.pauseRest()
    fun resumeRest() = liveStore.resumeRest()
    fun adjustRest(seconds: Int) = liveStore.adjustRest(seconds)
    fun skipRest() = liveStore.skipRest()
    fun expireRest() = liveStore.expireRest()

    fun finish() {
        liveStore.snapshotAndFinish()
    }
}
