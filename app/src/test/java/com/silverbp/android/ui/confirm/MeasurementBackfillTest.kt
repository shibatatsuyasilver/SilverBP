package com.silverbp.android.ui.confirm

import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.dateFromPickerMillis
import com.silverbp.android.ui.components.pickerMillis
import com.silverbp.android.ui.nav.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class MeasurementBackfillTest {
    private val memberId = "22222222-2222-2222-2222-222222222222"
    private val date = LocalDate.of(2024, 2, 29)

    @Test
    fun eachManualRouteCarriesTheSelectedDateAndMember() {
        val routes = mapOf(
            ReadingType.Bp to Routes.CONFIRM_NEW,
            ReadingType.Glucose to Routes.GLUCOSE_CONFIRM_NEW,
            ReadingType.Weight to Routes.WEIGHT_CONFIRM_NEW,
        )
        for ((type, base) in routes) {
            val route = Routes.measurementBackfill(type, date, memberId)
            assertEquals(base, route.substringBefore('?'))
            val args = route.substringAfter('?').split('&').associate {
                it.substringBefore('=') to it.substringAfter('=')
            }
            val backfill = MeasurementBackfill.fromArgs(
                base.substringAfterLast('/'),
                args[Routes.ARG_BACKFILL_DATE],
                args[Routes.ARG_BACKFILL_MEMBER],
            )
            assertEquals(MeasurementBackfill(date, memberId), backfill)
        }
    }

    @Test
    fun ordinaryEntriesCameraDraftsAndEditsDoNotUseBackfill() {
        assertNull(MeasurementBackfill.fromArgs("new", null, null))
        assertNull(MeasurementBackfill.fromArgs("draft", date.toString(), memberId))
        assertNull(MeasurementBackfill.fromArgs("33333333-3333-3333-3333-333333333333", date.toString(), memberId))
    }

    @Test
    fun backfillAndDatePickerPreserveTheLocalDateOnEitherSideOfUtcMidnight() {
        val now = Instant.parse("2026-12-25T16:05:00Z")
        for (zone in listOf(ZoneId.of("Asia/Taipei"), ZoneId.of("America/Los_Angeles"))) {
            val instant = MeasurementBackfill(date, memberId).timestamp(Clock.fixed(now, zone))
            assertEquals(date, instant.atZone(zone).toLocalDate())
            assertEquals(now.atZone(zone).toLocalTime(), instant.atZone(zone).toLocalTime())
            val picker = instant.atZone(zone).toLocalDate().pickerMillis()
            assertEquals(Instant.parse("2024-02-29T00:00:00Z").toEpochMilli(), picker)
            assertEquals(date, dateFromPickerMillis(picker))
        }
    }

    @Test
    fun dstGapMovesForwardOnTheRequestedDayAndOverlapKeepsTheOffset() {
        val zone = ZoneId.of("America/New_York")
        val spring = MeasurementBackfill(LocalDate.of(2024, 3, 10), memberId)
        val gap = spring.timestamp(Clock.fixed(Instant.parse("2024-03-11T06:30:00Z"), zone))
        assertEquals(spring.date, gap.atZone(zone).toLocalDate())
        assertEquals(LocalTime.of(3, 30), gap.atZone(zone).toLocalTime())

        val fall = MeasurementBackfill(LocalDate.of(2024, 11, 3), memberId)
        val overlap = fall.timestamp(Clock.fixed(Instant.parse("2024-11-04T06:30:00Z"), zone))
        assertEquals(Instant.parse("2024-11-03T06:30:00Z"), overlap)
    }
}
