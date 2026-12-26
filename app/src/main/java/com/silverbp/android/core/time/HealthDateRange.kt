package com.silverbp.android.core.time

import java.time.LocalDate
import java.time.ZoneId

/** A calendar selection, independent of the time zone in which it is queried. */
sealed interface HealthDateRange {
    enum class Preset : HealthDateRange {
        All, Today, ThisWeek, ThisMonth, Last30, Last90,
    }

    data class Custom(val start: LocalDate, val endInclusive: LocalDate) : HealthDateRange {
        init {
            require(start <= endInclusive) { "Start date must be on or before end date" }
        }
    }

    /** Count today as day one of a rolling period. Weeks start on Monday. */
    fun window(today: LocalDate, zone: ZoneId): HealthDateWindow {
        val start = when (this) {
            Preset.All -> return HealthDateWindow.All
            Preset.Today -> today
            Preset.ThisWeek -> weekToDate(today).start
            Preset.ThisMonth -> today.withDayOfMonth(1)
            Preset.Last30 -> lastDays(today, 30).start
            Preset.Last90 -> lastDays(today, 90).start
            is Custom -> this.start
        }
        val end = when (this) {
            is Custom -> endInclusive
            Preset.ThisMonth -> today.withDayOfMonth(today.lengthOfMonth())
            else -> today
        }
        return HealthDateWindow(
            startInclusive = start.atStartOfDay(zone).toInstant().toEpochMilli(),
            // Calendar arithmetic keeps 23- and 25-hour days intact.
            endExclusive = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }

    // Preserve the existing DateRange.Today etc. API for history and analysis.
    companion object {
        fun lastDays(today: LocalDate, count: Int): Custom {
            require(count > 0)
            return Custom(today.minusDays(count - 1L), today)
        }

        fun weekToDate(today: LocalDate): Custom = lastDays(today, today.dayOfWeek.value)

        val All: HealthDateRange get() = Preset.All
        val Today: HealthDateRange get() = Preset.Today
        val ThisWeek: HealthDateRange get() = Preset.ThisWeek
        val ThisMonth: HealthDateRange get() = Preset.ThisMonth
        val Last30: HealthDateRange get() = Preset.Last30
        val Last90: HealthDateRange get() = Preset.Last90
    }
}
