package com.silverbp.android.ui.strength

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.TemplateHistory
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal suspend fun loadStrengthCatalog(): List<ExerciseCatalogItem> {
    ServiceLocator.ensureSeeded()
    return ServiceLocator.exerciseLibraryRepository.observeAll().first()
}

data class TemplateListUiState(
    val templates: List<WorkoutTemplate> = emptyList(),
    val history: Map<String, TemplateHistory> = emptyMap(),
    val loading: Boolean = true,
    val failed: Boolean = false,
)

class TemplateListViewModel(
    private val repo: WorkoutTemplateRepository = ServiceLocator.workoutTemplateRepository,
    internal val liveStore: StrengthWorkoutLiveStore = ServiceLocator.strengthWorkoutLiveStore,
    private val safety: suspend () -> TrainingSafety = { ServiceLocator.workoutStartCoordinator.current() },
    private val loadCatalog: suspend () -> List<ExerciseCatalogItem> = ::loadStrengthCatalog,
) : ViewModel() {
    val state = combine(repo.observeAll(), repo.observeHistory()) { templates, history ->
        TemplateListUiState(templates, history, loading = false)
    }.catch {
        emit(TemplateListUiState(loading = false, failed = true))
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TemplateListUiState())

    val live = liveStore.flow
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _notice = MutableStateFlow<Int?>(null)
    val notice = _notice.asStateFlow()

    fun noticeShown() { _notice.value = null }

    fun duplicate(id: String, name: String) = change {
        if (repo.duplicate(id, name) == null) _notice.value = R.string.template_unavailable
    }

    fun delete(id: String) = change { repo.delete(id) }

    private fun change(block: suspend () -> Unit) {
        if (!_busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = R.string.template_action_failed
            } finally {
                _busy.value = false
            }
        }
    }

    /** Called only after BP confirmation. A repeat is a new ad-hoc workout, even if the
     * original template has since changed or been removed. */
    suspend fun start(templateId: String?, preBpReadingId: String?): Boolean {
        if (live.value != null || !_busy.compareAndSet(false, true)) return false
        try {
            val plan = if (templateId == null) repo.repeatLastWorkout() else repo.get(templateId)
            if (plan == null) {
                _notice.value = if (templateId == null) R.string.template_no_workout else R.string.template_unavailable
                return false
            }
            val catalog = loadCatalog()
            val gate = safety()
            if (!gate.canStart(null)) {
                _notice.value = gate.reasonRes
                return false
            }
            val started = if (templateId == null) {
                liveStore.startPlanned(
                    plan.orderedExercises, catalog, plan.defaultRestSeconds, preBpReadingId = preBpReadingId,
                )
            } else {
                liveStore.start(plan, catalog, preBpReadingId = preBpReadingId)
            }
            if (!started && live.value == null) _notice.value = R.string.template_unavailable
            return started
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _notice.value = R.string.template_action_failed
            return false
        } finally {
            _busy.value = false
        }
    }
}
