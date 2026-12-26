package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

class MeasurementCoverageEngineTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 31)
    private val daily = MeasurementCoverageRule("owner", ReadingType.Bp, HealthDateRange.Custom(day, day))
    private val twice = daily.copy(plan = CoveragePlan(CoverageSlot.MorningEvening))
    private val nextMidnight = day.plusDays(1).atStartOfDay(zone).toInstant()

    private fun at(time: String, date: LocalDate = day) = date.atTime(LocalTime.parse(time)).atZone(zone).toInstant()
    private fun bp(time: Instant) = BpReading(memberId = "owner", systolic = 120, diastolic = 80, timestamp = time)
    private fun glucose(context: MeasureContext) = GlucoseReading(
        memberId = "owner", valueMgdl = 100.0, timestamp = at("08:00"), measureContext = context,
    )
    private fun weight(time: Instant) = WeightReading(memberId = "owner", valueKg = 60.0, timestamp = time)

    private fun evaluate(
        rule: MeasurementCoverageRule = daily,
        rows: MeasurementReadings = MeasurementReadings(),
        now: Instant = nextMidnight,
        timeZone: ZoneId = zone,
    ) = MeasurementCoverageEngine.evaluate(rule, rows, Clock.fixed(now, timeZone))

    @Test fun emptyMonthsContainEveryCalendarDateIncludingLeapDay() {
        for ((month, length) in mapOf(
            YearMonth.of(2025, 2) to 28, YearMonth.of(2024, 2) to 29,
            YearMonth.of(2026, 4) to 30, YearMonth.of(2026, 12) to 31,
        )) {
            val range = HealthDateRange.Custom(month.atDay(1), month.atEndOfMonth())
            val result = evaluate(daily.copy(range = range))
            assertEquals((1..length).map(month::atDay), result.days.map { it.date })
            assertTrue(result.days.all { it.status == CoverageStatus.NoRecord })
            assertEquals(length, result.summary.checkedDays)
            assertEquals(length, result.summary.missingSlots)
            assertEquals(0.0, result.summary.recordRate!!, 0.0)
            assertEquals(0.0, result.summary.completionRate!!, 0.0)
        }
    }

    @Test fun midnightMovesToJanuaryFirstAndDoesNotCompleteDecemberTwice() {
        val range = HealthDateRange.Custom(day, day.plusDays(1))
        val rows = MeasurementReadings(bp = listOf(bp(nextMidnight.minusMillis(1)), bp(nextMidnight)))
        val result = evaluate(daily.copy(range = range), rows, nextMidnight)
        assertEquals(listOf(day, LocalDate.of(2027, 1, 1)), result.days.map { it.date })
        assertEquals(listOf(1, 1), result.days.map { it.readingCount })
        assertEquals(listOf(1, 0), result.days.map { it.expectedSlots.size })
        assertEquals(CoverageSummary(2, 2, 2, 1, 1), result.summary)
    }

    @Test fun timeWindowsIncludeStartAndExcludeEndEvenWhenAdjacent() {
        val rule = daily.copy(plan = CoveragePlan(listOf(CoverageSlot(300, 720), CoverageSlot(720, 780))))
        val rows = listOf("04:59:59", "05:00", "11:59:59.999", "12:00", "13:00").map { bp(at(it)) }
        val result = evaluate(rule, MeasurementReadings(bp = rows)).days.single()
        assertEquals(listOf(2, 1), result.slots.map { it.count })
        assertEquals(3, result.readingCount)
        assertEquals(5, result.readings.bp.size)
        assertEquals(CoverageStatus.Complete, result.status)
    }

    @Test fun unfinishedEveningEntersTheDenominatorOnlyAtItsEnd() {
        val rows = MeasurementReadings(bp = listOf(bp(at("07:00"))))
        val morning = evaluate(twice, rows, at("11:59"))
        assertEquals(1, morning.summary.recordedDays)
        assertNull(morning.summary.completionRate)
        val noon = evaluate(twice, rows, at("12:00"))
        assertEquals(1, noon.summary.dueSlots)
        assertEquals(1, noon.summary.completedSlots)
        assertEquals(1.0, noon.summary.completionRate!!, 0.0)
        assertEquals(CoverageStatus.Partial, noon.days.single().status)
        val evening = evaluate(twice, rows, at("21:59:59.999"))
        assertTrue(evening.days.single().missingSlots.isEmpty())
        assertEquals(0, evening.summary.missingSlots)
        val finished = evaluate(twice, rows, at("22:00"))
        assertEquals(CoverageSlot.MorningEvening.last(), finished.days.single().missingSlots.single().slot)
        assertEquals(0.5, finished.summary.completionRate!!, 0.0)
    }

    @Test fun futureTimestampsAndFutureDaysCannotInflateOrLowerCoverage() {
        val rows = MeasurementReadings(bp = listOf(bp(at("20:00")), bp(nextMidnight)))
        val rule = twice.copy(range = HealthDateRange.Custom(day, day.plusDays(3)))
        val before = evaluate(rule, rows, at("07:00"))
        assertTrue(before.days.all { it.status == CoverageStatus.NotDue && it.missingSlots.isEmpty() })
        assertEquals(CoverageSummary(1, 0, 0, 0, 0), before.summary)
        val future = evaluate(rule, rows, at("00:00").minusMillis(1))
        assertNull(future.summary.recordRate)
        assertNull(future.summary.completionRate)
        assertEquals(0, future.summary.missingSlots)
    }

    @Test fun requiredCountIsASingleThresholdEvenWhenExceeded() {
        val rule = twice.copy(plan = CoveragePlan(CoverageSlot.MorningEvening.map { it.copy(requiredCount = 2) }))
        val morning = List(4) { bp(at("09:00")) }
        val partial = evaluate(rule, MeasurementReadings(bp = morning + bp(at("18:00"))))
        assertEquals(1, partial.days.single().missingSlots.single().count)
        assertEquals(5, partial.days.single().readingCount)
        assertEquals(0.5, partial.summary.completionRate!!, 0.0)
        val complete = evaluate(rule, MeasurementReadings(bp = morning + List(3) { bp(at("18:00")) }))
        assertEquals(1.0, complete.summary.completionRate!!, 0.0)
        assertEquals(1, complete.summary.completeDays)
        assertTrue(complete.days.single().missingSlots.isEmpty())
    }

    @Test fun aPartialDayIsRecordedButHasOnlyOneCompletedSlot() {
        val rule = twice.copy(range = HealthDateRange.Custom(day.minusDays(2), day))
        val rows = MeasurementReadings(bp = listOf(
            bp(at("08:00", day.minusDays(1))), bp(at("07:00")), bp(at("20:00")),
        ))
        val result = evaluate(rule, rows)
        assertEquals(
            listOf(CoverageStatus.NoRecord, CoverageStatus.Partial, CoverageStatus.Complete),
            result.days.map { it.status },
        )
        assertEquals(CoverageSummary(3, 2, 1, 6, 3), result.summary)
        assertEquals(2.0 / 3.0, result.summary.recordRate!!, 0.0)
        assertEquals(0.5, result.summary.completionRate!!, 0.0)
    }

    @Test fun switchedMemberHasIndependentDetailsAndSlotCountsForAllTypes() {
        val rows = MeasurementReadings(
            bp = listOf(bp(at("10:00")), bp(at("20:00")).copy(memberId = "other")),
            glucose = listOf(glucose(MeasureContext.Fasting).copy(memberId = "other")),
            weight = listOf(weight(at("10:00"))),
        )
        val owner = evaluate(twice, rows).days.single()
        val other = evaluate(twice.copy(memberId = "other"), rows).days.single()
        assertEquals(listOf(1, 0), owner.slots.map { it.count })
        assertEquals(listOf(0, 1), other.slots.map { it.count })
        assertTrue(owner.readings.glucose.isEmpty())
        assertTrue(other.readings.weight.isEmpty())
        assertEquals("owner", owner.readings.bp.single().memberId)
        assertEquals("other", other.readings.glucose.single().memberId)
        assertEquals(0, evaluate(daily.copy(measurementType = ReadingType.Glucose), rows).summary.recordedDays)
    }

    @Test fun glucoseContextsAreIndependentAndUnselectedContextsRemainVisibleInDetails() {
        val slots = listOf(MeasureContext.Fasting, MeasureContext.AfterMeal, MeasureContext.Bedtime)
            .map { CoverageSlot(context = it) }
        val rule = daily.copy(measurementType = ReadingType.Glucose, plan = CoveragePlan(slots))
        val rows = listOf(MeasureContext.Fasting, MeasureContext.Fasting, MeasureContext.AfterMeal, MeasureContext.Random)
        val result = evaluate(rule, MeasurementReadings(glucose = rows.map(::glucose)))
        assertEquals(listOf(2, 1, 0), result.days.single().slots.map { it.count })
        assertEquals(4, result.days.single().readings.glucose.size)
        assertEquals(3, result.days.single().readingCount)
        assertEquals(MeasureContext.Bedtime, result.days.single().missingSlots.single().slot.context)
        assertEquals(2.0 / 3.0, result.summary.completionRate!!, 0.0)
        val unmatched = evaluate(rule, MeasurementReadings(glucose = listOf(glucose(MeasureContext.BeforeMeal))))
        assertEquals(0, unmatched.summary.recordedDays)
        assertEquals(CoverageStatus.NoRecord, unmatched.days.single().status)
    }

    @Test fun weightWeekdaysAndExclusionsRemoveDaysFromBothRatesButRetainDetailRows() {
        val range = HealthDateRange.Custom(day.minusDays(6), day)
        val plan = CoveragePlan(weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), excludedDates = setOf(day))
        val rule = MeasurementCoverageRule("owner", ReadingType.Weight, range, plan)
        val rows = MeasurementReadings(weight = listOf(weight(at("09:00")), weight(at("09:00", day.minusDays(3)))))
        val result = evaluate(rule, rows)
        assertEquals(CoverageSummary(1, 1, 1, 1, 1), result.summary)
        assertEquals(6, result.days.count { it.status == CoverageStatus.Excluded })
        assertEquals(1, result.days.last().readings.weight.size)
        val allExcluded = evaluate(rule.copy(plan = plan.copy(weekdays = setOf(DayOfWeek.THURSDAY))), rows)
        assertNull(allExcluded.summary.recordRate)
        assertNull(allExcluded.summary.completionRate)
        assertTrue(allExcluded.days.all { it.missingSlots.isEmpty() })
    }

    @Test fun sameInstantBelongsToDifferentDatesWhenTraveling() {
        val rows = MeasurementReadings(bp = listOf(bp(at("00:15"))))
        val rule = daily.copy(range = HealthDateRange.Custom(day.minusDays(1), day))
        val now = nextMidnight.plusSeconds(86400)
        assertEquals(listOf(0, 1), evaluate(rule, rows, now).days.map { it.readingCount })
        val other = evaluate(rule, rows, now, ZoneId.of("America/New_York"))
        assertEquals(listOf(1, 0), other.days.map { it.readingCount })
    }

    @Test fun repeatedHourIsOneSlotWithTwoPossibleReadingsAndALaterDeadline() {
        val date = LocalDate.of(2026, 11, 1)
        val newYork = ZoneId.of("America/New_York")
        val rule = daily.copy(
            range = HealthDateRange.Custom(date, date),
            plan = CoveragePlan(listOf(CoverageSlot(60, 90, requiredCount = 2))),
        )
        val rows = MeasurementReadings(bp = listOf(
            bp(Instant.parse("2026-11-01T05:15:00Z")), bp(Instant.parse("2026-11-01T06:15:00Z")),
        ))
        val first = evaluate(rule, rows, Instant.parse("2026-11-01T05:45:00Z"), newYork)
        assertFalse(first.days.single().slots.single().due)
        assertEquals(1, first.days.single().readingCount)
        val second = evaluate(rule, rows, Instant.parse("2026-11-01T06:30:00Z"), newYork)
        assertEquals(CoverageSummary(1, 1, 1, 1, 1), second.summary)
        assertEquals(2, second.days.single().readingCount)
    }

    @Test fun skippedSpringDeadlineBecomesDueAtTheClockJump() {
        val date = LocalDate.of(2026, 3, 8)
        val newYork = ZoneId.of("America/New_York")
        val rule = daily.copy(
            range = HealthDateRange.Custom(date, date),
            plan = CoveragePlan(listOf(CoverageSlot(60, 150))),
        )
        val jump = Instant.parse("2026-03-08T07:00:00Z")
        assertEquals(0, evaluate(rule, now = jump.minusMillis(1), timeZone = newYork).summary.missingSlots)
        assertEquals(1, evaluate(rule, now = jump, timeZone = newYork).summary.missingSlots)
    }

    @Test fun invalidOrDoubleCountingPlansAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { CoverageSlot(100, 100) }
        assertThrows(IllegalArgumentException::class.java) { CoverageSlot(-1, 10) }
        assertThrows(IllegalArgumentException::class.java) { CoverageSlot(0, 1441) }
        assertThrows(IllegalArgumentException::class.java) { CoverageSlot(requiredCount = 0) }
        assertThrows(IllegalArgumentException::class.java) { CoveragePlan(listOf(CoverageSlot(0, 61), CoverageSlot(60))) }
        assertThrows(IllegalArgumentException::class.java) {
            CoveragePlan(listOf(CoverageSlot(), CoverageSlot(context = MeasureContext.Fasting)))
        }
    }
}
