package com.silverbp.android.ui.coach

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.coach.MedicationTimeline
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.nav.Routes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

internal data class MedicationTimelineState(
    val loading: Boolean = true,
    val timeline: MedicationTimeline? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class MedicationTimelineViewModel(saved: SavedStateHandle) : ViewModel() {
    private val medicationId = requireNotNull(saved.get<String>(Routes.ARG_MEDICATION_ID))
    private val history = ServiceLocator.medicationHistoryRepository

    val state = ServiceLocator.currentMemberStore.flow.flatMapLatest { memberId ->
        history.observeTimeline(memberId, medicationId)
            .map { MedicationTimelineState(loading = false, timeline = it) }
            .onStart { emit(MedicationTimelineState()) }
    }.catch {
        emit(MedicationTimelineState(loading = false))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, 0), MedicationTimelineState())
}
