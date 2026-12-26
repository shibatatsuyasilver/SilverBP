package com.silverbp.android.ui.calendar

import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.CoveragePlan
import com.silverbp.android.analytics.CoverageSlot
import com.silverbp.android.analytics.CoverageStatus
import com.silverbp.android.analytics.MeasurementReadings
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MeasurementCalendarViewModelTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val today = LocalDate.of(2027, 1, 2)
    private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(zone).toInstant()
    private val member = MutableStateFlow("owner")
    private val clocks = MutableStateFlow(Clock.fixed(at(today, 13), zone))
    private val rows = MutableStateFlow(MeasurementReadings())
    private val queries = mutableListOf<Triple<String, HealthDateRange.Custom, ZoneId>>()
    private lateinit var vm: MeasurementCalendarViewModel

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.start(
        initialDate: LocalDate? = null,
        initialType: ReadingType = ReadingType.Bp,
        thisWeek: Boolean = false,
        source: (String) -> Flow<MeasurementReadings> = { rows },
    ): Job {
        vm = MeasurementCalendarViewModel(
            initialDate = initialDate,
            initialType = initialType,
            thisWeek = thisWeek,
            memberIds = member,
            observe = { id, range, timeZone ->
                queries.add(Triple(id, range, timeZone))
                source(id)
            },
            clocks = clocks,
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val subscription = vm.state.launchIn(backgroundScope)
        runCurrent()
        return subscription
    }

    private fun TestScope.ready(): CalendarState.Ready {
        runCurrent()
        return vm.state.value as CalendarState.Ready
    }

    private fun bp(day: LocalDate) = BpReading(
        memberId = "owner", timestamp = at(day, 8), systolic = 120, diastolic = 80,
    )

    @Test fun rollingPeriodsUseOneMergedRangeAndExposeDecemberGapsFromJanuary() = runTest {
        start()
        listOf(CalendarPeriod.Last7 to 7, CalendarPeriod.Last14 to 14, CalendarPeriod.Last30 to 30)
            .forEach { (period, length) ->
                vm.selectPeriod(period)
                val state = ready()
                val start = today.minusDays(length - 1L)
                assertEquals(YearMonth.of(2027, 1), state.month)
                assertEquals(31, state.monthDays.size)
                assertEquals(HealthDateRange.Custom(start, today), state.rule.range)
                assertEquals(length, state.coverage.summary.checkedDays)
                assertEquals(length - 1, state.coverage.summary.missingSlots)
                assertEquals(CoverageStatus.NoRecord, state.day(start)?.status)
                assertEquals(CoverageStatus.NotDue, state.day(today.plusDays(1))?.status)
                assertEquals(HealthDateRange.Custom(start, today.withDayOfMonth(31)), queries.last().second)
            }
        assertEquals(3, queries.size)
    }

    @Test fun historyDateAndMonthArrowsFollowCalendarMonthsAndCustomDates() = runTest {
        val date = LocalDate.of(2024, 2, 29)
        start(initialDate = date, initialType = ReadingType.Weight)
        assertEquals(29, ready().monthDays.size)
        assertEquals(ReadingType.Weight, ready().rule.measurementType)
        assertEquals(date, ready().day(date)?.date)
        vm.showMonth(YearMonth.of(2026, 12))
        assertEquals(31, ready().coverage.summary.checkedDays)
        vm.showMonth(ready().month.plusMonths(1))
        assertEquals(2, ready().coverage.summary.checkedDays)
        vm.showMonth(ready().month.plusMonths(1))
        assertNull(ready().coverage.summary.recordRate)

        val custom = HealthDateRange.Custom(date, date.plusDays(3))
        vm.selectPeriod(CalendarPeriod.Custom, custom)
        assertEquals(YearMonth.of(2024, 2), ready().month)
        assertEquals(4, ready().coverage.summary.dueSlots)
        assertEquals(custom.endInclusive, ready().day(custom.endInclusive)?.date)
        assertEquals(HealthDateRange.Custom(date.withDayOfMonth(1), custom.endInclusive), queries.last().second)
    }

    @Test fun todayShortcutStartsOnMondayWithTheChosenType() = runTest {
        rows.value = MeasurementReadings(
            glucose = listOf(GlucoseReading(memberId = "owner", valueMgdl = 100.0, timestamp = at(today, 10))),
        )
        start(initialType = ReadingType.Glucose, thisWeek = true)
        assertEquals(CalendarPeriod.ThisWeek, ready().period)
        assertEquals(HealthDateRange.Custom(LocalDate.of(2026, 12, 28), today), ready().rule.range)
        assertEquals(1, ready().coverage.summary.recordedDays)
    }

    @Test fun switchingMembersWhileLoadingDoesNotReplayRowsOrTransferPersonalRules() = runTest {
        rows.value = MeasurementReadings(bp = listOf(bp(today)))
        start { id ->
            if (id == "owner") rows else flow {
                delay(500)
                emit(MeasurementReadings(bp = listOf(bp(today).copy(memberId = id))))
            }
        }
        val exclusions = CoveragePlan(excludedDates = setOf(today))
        vm.setPlan("owner", ReadingType.Bp, exclusions)
        assertEquals(CoverageStatus.Excluded, ready().day(today)?.status)
        member.value = "other"
        runCurrent()
        assertEquals(CalendarState.Loading, vm.state.value)
        advanceTimeBy(500)
        assertEquals("other", ready().rule.memberId)
        assertEquals(CoverageStatus.Complete, ready().day(today)?.status)
        assertEquals("other", ready().day(today)?.readings?.bp?.single()?.memberId)
        member.value = "owner"
        assertEquals(exclusions, ready().rule.plan)
        vm.selectType(ReadingType.Glucose)
        assertEquals(CoveragePlan(), ready().rule.plan)
        val glucosePlan = CoveragePlan(slots = listOf(CoverageSlot(context = MeasureContext.Fasting)))
        vm.setPlan("owner", ReadingType.Glucose, glucosePlan)
        assertEquals(glucosePlan, ready().rule.plan)
        vm.selectType(ReadingType.Bp)
        assertEquals(exclusions, ready().rule.plan)
        assertEquals(listOf("owner", "other", "owner"), queries.map { it.first })
    }

    @Test fun midnightAndTravelRefreshDatesWhileSlotDeadlinesOnlyRescore() = runTest {
        start()
        vm.setPlan("owner", ReadingType.Bp, CoveragePlan(CoverageSlot.MorningEvening))
        assertEquals(1, ready().day(today)?.missingSlots?.size)
        clocks.value = Clock.fixed(at(today, 22), zone)
        assertEquals(2, ready().day(today)?.missingSlots?.size)
        assertEquals(1, queries.size)
        val midnight = at(today.plusDays(1), 0)
        clocks.value = Clock.fixed(midnight, zone)
        assertEquals(today.plusDays(1), ready().rule.range.endInclusive)
        assertTrue(ready().day(today.plusDays(1))!!.missingSlots.isEmpty())
        val newYork = ZoneId.of("America/New_York")
        clocks.value = Clock.fixed(midnight, newYork)
        assertEquals(today, ready().rule.range.endInclusive)
        assertEquals(newYork, queries.last().third)
        assertEquals(3, queries.size)
    }

    @Test fun editsDeletionAndUndoRefreshMonthDaySheetAndSummaryTogether() = runTest {
        val yesterday = today.minusDays(1)
        val original = bp(yesterday)
        val moved = original.copy(timestamp = at(today, 8))
        val weight = WeightReading(memberId = "owner", valueKg = 60.0, timestamp = at(today, 10))
        rows.value = MeasurementReadings(bp = listOf(original), weight = listOf(weight))
        start()
        assertEquals(5, ready().coverage.summary.missingSlots)
        rows.value = rows.value.copy(bp = listOf(moved))
        assertEquals(CoverageStatus.NoRecord, ready().monthDays.first().status)
        assertEquals(6, ready().coverage.summary.missingSlots)
        assertEquals(listOf(weight), ready().day(today)?.readings?.weight)
        assertEquals(listOf(moved), ready().day(today)?.readings?.bp)
        rows.value = rows.value.copy(bp = emptyList())
        assertEquals(0, ready().coverage.summary.recordedDays)
        rows.value = rows.value.copy(bp = listOf(original))
        assertEquals(5, ready().coverage.summary.missingSlots)
        assertEquals(CoverageStatus.Complete, ready().day(yesterday)?.status)
        assertEquals(1, queries.size)
    }

    @Test fun returningFromBackfillRetainsRulesAndReadsTheNewSnapshot() = runTest {
        val subscription = start()
        val plan = CoveragePlan(CoverageSlot.MorningEvening)
        vm.selectPeriod(CalendarPeriod.Last14)
        vm.setPlan("owner", ReadingType.Bp, plan)
        val before = ready()
        subscription.cancel()
        runCurrent()
        assertEquals(CalendarState.Loading, vm.state.value)
        rows.value = MeasurementReadings(bp = listOf(bp(today.minusDays(2))))
        vm.state.launchIn(backgroundScope)
        val after = ready()
        assertEquals(before.rule, after.rule)
        assertEquals(plan, after.rule.plan)
        assertEquals(CalendarPeriod.Last14, after.period)
        assertEquals(before.coverage.summary.missingSlots - 1, after.coverage.summary.missingSlots)
        assertEquals(CoverageStatus.Partial, after.day(today.minusDays(2))?.status)
    }
}
