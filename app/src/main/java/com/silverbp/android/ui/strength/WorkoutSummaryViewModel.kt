package com.silverbp.android.ui.strength

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.core.BpRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.StrengthWorkoutLive
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.strength.TemplateAdherenceCalculator
import com.silverbp.android.ui.exercise.WorkoutBpDraft
import com.silverbp.android.ui.exercise.observeWorkoutBpEngine
import com.silverbp.android.ui.training.FeedbackDraft
import kotlinx.coroutines.CancellationException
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

    val feedback = FeedbackDraft("strength", live?.difficulty)
    private val finished = live?.finishedSession()
    val adherence = finished?.let(TemplateAdherenceCalculator::calculate)

    private val _saveFailed = MutableStateFlow(false)
    val saveFailed = _saveFailed.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    internal val pairing = live?.let { snapshot ->
        WorkoutBpDraft(
            workout = requireNotNull(finished).toBpSession(),
            preId = snapshot.preBpReadingId,
            engines = observeWorkoutBpEngine(bpRepo, assocRepo),
            initialSelection = snapshot.summaryBpSelection,
            onSelectionChanged = { liveStore.setSummaryBpSelection(snapshot.id, it) },
        )
    }

    fun selectDifficulty(difficulty: DifficultyFeedback?) {
        if (!_saving.value && live?.id == liveStore.flow.value?.id) liveStore.setDifficulty(difficulty)
    }

    fun save(difficulty: DifficultyFeedback?, onDone: () -> Unit) {
        val draft = finished ?: return onDone()
        if (draft.id != liveStore.flow.value?.id || !_saving.compareAndSet(false, true)) return
        _saveFailed.value = false
        liveStore.setDifficulty(difficulty)
        viewModelScope.launch {
            try {
                repo.upsert(draft.copy(difficulty = difficulty))
                feedback.saveFor(draft.id)
                pairing?.persist(assocRepo)
                liveStore.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _saveFailed.value = true
                return@launch
            } finally {
                _saving.value = false
            }
            onDone()
        }
    }

    fun discard(onDone: () -> Unit) {
        if (_saving.value) return
        if (live?.id == liveStore.flow.value?.id) liveStore.clear()
        onDone()
    }
}
