package com.silverbp.android.core

import java.time.Duration
import kotlin.math.abs

/** A consistency hint, not a diagnostic threshold or a reason to discard a reading. */
object MeasurementQuality {
    const val WINDOW_MINUTES = 10L
    const val DIFFERENCE_MMHG = 10

    fun shouldRemeasure(current: BpReading, recent: List<BpReading>): Boolean {
        if (current.systolic <= 0 || current.diastolic <= 0) return false
        val previous = recent.filter {
            it.id != current.id && it.memberId == current.memberId && it.timestamp < current.timestamp
        }.maxByOrNull { it.timestamp } ?: return false
        if (Duration.between(previous.timestamp, current.timestamp) > Duration.ofMinutes(WINDOW_MINUTES)) return false
        if (previous.arm != current.arm || previous.posture != current.posture ||
            previous.beforeMedication != current.beforeMedication ||
            previous.systolic <= 0 || previous.diastolic <= 0
        ) return false
        return abs(current.systolic - previous.systolic) > DIFFERENCE_MMHG ||
            abs(current.diastolic - previous.diastolic) > DIFFERENCE_MMHG
    }
}
