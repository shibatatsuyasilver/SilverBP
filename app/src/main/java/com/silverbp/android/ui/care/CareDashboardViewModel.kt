package com.silverbp.android.ui.care

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.care.CareDashboardRepository
import com.silverbp.android.care.CareDashboardSelection
import com.silverbp.android.care.CareDashboardState
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.care.CareDataType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

@OptIn(ExperimentalCoroutinesApi::class)
internal class CareDashboardViewModel(
    grantId: String? = null,
    repository: CareDashboardRepository = ServiceLocator.careDashboardRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val selection = MutableStateFlow(CareDashboardSelection(grantId = grantId))
    private val reload = MutableStateFlow(0)

    val state: StateFlow<CareDashboardState> = reload.flatMapLatest {
        repository.observe(selection) { requested, resolved ->
            // A revoked selection or a page beyond a replacement snapshot must stay cleared.
            // A newer tap wins if the controls changed during the read.
            selection.compareAndSet(requested, resolved)
        }.onStart<CareDashboardState> { emit(CareDashboardState.Loading) }
            .catch { emit(CareDashboardState.Error) }
    }.flowOn(dispatcher).buffer(0).stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
        CareDashboardState.Loading,
    )

    fun retry() = reload.update { it + 1 }

    fun showAttentionOnly(value: Boolean) {
        selection.value = CareDashboardSelection(attentionOnly = value)
    }

    fun selectMember(grantId: String?) {
        selection.update { CareDashboardSelection(grantId = grantId, attentionOnly = it.attentionOnly) }
    }

    fun selectType(type: CareDataType?) {
        val current = state.value as? CareDashboardState.Ready ?: return
        val member = current.selected ?: return
        if (type != null && !member.grant.includes(type)) return
        selection.compareAndSet(current.selection, current.selection.copy(type = type, pageIndex = 0))
    }

    fun selectPage(index: Int) {
        val current = state.value as? CareDashboardState.Ready ?: return
        val page = current.page ?: return
        if (index in 0 until page.pageCount) {
            selection.compareAndSet(current.selection, current.selection.copy(pageIndex = index))
        }
    }
}
