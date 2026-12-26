package com.silverbp.android.ui.history

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.measurement.BpMeasurementSession
import com.silverbp.android.core.measurement.BpSessionCalculator
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingSearchFilter
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.core.time.localDayFlow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import java.time.LocalDate
import java.time.ZoneId

/** A session occupies the position of its most recent matching reading. */
data class BpHistoryEntry(val reading: BpReading, val session: BpMeasurementSession? = null)

data class CombinedDayGroup(
    val date: LocalDate,
    val bpEntries: List<BpHistoryEntry>,
    val glucoseReadings: List<GlucoseReading>,
    val weightReadings: List<WeightReading>,
) {
    /** Search and day counts continue to count matching raw rows. */
    val bpReadings: List<BpReading> get() = bpEntries.flatMap { it.session?.readings ?: listOf(it.reading) }
}

data class UnifiedHistoryUiState(
    val memberId: String = "",
    val range: DateRange = DateRange.All,
    val criteria: ReadingCriteria = ReadingCriteria(),
    val sort: SortOrder = SortOrder.Newest,
    val grouped: List<CombinedDayGroup> = emptyList(),
    val count: Int = 0,
    val guideline: HypertensionGuideline = HypertensionGuideline.Taiwan2022,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.Mgdl,
    val weightUnit: WeightUnit = WeightUnit.Kg,
    val isLoading: Boolean = true,
    val error: Boolean = false,
) {
    /** Hide stale rows and counts even while a previous Room emission is still being grouped. */
    internal fun forMember(selectedId: String): UnifiedHistoryUiState =
        if (memberId == selectedId || memberId.isEmpty()) this
        else copy(memberId = selectedId, grouped = emptyList(), count = 0, isLoading = true, error = false)
}

private typealias ObserveReadings<T> = (ReadingSearchFilter, HealthDateWindow) -> Flow<List<T>>

/** ViewModel-owned search controls and cancellable Room subscriptions. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UnifiedHistorySearch(
    private val rangeStore: DataRangeFilterStore,
    private val observeBp: ObserveReadings<BpReading>,
    private val observeGlucose: ObserveReadings<GlucoseReading>,
    private val observeWeight: ObserveReadings<WeightReading>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val input = MutableStateFlow("")
    val keyword = input.asStateFlow()
    private val criteria = MutableStateFlow(ReadingCriteria())
    private val sort = MutableStateFlow(SortOrder.Newest)

    fun setKeyword(text: String) { input.value = text }
    fun setRange(range: DateRange) { rangeStore.set(range) }
    fun setSort(order: SortOrder) { sort.value = order }

    fun apply(filters: ReadingCriteria) {
        require(filters.types.isNotEmpty())
        criteria.value = filters.normalized()
    }

    fun clearAll() {
        input.value = ""
        criteria.value = ReadingCriteria()
        rangeStore.set(DateRange.All)
    }

    /** Broaden one group at a time, preserving the search term as long as possible. */
    fun relax() {
        val typesOnly = ReadingCriteria(types = criteria.value.types)
        when {
            criteria.value != typesOnly -> criteria.value = typesOnly
            typesOnly.types.size != ReadingType.entries.size -> criteria.value = ReadingCriteria()
            rangeStore.range.value != DateRange.All -> rangeStore.set(DateRange.All)
            else -> input.value = ""
        }
    }

    // Cancel the previous query on the first keystroke. Only starting a new
    // non-blank search is delayed. Clearing the field takes effect immediately.
    private val searchTerm: Flow<String?> = input.map { it.trim() }.distinctUntilChanged()
        .transformLatest { text ->
            if (text.isNotEmpty()) {
                emit(null)
                delay(300)
            }
            emit(text)
        }

    fun results(
        memberIds: Flow<String>,
        days: Flow<LocalDate> = localDayFlow(),
        zone: () -> ZoneId = ZoneId::systemDefault,
    ): Flow<UnifiedHistoryUiState> =
        combine(memberIds, rangeStore.range, criteria, searchTerm, days) { member, range, filters, term, day ->
            val timeZone = zone()
            val query = ReadingSearchFilter(member, range, term.orEmpty(), filters)
            Request(query, range.window(day, timeZone), timeZone, pending = term == null)
        }.distinctUntilChanged().flatMapLatest { (query, window, timeZone, pending) ->
            // All three streams belong to this single request. Switching a member
            // discards the entire combination before subscribing to the next one.
            val loading = UnifiedHistoryUiState(
                memberId = query.memberId, range = query.dateRange, criteria = query.criteria, sort = sort.value,
            )
            if (pending) return@flatMapLatest flowOf(loading)
            val types = query.criteria.matchingTypes
            combine(
                if (ReadingType.Bp in types) observeBp(query, window) else flowOf(emptyList()),
                if (ReadingType.Glucose in types) observeGlucose(query, window) else flowOf(emptyList()),
                if (ReadingType.Weight in types) observeWeight(query, window) else flowOf(emptyList()),
                sort,
            ) { bp, glucose, weight, order ->
                loading.copy(
                    sort = order,
                    grouped = groupReadings(bp, glucose, weight, order, timeZone),
                    count = bp.size + glucose.size + weight.size,
                    isLoading = false,
                )
            }
                .flowOn(dispatcher)
                .onStart { emit(loading) }
                .catch { emit(loading.copy(isLoading = false, error = true)) }
        }.buffer(0)

    private data class Request(
        val query: ReadingSearchFilter,
        val window: HealthDateWindow,
        val zone: ZoneId,
        val pending: Boolean,
    )
}

/**
 * Room emits newest first. Group before assigning days so a session spanning
 * midnight has one header. Invalid metadata leaves the original rows visible.
 */
private fun bpHistoryEntries(bp: List<BpReading>): List<BpHistoryEntry> {
    val sessions = bp.asSequence().filter { it.measurementSessionId != null }
        .groupBy { it.memberId to it.measurementSessionId }
        .mapValues { (_, rows) -> BpSessionCalculator.calculateOrNull(rows) }
    val shown = mutableSetOf<Pair<String, String>>()
    return bp.mapNotNull { row ->
        val key = row.measurementSessionId?.let { row.memberId to it }
        val group = key?.let { sessions[it] }
        when {
            key == null || group == null -> BpHistoryEntry(row)
            shown.add(key) -> BpHistoryEntry(row, group)
            else -> null
        }
    }
}

/** Reverse views avoid per-day re-sorts. */
private fun groupReadings(
    bp: List<BpReading>,
    glucose: List<GlucoseReading>,
    weight: List<WeightReading>,
    order: SortOrder,
    zone: ZoneId,
): List<CombinedDayGroup> {
    fun <T> List<T>.ordered() = if (order == SortOrder.Oldest) asReversed() else this
    val bpByDate = bpHistoryEntries(bp).ordered().groupBy { it.reading.timestamp.atZone(zone).toLocalDate() }
    val glucoseByDate = glucose.ordered().groupBy { it.timestamp.atZone(zone).toLocalDate() }
    val weightByDate = weight.ordered().groupBy { it.timestamp.atZone(zone).toLocalDate() }
    val days = sortedSetOf<LocalDate>(reverseOrder())
    days.addAll(bpByDate.keys)
    days.addAll(glucoseByDate.keys)
    days.addAll(weightByDate.keys)
    return days.toList().ordered().map { date ->
        CombinedDayGroup(date, bpByDate[date].orEmpty(), glucoseByDate[date].orEmpty(), weightByDate[date].orEmpty())
    }
}
