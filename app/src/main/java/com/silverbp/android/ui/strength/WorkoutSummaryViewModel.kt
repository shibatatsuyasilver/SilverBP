package com.silverbp.android.ui.strength

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.core.BpRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.StrengthWorkoutLive
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.ui.exercise.WorkoutBpDraft
import com.silverbp.android.ui.exercise.observeWorkoutBpEngine
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Reads the finished snapshot left in [StrengthWorkoutLiveStore] by
 * [WorkoutSessionViewModel.finish], asks the user how the workout felt, then
 * persists the session (with the chosen difficulty) or discards it.
 */
class WorkoutSummaryViewModel(
    private val repo: StrengthWorkoutRepository = ServiceLocator.strengthWorkoutRepository,
    private val liveStore: StrengthWorkoutLiveStore = ServiceLocator.strengthWorkoutLiveStore,
    private val bpRepo: BpRepository = ServiceLocator.bpRepository,
    private val assocRepo: BpWorkoutAssociationRepository = ServiceLocator.bpWorkoutAssociationRepository,
) : ViewModel() {

    /** Finished live workout snapshot, or null if nothing to summarise. */
    val live: StrengthWorkoutLive? = liveStore.flow.value?.takeIf { it.endedAtMillis != null }

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    internal val pairing = live?.let {
        val workout = WorkoutBpSession(
            id = it.id,
            sessionType = "strength",
            kind = null,
            startedAt = Instant.ofEpochMilli(it.startedAtMillis),
            endedAt = Instant.ofEpochMilli(requireNotNull(it.endedAtMillis)),
        )
        WorkoutBpDraft(workout, it.preBpReadingId, observeWorkoutBpEngine(bpRepo, assocRepo))
    }

    fun save(difficulty: DifficultyFeedback, onDone: () -> Unit) {
        if (_saving.value) return
        _saving.value = true
        liveStore.setDifficulty(difficulty)
        val draft = liveStore.snapshotAndFinish()
        if (draft == null) {
            _saving.value = false
            return onDone()
        }
        viewModelScope.launch {
            repo.upsert(draft)
            pairing?.persist(assocRepo)
            liveStore.clear()
            _saving.value = false
            onDone()
        }
    }

    fun discard(onDone: () -> Unit) {
        liveStore.clear()
        onDone()
    }
}
