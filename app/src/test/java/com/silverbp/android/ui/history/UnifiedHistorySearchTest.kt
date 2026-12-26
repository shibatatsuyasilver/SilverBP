package com.silverbp.android.ui.history

import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingSearchFilter
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.search.ValueRange
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.HealthDateWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class UnifiedHistorySearchTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 1, 1)
    private val midnight = day.atStartOfDay(zone).toInstant()
    private val member = MutableStateFlow("owner")
    private val today = MutableStateFlow(day)
    private val store = DataRangeFilterStore()
    private val states = mutableListOf<UnifiedHistoryUiState>()
    private val last get() = states.last()
    private fun bp(id: String) = BpReading(memberId = id, timestamp = midnight, systolic = 120, diastolic = 80)

    private fun sessionReading(sequence: Int) = bp("owner").copy(
        timestamp = midnight.plusSeconds(if (sequence == 1) -30 else 30),
        measurementSessionId = "group", measurementSequence = sequence,
        sessionTargetCount = 2, sessionIntervalSeconds = 60, sessionEndedAt = midnight.plusSeconds(45),
    )

    private fun TestScope.search(
        pressure: (ReadingSearchFilter, HealthDateWindow) -> Flow<List<BpReading>> = { _, _ -> flowOf(emptyList()) },
        glucose: (ReadingSearchFilter, HealthDateWindow) -> Flow<List<GlucoseReading>> = { _, _ -> flowOf(emptyList()) },
        weight: (ReadingSearchFilter, HealthDateWindow) -> Flow<List<WeightReading>> = { _, _ -> flowOf(emptyList()) },
    ): UnifiedHistorySearch {
        val search = UnifiedHistorySearch(store, pressure, glucose, weight, StandardTestDispatcher(testScheduler))
        search.results(member, today) { zone }.onEach { states.add(it) }.launchIn(backgroundScope)
        return search
    }

    @Test fun emptyAndBlankKeywordsAreEquivalentAndDoNotWait() = runTest {
        val terms = mutableListOf<String>()
        val search = search(pressure = { query, _ ->
            terms.add(query.keyword)
            flowOf(emptyList())
        })
        runCurrent()
        search.setKeyword("   \t ")
        runCurrent()
        assertEquals(listOf(""), terms)
        assertEquals(0, last.count)
        assertTrue(last.grouped.isEmpty())
        assertFalse(last.isLoading)
        assertFalse(last.error)
    }

    @Test fun rapidInputDebouncesAndCancelsAnOlderQueryBeforeItFinishes() = runTest {
        val terms = mutableListOf<String>()
        val search = search(pressure = { query, _ ->
            terms.add(query.keyword)
            flow {
                if (query.keyword == "頭暈") delay(600)
                emit(listOf(bp(query.memberId).copy(note = query.keyword)))
            }
        })
        runCurrent()
        search.setKeyword("頭")
        advanceTimeBy(200)
        search.setKeyword(" 頭暈 ")
        advanceTimeBy(299)
        runCurrent()
        assertEquals(listOf(""), terms)
        assertTrue(last.isLoading)
        assertTrue(last.grouped.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("", "頭暈"), terms)
        search.setKeyword("頭暈 50%_")
        advanceTimeBy(300)
        runCurrent()
        assertEquals("頭暈 50%_", last.grouped.single().bpReadings.single().note)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("頭暈 50%_", last.grouped.single().bpReadings.single().note)
        search.setKeyword("")
        runCurrent()
        assertFalse(last.isLoading)
        assertEquals("", last.grouped.single().bpReadings.single().note)
    }

    @Test fun selectedTypesShareOneFilterAndCountReadingsInsteadOfDays() = runTest {
        val calls = mutableListOf<Pair<ReadingSearchFilter, HealthDateWindow>>()
        var weightCalled = false
        val search = search(
            pressure = { query, window ->
                calls.add(query to window)
                flowOf(listOf(bp(query.memberId)))
            },
            glucose = { query, window ->
                calls.add(query to window)
                flowOf(listOf(GlucoseReading(memberId = query.memberId, timestamp = midnight, valueMgdl = 100.0)))
            },
            weight = { _, _ ->
                weightCalled = true
                flowOf(emptyList())
            },
        )
        val filters = ReadingCriteria(
            types = setOf(ReadingType.Bp, ReadingType.Glucose),
            arms = setOf(Arm.Left),
            beforeMedication = true,
            systolic = ValueRange(120.0, 130.0),
            glucoseContexts = setOf(MeasureContext.Fasting),
            glucoseMgdl = ValueRange(max = 100.0),
        )
        val range = HealthDateRange.Custom(day.minusDays(1), day)
        search.apply(filters)
        search.setRange(range)
        search.setKeyword("  頭暈  ")
        advanceTimeBy(300)
        runCurrent()
        val expected = ReadingSearchFilter("owner", range, "頭暈", filters) to range.window(day, zone)
        assertEquals(listOf(expected, expected), calls)
        assertFalse(weightCalled)
        assertEquals(2, last.count)
        assertEquals(1, last.grouped.size)
        assertTrue(last.grouped.single().weightReadings.isEmpty())
    }

    @Test fun switchingMembersClearsAllTypesBeforeSlowSourcesReturn() = runTest {
        search(
            pressure = { query, _ -> flowOf(listOf(bp(query.memberId))) },
            glucose = { query, _ ->
                flow {
                    if (query.memberId == "second") delay(500)
                    if (query.memberId == "third") delay(100)
                    emit(listOf(GlucoseReading(memberId = query.memberId, timestamp = midnight, valueMgdl = 110.0)))
                }
            },
            weight = { query, _ ->
                flowOf(listOf(WeightReading(memberId = query.memberId, timestamp = midnight, valueKg = 55.0)))
            },
        )
        runCurrent()
        assertEquals(3, last.count)
        // The switcher can recompose before the query coroutine gets a chance to cancel.
        val waiting = last.forMember("second")
        assertTrue(waiting.isLoading)
        assertTrue(waiting.grouped.isEmpty())
        assertEquals(0, waiting.count)
        member.value = "second"
        runCurrent()
        assertEquals("second", last.memberId)
        assertTrue(last.isLoading)
        assertTrue(last.grouped.isEmpty())
        assertEquals(0, last.count)
        member.value = "third"
        runCurrent()
        assertEquals("third", last.memberId)
        assertTrue(last.grouped.isEmpty())
        advanceTimeBy(600)
        runCurrent()
        assertEquals(listOf("owner", "third"), states.filterNot { it.isLoading }.map { it.memberId })
        val group = last.grouped.single()
        assertEquals("third", group.bpReadings.single().memberId)
        assertEquals("third", group.glucoseReadings.single().memberId)
        assertEquals("third", group.weightReadings.single().memberId)
    }

    @Test fun sortReordersDaysAndReadingsWithoutRestartingRoom() = runTest {
        var calls = 0
        val observations = listOf(10L, 0L, -1L).map { bp("owner").copy(timestamp = midnight.plusSeconds(it)) }
        val search = search(pressure = { _, _ ->
            calls++
            flowOf(observations)
        })
        runCurrent()
        assertEquals(listOf(day, day.minusDays(1)), last.grouped.map { it.date })
        assertEquals(observations, last.grouped.flatMap { it.bpReadings })
        search.setSort(SortOrder.Oldest)
        runCurrent()
        assertEquals(observations.reversed(), last.grouped.flatMap { it.bpReadings })
        assertEquals(1, calls)
    }

    @Test fun midnightSessionHasOneHeaderAndKeepsBothRowsInOriginalSequenceAcrossSortChanges() = runTest {
        val first = sessionReading(1)
        val second = sessionReading(2)
        val single = bp("owner")
        val search = search(pressure = { _, _ -> flowOf(listOf(second, single, first)) })
        runCurrent()
        assertEquals(3, last.count)
        val dateGroup = last.grouped.single()
        assertEquals(day, dateGroup.date)
        assertEquals(2, dateGroup.bpEntries.size)
        assertEquals(listOf(first, second), dateGroup.bpEntries.first().session?.readings)
        assertEquals(BpHistoryEntry(single), dateGroup.bpEntries.last())

        search.setSort(SortOrder.Oldest)
        runCurrent()
        assertEquals(dateGroup.bpEntries.reversed(), last.grouped.single().bpEntries)
    }

    @Test fun sessionRecomputesOnEditDeleteAndUndoWithoutIncreasingTheCount() = runTest {
        val first = sessionReading(1)
        val second = sessionReading(2)
        val updates = MutableStateFlow(listOf(second, first))
        search(pressure = { _, _ -> updates })
        runCurrent()
        fun session() = requireNotNull(last.grouped.single().bpEntries.single().session)
        assertTrue(session().isComplete)
        assertEquals(120, session().averageSystolic)
        val edited = first.copy(systolic = 136)
        updates.value = listOf(second, edited)
        runCurrent()
        assertEquals(128, session().averageSystolic)
        assertTrue(session().differsTooMuch)
        updates.value = listOf(edited)
        runCurrent()
        assertEquals(1, last.count)
        assertTrue(session().isEnded)
        assertFalse(session().isComplete)
        assertEquals(136, session().averageSystolic)
        assertEquals(day.minusDays(1), last.grouped.single().date)
        updates.value = listOf(second, edited)
        runCurrent()
        assertEquals(2, last.count)
        assertTrue(session().isComplete)
        assertEquals(128, session().averageSystolic)
    }

    @Test fun conflictingSessionMetadataKeepsEveryRawReadingVisible() = runTest {
        val readings = listOf(sessionReading(2), sessionReading(2))
        search(pressure = { _, _ -> flowOf(readings) })
        runCurrent()
        val dateGroup = last.grouped.single()
        assertEquals(readings, dateGroup.bpReadings)
        assertTrue(dateGroup.bpEntries.all { it.session == null })
    }

    @Test fun dateFilterKeepsOnlyMatchingRowsAndTheLinkToTheOriginalSession() = runTest {
        val rows = listOf(sessionReading(2), sessionReading(1))
        val search = search(pressure = { _, window -> flowOf(rows.filter { it.timestamp in window }) })
        search.setRange(DateRange.Today)
        runCurrent()
        val todayGroup = last.grouped.single()
        assertEquals(1, last.count)
        assertEquals(listOf(rows.first()), todayGroup.bpReadings)
        assertEquals("group", todayGroup.bpEntries.single().session?.sessionId)
        search.setRange(DateRange.All)
        runCurrent()
        assertEquals(2, last.count)
        assertEquals(rows.reversed(), last.grouped.single().bpReadings)
    }

    @Test fun midnightRollsTheWindowAndSharedStoreChangesOnlyAffectDates() = runTest {
        val calls = mutableListOf<HealthDateWindow>()
        val search = search(weight = { _, window ->
            calls.add(window)
            flowOf(emptyList())
        })
        val filters = ReadingCriteria(types = setOf(ReadingType.Weight), weightKg = ValueRange(min = 55.0))
        search.apply(filters)
        search.setRange(DateRange.Today)
        runCurrent()
        today.value = day.plusDays(1)
        runCurrent()
        store.set(DateRange.All)
        runCurrent()
        assertEquals(
            listOf(DateRange.Today.window(day, zone), DateRange.Today.window(day.plusDays(1), zone), HealthDateWindow.All),
            calls,
        )
        assertEquals(filters, last.criteria)
        assertEquals(DateRange.All, last.range)
    }

    @Test fun relaxDropsDetailsFirstAndClearAllResetsPendingSearchWithoutChangingMemberOrSort() = runTest {
        val calls = mutableListOf<ReadingSearchFilter>()
        val search = search(pressure = { query, _ ->
            calls.add(query)
            flowOf(emptyList())
        })
        member.value = "second"
        search.setSort(SortOrder.Oldest)
        search.setRange(DateRange.Last90)
        search.setKeyword("頭暈")
        val filters = ReadingCriteria(types = setOf(ReadingType.Bp), irregularHeartbeat = true)
        search.apply(filters)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(filters, last.criteria)
        assertEquals(DateRange.Last90, store.range.value)
        search.relax()
        runCurrent()
        assertEquals(ReadingCriteria(types = filters.types), last.criteria)
        assertEquals("頭暈", search.keyword.value)
        search.setKeyword("pending")
        runCurrent()
        search.clearAll()
        runCurrent()
        assertEquals("", search.keyword.value)
        assertEquals(DateRange.All, store.range.value)
        assertEquals(ReadingSearchFilter("second"), calls.last())
        assertEquals(SortOrder.Oldest, last.sort)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(calls.none { it.keyword == "pending" })
    }

    @Test fun queryFailureCanRecoverWhenFiltersChange() = runTest {
        val search = search(pressure = { query, _ ->
            if (query.dateRange == DateRange.Today) flowOf(emptyList()) else flow { error("read failed") }
        })
        runCurrent()
        assertTrue(last.error)
        search.setRange(DateRange.Today)
        runCurrent()
        assertFalse(last.error)
        assertFalse(last.isLoading)
        assertEquals(0, last.count)
    }
}
