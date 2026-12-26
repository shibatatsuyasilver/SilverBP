package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MeasurementCoverageRepositoryTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 31)
    private val range = HealthDateRange.Custom(day, day.plusDays(1))
    private val start = day.atStartOfDay(zone).toInstant()
    private val next = day.plusDays(1).atStartOfDay(zone).toInstant()
    private val clock = Clock.fixed(day.plusDays(2).atStartOfDay(zone).toInstant(), zone)
    private val bp = BpReading(memberId = "member", systolic = 120, diastolic = 80, timestamp = start)
    private val glucose = GlucoseReading(memberId = "member", valueMgdl = 105.0, timestamp = next)
    private val weight = WeightReading(memberId = "member", valueKg = 60.0, timestamp = next)

    @Test fun oneMemberScopedQueryPerTypeForAnEntireMonth() = runTest {
        val calls = mutableListOf<Triple<String, Instant, Instant>>()
        fun <T> reader(row: T) = { member: String, from: Instant, through: Instant ->
            calls.add(Triple(member, from, through))
            flowOf(listOf(row))
        }
        val repository = MeasurementCoverageRepository(reader(bp), reader(glucose), reader(weight))
        val month = HealthDateRange.Custom(day, day.plusDays(30))
        val rows = repository.observe("member", month, zone).first()
        assertEquals(MeasurementReadings(listOf(bp), listOf(glucose), listOf(weight)), rows)
        val end = LocalDate.of(2027, 1, 31).atStartOfDay(zone).toInstant().minusMillis(1)
        assertEquals(List(3) { Triple("member", start, end) }, calls)
    }

    @Test fun inclusiveRoomEndpointsRespectBothShortAndLongLocalDays() = runTest {
        val newYork = ZoneId.of("America/New_York")
        val windows = mutableListOf<Pair<Instant, Instant>>()
        val repository = MeasurementCoverageRepository(
            { _, from, through ->
                windows.add(from to through)
                flowOf(emptyList())
            },
            { _, _, _ -> flowOf(emptyList()) },
            { _, _, _ -> flowOf(emptyList()) },
        )
        for (date in listOf(LocalDate.of(2026, 3, 8), LocalDate.of(2026, 11, 1))) {
            repository.observe("member", HealthDateRange.Custom(date, date), newYork).first()
        }
        assertEquals(listOf(
            Instant.parse("2026-03-08T05:00:00Z") to Instant.parse("2026-03-09T03:59:59.999Z"),
            Instant.parse("2026-11-01T04:00:00Z") to Instant.parse("2026-11-02T04:59:59.999Z"),
        ), windows)
    }

    @Test fun editsDeletionAndUndoRecomputeWithoutResubscribing() = runTest {
        val pressure = MutableStateFlow(listOf(bp))
        val sugars = MutableStateFlow(emptyList<GlucoseReading>())
        val weights = MutableStateFlow(emptyList<WeightReading>())
        val repository = MeasurementCoverageRepository(
            { _, _, _ -> pressure }, { _, _, _ -> sugars }, { _, _, _ -> weights },
        )
        val rule = MeasurementCoverageRule("member", ReadingType.Bp, range)
        val states = mutableListOf<MeasurementCoverage>()
        repository.observe("member", range, zone).onEach {
            states.add(MeasurementCoverageEngine.evaluate(rule, it, clock))
        }.launchIn(backgroundScope)
        runCurrent()
        val moved = bp.copy(timestamp = next)
        pressure.value = listOf(moved)
        runCurrent()
        pressure.value = emptyList()
        runCurrent()
        pressure.value = listOf(moved)
        runCurrent()
        assertEquals(
            listOf(listOf(1, 0), listOf(0, 1), listOf(0, 0), listOf(0, 1)),
            states.map { it.days.map { day -> day.readingCount } },
        )
        assertEquals(listOf(1, 1, 2, 1), states.map { it.summary.missingSlots })
        sugars.value = listOf(glucose)
        runCurrent()
        weights.value = listOf(weight)
        runCurrent()
        assertEquals(6, states.size)
        val lastDay = states.last().days.last()
        assertEquals(MeasurementReadings(listOf(moved), listOf(glucose), listOf(weight)), lastDay.readings)
        assertEquals(1, lastDay.readingCount)
    }
}
