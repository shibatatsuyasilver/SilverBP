package com.silverbp.android.ui.today

import com.silverbp.android.analytics.MeasurementCoverageRepository
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class TodayMeasurementsTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 1, 1) // Thursday
    private val today = TodayWindow("owner", day, zone)
    private val noon = day.atTime(12, 0).atZone(zone).toInstant()
    private val clocks = MutableStateFlow(Clock.fixed(noon, zone))
    private val bp = MutableStateFlow(emptyList<BpReading>())
    private val glucose = MutableStateFlow(emptyList<GlucoseReading>())
    private val weight = MutableStateFlow(emptyList<WeightReading>())
    private val queries = mutableListOf<Triple<String, Instant, Instant>>()
    private val repository = MeasurementCoverageRepository(
        { id, start, end -> queries.add(Triple(id, start, end)); bp },
        { id, start, end -> queries.add(Triple(id, start, end)); glucose },
        { id, start, end -> queries.add(Triple(id, start, end)); weight },
    )

    private fun reading(time: Instant, member: String = "owner") =
        BpReading(memberId = member, timestamp = time, systolic = 120, diastolic = 80)

    @Test
    fun allThreeTypesShareTheirQueryBetweenTodayAndWeekAcrossTheNewYear() = runTest {
        val monday = LocalDate.of(2025, 12, 29).atStartOfDay(zone).toInstant()
        val tomorrow = day.plusDays(1).atStartOfDay(zone).toInstant()
        bp.value = listOf(reading(monday), reading(today.start), reading(noon))
        glucose.value = listOf(GlucoseReading(memberId = "owner", timestamp = monday, valueMgdl = 110.0))
        weight.value = listOf(WeightReading(memberId = "owner", timestamp = noon, valueKg = 70.0))
        val result = today.measurements(repository, clocks).first()

        assertEquals(List(3) { Triple("owner", monday, tomorrow.minusMillis(1)) }, queries)
        assertTrue(result.week.values.all { it.checkedDays == 4 })
        assertEquals(2, result.week.getValue(ReadingType.Bp).recordedDays)
        assertEquals(1, result.week.getValue(ReadingType.Glucose).recordedDays)
        assertEquals(1, result.week.getValue(ReadingType.Weight).recordedDays)
        assertEquals(bp.value.drop(1), result.today.bp)
        assertTrue(result.today.glucose.isEmpty())
        assertEquals(weight.value, result.today.weight)
    }

    @Test
    fun foreignReadingsAreExcludedFromBothDailyAndWeeklyCards() = runTest {
        val other = reading(noon, "other")
        bp.value = listOf(other)
        glucose.value = listOf(GlucoseReading(memberId = "other", timestamp = noon, valueMgdl = 110.0))
        weight.value = listOf(WeightReading(memberId = "other", timestamp = noon, valueKg = 70.0))
        val result = today.measurements(repository, clocks).first()
        assertTrue(result.week.values.all { it.recordedDays == 0 })
        assertTrue(result.today.bp.isEmpty() && result.today.glucose.isEmpty() && result.today.weight.isEmpty())

        val switched = TodayWindow("other", day, zone).measurements(repository, clocks).first()
        assertTrue(switched.week.values.all { it.recordedDays == 1 })
        assertEquals(other, switched.today.bp.single())
        assertTrue(queries.takeLast(3).all { it.first == "other" })
    }

    @Test
    fun ticksAndEditsUpdateBothCardsWithoutRequerying() = runTest {
        val states = mutableListOf<TodayMeasurements>()
        today.measurements(repository, clocks).onEach { states.add(it) }.launchIn(backgroundScope)
        runCurrent()
        val next = reading(noon.plusSeconds(60))
        bp.value = listOf(next)
        runCurrent()
        assertTrue(states.last().today.bp.isEmpty())
        assertEquals(0, states.last().week.getValue(ReadingType.Bp).recordedDays)

        clocks.value = Clock.fixed(next.timestamp, zone)
        runCurrent()
        assertEquals(next, states.last().today.bp.single())
        assertEquals(1, states.last().week.getValue(ReadingType.Bp).recordedDays)

        bp.value = listOf(next.copy(timestamp = today.start.minusSeconds(1)))
        runCurrent()
        assertTrue(states.last().today.bp.isEmpty())
        assertEquals(1, states.last().week.getValue(ReadingType.Bp).recordedDays)
        bp.value = emptyList()
        runCurrent()
        assertEquals(0, states.last().week.getValue(ReadingType.Bp).recordedDays)
        assertEquals(3, queries.size)
    }
}
