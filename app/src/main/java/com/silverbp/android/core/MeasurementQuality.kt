package com.silverbp.android.core

import java.time.Duration
import kotlin.math.abs

/** A consistency hint, not a diagnostic threshold or a reason to discard a reading. */
object MeasurementQuality {
    const val WINDOW_MINUTES = 10L
    const val DIFFERENCE_MMHG = 10
    const val MIN_INTERVAL_SECONDS = 60L

    fun isCrisis(systolic: Int, diastolic: Int): Boolean = systolic >= 180 || diastolic >= 120

    fun differsTooMuch(systolicDifference: Int, diastolicDifference: Int): Boolean =
        systolicDifference > DIFFERENCE_MMHG || diastolicDifference > DIFFERENCE_MMHG

    data class Comparison(val previous: BpReading, val systolicDifference: Int, val diastolicDifference: Int, val secondsApart: Long) {
        val differsTooMuch: Boolean get() = MeasurementQuality.differsTooMuch(systolicDifference, diastolicDifference)
        val tooSoon: Boolean get() = secondsApart < MIN_INTERVAL_SECONDS
        val needsReminder: Boolean get() = differsTooMuch || tooSoon
    }

    fun compare(current: BpReading, recent: List<BpReading>): Comparison? {
        if (current.systolic <= 0 || current.diastolic <= 0) return null
        val previous = recent.filter {
            it.id != current.id && it.memberId == current.memberId && it.timestamp < current.timestamp
        }.maxByOrNull { it.timestamp } ?: return null
        val interval = Duration.between(previous.timestamp, current.timestamp)
        if (interval > Duration.ofMinutes(WINDOW_MINUTES)) return null
        if (previous.arm != current.arm || previous.posture != current.posture ||
            previous.beforeMedication != current.beforeMedication ||
            previous.systolic <= 0 || previous.diastolic <= 0
        ) return null
        return Comparison(previous, abs(current.systolic - previous.systolic),
            abs(current.diastolic - previous.diastolic), interval.seconds)
    }

    fun shouldRemeasure(current: BpReading, recent: List<BpReading>): Boolean = compare(current, recent)?.differsTooMuch == true

    /** Shared save/UI decision, keeping editing, explicit acceptance and crisis precedence testable. */
    fun reminder(current: BpReading, recent: List<BpReading>, editing: Boolean, accepted: Boolean): Comparison? {
        if (editing || accepted || isCrisis(current.systolic, current.diastolic)) return null
        return compare(current, recent)?.takeIf { it.needsReminder }
    }
}
