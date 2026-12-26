package com.silverbp.android.ui.confirm

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/** Initial values for a new manual entry. A restored or edited draft always takes precedence. */
data class MeasurementBackfill(val date: LocalDate, val memberId: String) {
    /** Retain local wall time and resolve the offset on the selected date, including DST gaps. */
    fun timestamp(clock: Clock = Clock.systemDefaultZone()): Instant =
        ZonedDateTime.now(clock).with(date).toInstant()

    companion object {
        fun fromArgs(id: String?, date: String?, memberId: String?): MeasurementBackfill? {
            if (id != "new" || date == null || memberId.isNullOrBlank()) return null
            return MeasurementBackfill(LocalDate.parse(date), memberId)
        }
    }
}
