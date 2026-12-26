package com.silverbp.android.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseRepository
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightRepository
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/** Search state lives with the history screen. Only the date is shared with Insights. */
class UnifiedHistoryViewModel(
    private val bpRepo: BpRepository = ServiceLocator.bpRepository,
    private val glucoseRepo: GlucoseRepository = ServiceLocator.glucoseRepository,
    private val weightRepo: WeightRepository = ServiceLocator.weightRepository,
    currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore,
    members: MemberRepository = ServiceLocator.memberRepository,
    settings: UserSettingsRepository = ServiceLocator.userSettings,
    rangeStore: DataRangeFilterStore = ServiceLocator.dataRangeFilterStore,
) : ViewModel() {
    internal val search = UnifiedHistorySearch(
        rangeStore, bpRepo::observeFiltered, glucoseRepo::observeFiltered, weightRepo::observeFiltered,
    )

    val state: StateFlow<UnifiedHistoryUiState> = combine(
        search.results(currentMember.flow),
        members.observeActive(),
        settings.flow,
    ) { result, active, user ->
        result.copy(
            guideline = active.firstOrNull { it.id.toString() == result.memberId }?.guideline ?: user.guideline,
            glucoseUnit = GlucoseUnit.fromRaw(user.glucoseUnit),
            weightUnit = WeightUnit.fromRaw(user.weightUnit),
        )
    }
        .catch { emit(UnifiedHistoryUiState(isLoading = false, error = true)) }
        // Never replay a previous member's results when returning from another tab.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), UnifiedHistoryUiState())

    fun deleteBp(id: UUID) {
        viewModelScope.launch { bpRepo.delete(id) }
    }

    /** Re-insert a just-deleted BP reading (Snackbar undo). Same id → restores in place. */
    fun restoreBp(reading: BpReading) {
        viewModelScope.launch { bpRepo.upsert(reading) }
    }

    fun deleteGlucose(id: UUID) {
        viewModelScope.launch { glucoseRepo.delete(id) }
    }

    /** Re-insert a just-deleted glucose reading (Snackbar undo). */
    fun restoreGlucose(reading: GlucoseReading) {
        viewModelScope.launch { glucoseRepo.upsert(reading) }
    }

    fun deleteWeight(id: UUID) {
        viewModelScope.launch { weightRepo.delete(id) }
    }

    /** Re-insert a just-deleted weight reading (Snackbar undo). */
    fun restoreWeight(reading: WeightReading) {
        viewModelScope.launch { weightRepo.upsert(reading) }
    }
}
