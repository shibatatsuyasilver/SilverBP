package com.silverbp.android.core.measurement

import com.silverbp.android.core.BpReading
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

object BpSessionCalculator {
    fun calculate(readings: List<BpReading>): BpMeasurementSession =
        requireNotNull(calculateOrNull(readings)) { "Expected a single member and valid BP session" }

    /** Incomplete or conflicting metadata must never group independent readings in history. */
    fun calculateOrNull(readings: List<BpReading>): BpMeasurementSession? {
        val first = readings.firstOrNull() ?: return null
        val id = first.measurementSessionId?.takeIf { it.isNotBlank() } ?: return null
        val target = first.sessionTargetCount?.takeIf { it in 2..3 } ?: return null
        val interval = first.sessionIntervalSeconds?.takeIf { it > 0 } ?: return null
        if (first.memberId.isBlank() || readings.size > target || readings.any {
                it.memberId != first.memberId || it.measurementSessionId != id ||
                    it.sessionTargetCount != target || it.sessionIntervalSeconds != interval ||
                    (it.measurementSequence ?: 0) !in 1..target
            }
        ) return null
        if (readings.distinctBy { it.measurementSequence }.size != readings.size) return null

        val pulse = readings.mapNotNull { it.pulse }
        return BpMeasurementSession(
            sessionId = id,
            memberId = first.memberId,
            targetCount = target,
            intervalSeconds = interval,
            readings = readings.sortedBy { it.measurementSequence },
            endedAt = readings.mapNotNull { it.sessionEndedAt }.maxOrNull(),
            averageSystolic = readings.map { it.systolic }.average().roundToInt(),
            averageDiastolic = readings.map { it.diastolic }.average().roundToInt(),
            averagePulse = pulse.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            systolicDifference = readings.maxOf { it.systolic } - readings.minOf { it.systolic },
            diastolicDifference = readings.maxOf { it.diastolic } - readings.minOf { it.diastolic },
        )
    }

    /** Floor elapsed time so a fraction of a second left still displays as one second. */
    fun remainingSeconds(start: Instant, intervalSeconds: Int, now: Instant): Int {
        val elapsed = Duration.between(start, now).seconds.coerceAtLeast(0)
        return (intervalSeconds - elapsed).coerceAtLeast(0).toInt()
    }
}
