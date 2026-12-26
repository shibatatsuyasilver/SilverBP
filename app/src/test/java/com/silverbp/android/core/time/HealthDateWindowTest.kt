package com.silverbp.android.core.time

import com.silverbp.android.ui.history.DataRangeFilterStore
import com.silverbp.android.ui.history.DateRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HealthDateWindowTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val today = LocalDate.of(2024, 3, 2)

    @Test
    fun customRangeIncludesEachSelectedLocalDateAndExcludesBothNeighbours() {
        val range = HealthDateRange.Custom(LocalDate.of(2024, 2, 28), LocalDate.of(2024, 3, 1))
        val window = range.window(today, taipei)
        val start = Instant.parse("2024-02-27T16:00:00Z")
        val end = Instant.parse("2024-03-01T16:00:00Z")
        assertEquals(start.toEpochMilli(), window.startInclusive)
        assertEquals(end.toEpochMilli(), window.endExclusive)
        assertFalse(start.minusMillis(1) in window)
        assertTrue(start in window)
        assertTrue(Instant.parse("2024-02-29T13:00:00Z") in window)
        assertTrue(end.minusMillis(1) in window)
        assertFalse(end in window)
    }

    @Test
    fun sameDayIsEquivalentToToday() {
        val oneDay = HealthDateRange.Custom(today, today).window(today, taipei)
        assertEquals(HealthDateRange.Today.window(today, taipei), oneDay)
        assertEquals(Duration.ofDays(1).toMillis(), oneDay.endExclusive - oneDay.startInclusive)
    }

    @Test
    fun startAfterEndCannotBeApplied() {
        assertThrows(IllegalArgumentException::class.java) {
            HealthDateRange.Custom(today, today.minusDays(1))
        }
    }

    @Test
    fun rollingWindowsCountExactlyThirtyOrNinetyDatesIncludingToday() {
        for ((range, count) in listOf(HealthDateRange.Last30 to 30, HealthDateRange.Last90 to 90)) {
            val window = range.window(today, taipei)
            for (offset in -1..count) {
                val date = today.minusDays(offset.toLong())
                val shouldMatch = offset in 0 until count
                assertEquals(shouldMatch, date.atStartOfDay(taipei).toInstant() in window)
                assertEquals(shouldMatch, date.atTime(23, 59, 59).atZone(taipei).toInstant() in window)
            }
        }
    }

    @Test
    fun calendarPresetsKeepMondayWeekStartAndWholeMonth() {
        val monday = LocalDate.of(2024, 2, 26)
        val week = HealthDateRange.ThisWeek.window(today, taipei)
        assertEquals(HealthDateRange.Custom(monday, today).window(today, taipei), week)
        val month = HealthDateRange.ThisMonth.window(today, taipei)
        assertEquals(HealthDateRange.Custom(today.withDayOfMonth(1), today.withDayOfMonth(31)).window(today, taipei), month)
    }

    @Test
    fun midnightBoundariesFollowDaylightSavingChanges() {
        val newYork = ZoneId.of("America/New_York")
        for ((day, hours) in listOf(LocalDate.of(2024, 3, 10) to 23L, LocalDate.of(2024, 11, 3) to 25L)) {
            val window = HealthDateRange.Custom(day, day).window(today, newYork)
            assertEquals(Duration.ofHours(hours).toMillis(), window.endExclusive - window.startInclusive)
            val nextDay = day.plusDays(1).atStartOfDay(newYork).toInstant()
            assertTrue(nextDay.minusMillis(1) in window)
            assertFalse(nextDay in window)
        }
    }

    @Test
    fun allTimeIncludesPreEpochAndFutureDates() {
        val all = HealthDateRange.All.window(today, taipei)
        assertTrue(Instant.parse("1969-01-01T00:00:00Z") in all)
        assertTrue(Instant.parse("2100-01-01T00:00:00Z") in all)
    }

    @Test
    fun sharedStoreReplaysCustomAndCanResetToAll() {
        val store = DataRangeFilterStore()
        assertEquals(DateRange.All, store.range.value)
        val selected = HealthDateRange.Custom(today.minusDays(5), today)
        store.set(selected)
        assertEquals(selected, store.range.value)
        store.set(DateRange.All)
        assertEquals(HealthDateWindow.All, store.range.value.window(today, taipei))
    }
}
