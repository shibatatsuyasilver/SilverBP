package com.silverbp.android.ui.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.CoveragePlan
import com.silverbp.android.analytics.MeasurementCoverage
import com.silverbp.android.analytics.MeasurementCoverageEngine
import com.silverbp.android.analytics.MeasurementCoverageRule
import com.silverbp.android.analytics.MeasurementDayCoverage
import com.silverbp.android.analytics.MeasurementReadings
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.calendarTicks
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

internal enum class CalendarPeriod { Last7, Last14, Last30, ThisWeek, Month, Custom }

internal sealed interface CalendarState {
    data object Loading : CalendarState
    data object Error : CalendarState
    data class Ready(
        val today: LocalDate,
        val month: YearMonth,
        val period: CalendarPeriod,
        val rule: MeasurementCoverageRule,
        val monthDays: List<MeasurementDayCoverage>,
        val coverage: MeasurementCoverage,
    ) : CalendarState {
        fun day(date: LocalDate) = monthDays.firstOrNull { it.date == date }
            ?: coverage.days.firstOrNull { it.date == date }
    }
}

private data class Selection(
    val type: ReadingType,
    val period: CalendarPeriod,
    val month: YearMonth?,
    val custom: HealthDateRange.Custom? = null,
    val plans: Map<Pair<String, ReadingType>, CoveragePlan> = emptyMap(),
) {
    fun request(member: String, clock: Clock): Request {
        val today = LocalDate.now(clock)
        val visible = month ?: YearMonth.from(today)
        val monthRange = HealthDateRange.Custom(visible.atDay(1), visible.atEndOfMonth())
        val range = when (period) {
            CalendarPeriod.Last7 -> HealthDateRange.lastDays(today, 7)
            CalendarPeriod.Last14 -> HealthDateRange.lastDays(today, 14)
            CalendarPeriod.Last30 -> HealthDateRange.lastDays(today, 30)
            CalendarPeriod.ThisWeek -> HealthDateRange.weekToDate(today)
            CalendarPeriod.Month -> monthRange
            CalendarPeriod.Custom -> requireNotNull(custom)
        }
        val rule = MeasurementCoverageRule(member, type, range, plans[member to type] ?: CoveragePlan())
        // The visible month contains today, the start of a custom range or the whole
        // selection. Query their union once, including dates before a month boundary.
        val window = HealthDateRange.Custom(
            minOf(range.start, monthRange.start),
            maxOf(range.endInclusive, monthRange.endInclusive),
        )
        return Request(Query(member, clock.zone, window), monthRange, period, rule, clock)
    }
}

private data class Query(
    val member: String,
    val zone: ZoneId,
    val window: HealthDateRange.Custom,
)

private data class Request(
    val query: Query,
    val month: HealthDateRange.Custom,
    val period: CalendarPeriod,
    val rule: MeasurementCoverageRule,
    val clock: Clock,
) {
    fun evaluate(rows: MeasurementReadings): CalendarState {
        val now = ZonedDateTime.now(clock)
        val days = MeasurementCoverageEngine.scoreDays(rule.copy(range = query.window), rows, now)
        fun within(range: HealthDateRange.Custom) = if (range == query.window) days
        else days.filter { it.date >= range.start && it.date <= range.endInclusive }
        return CalendarState.Ready(
            today = now.toLocalDate(),
            month = YearMonth.from(month.start),
            period = period,
            rule = rule,
            monthDays = within(month),
            coverage = MeasurementCoverageEngine.summarize(within(rule.range), now.toLocalDate()),
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class MeasurementCalendarViewModel(
    initialDate: LocalDate? = null,
    initialType: ReadingType = ReadingType.Bp,
    thisWeek: Boolean = false,
    memberIds: Flow<String> = ServiceLocator.currentMemberStore.flow,
    private val observe: (String, HealthDateRange.Custom, ZoneId) -> Flow<MeasurementReadings> =
        ServiceLocator.measurementCoverageRepository::observe,
    clocks: Flow<Clock> = calendarTicks(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val selection = MutableStateFlow(
        Selection(
            initialType,
            when {
                initialDate != null -> CalendarPeriod.Month
                thisWeek -> CalendarPeriod.ThisWeek
                else -> CalendarPeriod.Last7
            },
            initialDate?.let { YearMonth.from(it) },
        ),
    )
    private val whileVisible = SharingStarted.WhileSubscribed(replayExpirationMillis = 0)
    private val requests = combine(memberIds, selection, clocks) { member, options, clock ->
        options.request(member, clock)
    }.shareIn(viewModelScope, whileVisible, replay = 1)

    // Only a new member, zone or date window requires fresh Room subscriptions.
    // Re-score the last snapshot when a slot closes, the type changes or rules change.
    val state = requests.map { it.query }.distinctUntilChanged().flatMapLatest { query ->
        combine(
            observe(query.member, query.window, query.zone),
            requests.filter { it.query == query },
        ) { rows, request -> request.evaluate(rows) }
            .flowOn(dispatcher)
            .onStart { emit(CalendarState.Loading) }
            .catch { emit(CalendarState.Error) }
    }.buffer(0).stateIn(viewModelScope, whileVisible, CalendarState.Loading)

    fun selectType(type: ReadingType) = selection.update { it.copy(type = type) }

    fun showMonth(month: YearMonth) = selection.update {
        it.copy(month = month, period = CalendarPeriod.Month)
    }

    fun selectPeriod(period: CalendarPeriod, custom: HealthDateRange.Custom? = null) {
        require((period == CalendarPeriod.Custom) == (custom != null))
        selection.update {
            val month = when (period) {
                CalendarPeriod.Month -> it.month
                CalendarPeriod.Custom -> YearMonth.from(requireNotNull(custom).start)
                else -> null
            }
            it.copy(period = period, month = month, custom = custom)
        }
    }

    fun setPlan(member: String, type: ReadingType, plan: CoveragePlan) = selection.update {
        it.copy(plans = it.plans + ((member to type) to plan))
    }
}
