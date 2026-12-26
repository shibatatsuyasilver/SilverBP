package com.silverbp.android.ui.report

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.coach.MedicationHistoryRepository
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.db.MedicationDoseDao
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.reporting.VisitSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class VisitSummaryUiState(
    val days: Int = 30,
    val summary: VisitSummary? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class VisitSummaryViewModel(
    private val bp: BpRepository = ServiceLocator.bpRepository,
    private val medications: MedicationHistoryRepository = ServiceLocator.medicationHistoryRepository,
    private val doses: MedicationDoseDao = ServiceLocator.database.medicationDoseDao(),
    private val currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore,
    private val members: MemberRepository = ServiceLocator.memberRepository,
    private val revisions: MedicationRevisionDao = ServiceLocator.database.medicationRevisionDao(),
) : ViewModel() {
    private val days = MutableStateFlow(30)
    private val refresh = MutableStateFlow(0)

    val state = combine(currentMember.flow, days, refresh) { memberId, range, _ -> memberId to range }
        .flatMapLatest { (memberId, range) ->
            flow {
                // Clear the old member/range immediately, including while retrying.
                emit(VisitSummaryUiState(days = range))
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                val from = today.minusDays(range - 1L).atStartOfDay(zone).toInstant()
                val until = today.plusDays(1).atStartOfDay(zone).toInstant()
                val member = requireNotNull(members.findById(UUID.fromString(memberId)))
                require(!member.archived)
                val name = member.displayName.takeIf { it.isNotBlank() }
                    ?: ServiceLocator.context.getString(R.string.member_me)
                val guideline = member.guideline
                emitAll(combine(
                    bp.observeRange(memberId, from, until),
                    medications.observeHistoryForMember(memberId),
                    doses.observeForRange(from.toEpochMilli(), until.toEpochMilli()),
                    revisions.observeForMember(memberId),
                ) { readings, meds, logs, history ->
                    VisitSummaryUiState(range, VisitSummary.build(
                        memberId, name, from, until, guideline, readings, meds, logs, history,
                    ), loading = false)
                })
            }.catch { error ->
                if (error is CancellationException) throw error
                emit(VisitSummaryUiState(days = range, loading = false, failed = true))
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VisitSummaryUiState())

    fun setDays(value: Int) {
        require(value in listOf(7, 30, 90))
        days.value = value
    }

    fun retry() { refresh.value += 1 }
}
