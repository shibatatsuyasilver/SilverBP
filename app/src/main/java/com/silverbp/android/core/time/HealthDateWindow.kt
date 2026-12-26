package com.silverbp.android.core.time

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Half-open epoch millisecond interval shared by Room and in-memory analytics. */
data class HealthDateWindow(val startInclusive: Long, val endExclusive: Long) {
    operator fun contains(timestamp: Instant): Boolean =
        timestamp.toEpochMilli() in startInclusive until endExclusive

    companion object {
        val All = HealthDateWindow(Long.MIN_VALUE, Long.MAX_VALUE)
    }
}

/** Cold so date-dependent screens only schedule midnight updates while observed. */
fun localDayFlow(): Flow<LocalDate> = flow {
    while (true) {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        emit(today)
        val tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant()
        delay((tomorrow.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(1L))
    }
}

/** Follow slot deadlines, midnight and zone changes while the calendar is visible. */
internal fun calendarTicks() = flow {
    while (true) {
        val clock = Clock.systemDefaultZone()
        emit(clock)
        delay(60_000L - Math.floorMod(clock.millis(), 60_000L))
    }
}
