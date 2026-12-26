package com.silverbp.android.core.measurement

import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.MeasurementQuality
import com.silverbp.android.core.Posture
import java.time.Instant

/** Immutable attribution for one trip through capture and confirmation. */
data class BpSessionStep(
    val sessionId: String,
    val memberId: String,
    val sequence: Int,
    val targetCount: Int,
    val intervalSeconds: Int,
    val arm: Arm,
    val posture: Posture,
    val beforeMedication: Boolean,
)

/** A projection over the remaining original rows, in their original sequence. */
@ConsistentCopyVisibility
data class BpMeasurementSession internal constructor(
    val sessionId: String,
    val memberId: String,
    val targetCount: Int,
    val intervalSeconds: Int,
    val readings: List<BpReading>,
    val endedAt: Instant?,
    val averageSystolic: Int,
    val averageDiastolic: Int,
    val averagePulse: Int?,
    val systolicDifference: Int,
    val diastolicDifference: Int,
) {
    val latest: BpReading get() = readings.last()
    val lastSequence: Int get() = requireNotNull(latest.measurementSequence)
    val isComplete: Boolean get() = readings.size == targetCount
    // A deletion can leave a gap. Never reuse a slot or reopen a finished session.
    val isEnded: Boolean get() = endedAt != null || lastSequence >= targetCount
    val differsTooMuch: Boolean
        get() = MeasurementQuality.differsTooMuch(systolicDifference, diastolicDifference)
    val latestIsCrisis: Boolean get() = MeasurementQuality.isCrisis(latest.systolic, latest.diastolic)

    fun nextStep(): BpSessionStep? = if (isEnded) null else BpSessionStep(
        sessionId, memberId, lastSequence + 1, targetCount, intervalSeconds,
        latest.arm, latest.posture, latest.beforeMedication,
    )
}
