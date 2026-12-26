package com.silverbp.android.ui.exercise

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpInsights
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.localDayFlow
import com.silverbp.android.di.ServiceLocator
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

private fun observeWorkouts(): Flow<List<WorkoutBpSession>> = combine(
    ServiceLocator.exerciseRepository.observeAll(),
    ServiceLocator.strengthWorkoutRepository.observeAllSessions(),
) { cardio, strength ->
    cardio.map { it.toBpSession() } + strength.map { it.toBpSession() }
}

internal sealed interface WorkoutBpInsightsState {
    data object Loading : WorkoutBpInsightsState
    data object Error : WorkoutBpInsightsState
    data class Ready(
        val range: ExerciseRange,
        val kindRaw: String?,
        val insights: WorkoutBpInsights,
    ) : WorkoutBpInsightsState
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class WorkoutBpInsightsViewModel(
    workouts: Flow<List<WorkoutBpSession>> = observeWorkouts(),
    engines: Flow<WorkoutBpComparisonEngine> = observeWorkoutBpEngine(),
    days: Flow<LocalDate> = localDayFlow(),
    zone: () -> ZoneId = ZoneId::systemDefault,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val range = MutableStateFlow(ExerciseRange.Last30)
    private val kindRaw = MutableStateFlow<String?>(null)
    private val reload = MutableStateFlow(0)

    val state = reload.flatMapLatest {
        combine(workouts, engines, days, range, kindRaw) { sessions, engine, today, period, kind ->
            // Filter workout starts only. A BP reading can be on the other side of midnight.
            val dates = period.days?.let { HealthDateRange.lastDays(today, it.toInt()) } ?: HealthDateRange.All
            WorkoutBpInsightsState.Ready(period, kind, engine.analyze(sessions, dates.window(today, zone()), kind))
        }.onStart<WorkoutBpInsightsState> { emit(WorkoutBpInsightsState.Loading) }
            .catch { emit(WorkoutBpInsightsState.Error) }
    }.flowOn(dispatcher).stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), WorkoutBpInsightsState.Loading,
    )

    fun setRange(period: ExerciseRange) { range.value = period }
    fun setKind(raw: String?) { kindRaw.value = raw }
    fun retry() = reload.update { it + 1 }
}
