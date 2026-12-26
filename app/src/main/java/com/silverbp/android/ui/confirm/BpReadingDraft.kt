package com.silverbp.android.ui.confirm

import android.graphics.Bitmap
import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.core.Posture
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import java.time.Instant

/**
 * Mutable in-memory working copy of a reading. Mirrors iOS BPReadingDraft.
 * Photo is held in memory; persisted as JPEG to filesDir/photos/ on save.
 */
data class BpReadingDraft(
    val systolic: Int = 0,
    val diastolic: Int = 0,
    val pulse: Int? = null,
    val timestamp: Instant = Instant.now(),
    val arm: Arm = Arm.Left,
    val posture: Posture = Posture.Sitting,
    val partOfDay: PartOfDay = PartOfDay.Morning,
    val beforeMedication: Boolean = true,
    val irregularHeartbeat: Boolean = false,
    val confidence: Double = 1.0,
    val note: String = "",
    val photo: Bitmap? = null,
    val photoFilename: String? = null,
    val source: Source = Source.Manual,
    /**
     * Member this reading is attributed to (v18). Defaults to the current
     * selection when a new draft is created; empty resolves to the owner in
     * [com.silverbp.android.core.BpRepository.upsert].
     */
    val memberId: String = "",
    val measurementSessionId: String? = null,
    val measurementSequence: Int? = null,
    val sessionTargetCount: Int? = null,
    val sessionIntervalSeconds: Int? = null,
    val sessionEndedAt: Instant? = null,
) {
    val isValid: Boolean
        get() = systolic in 61..259 && diastolic in 31..159 && diastolic < systolic

    /** A live session uses the phone clock even when the monitor shows an old date. */
    fun forSession(step: BpSessionStep?, measuredAt: Instant = Instant.now()): BpReadingDraft =
        if (step == null) this else copy(
            timestamp = measuredAt,
            memberId = step.memberId,
            arm = step.arm,
            posture = step.posture,
            beforeMedication = step.beforeMedication,
            measurementSessionId = step.sessionId,
            measurementSequence = step.sequence,
            sessionTargetCount = step.targetCount,
            sessionIntervalSeconds = step.intervalSeconds,
            sessionEndedAt = null,
        )

    /** Never consume a stale photo from another member, step or single-reading flow. */
    fun matches(step: BpSessionStep?): Boolean =
        if (step == null) measurementSessionId == null
        else measurementSessionId == step.sessionId && memberId == step.memberId &&
            measurementSequence == step.sequence && sessionTargetCount == step.targetCount &&
            sessionIntervalSeconds == step.intervalSeconds

    fun toReading(photoFilename: String? = null) = BpReading(
        systolic = systolic, diastolic = diastolic, pulse = pulse,
        timestamp = timestamp, arm = arm, posture = posture, partOfDay = partOfDay,
        beforeMedication = beforeMedication, irregularHeartbeat = irregularHeartbeat,
        confidence = confidence, note = note, photoFilename = photoFilename ?: this.photoFilename,
        source = source, memberId = memberId,
        measurementSessionId = measurementSessionId, measurementSequence = measurementSequence,
        sessionTargetCount = sessionTargetCount, sessionIntervalSeconds = sessionIntervalSeconds,
        sessionEndedAt = sessionEndedAt,
    )

    companion object {
        fun fromReading(r: BpReading) = BpReadingDraft(
            systolic = r.systolic, diastolic = r.diastolic, pulse = r.pulse,
            timestamp = r.timestamp, arm = r.arm, posture = r.posture, partOfDay = r.partOfDay,
            beforeMedication = r.beforeMedication, irregularHeartbeat = r.irregularHeartbeat,
            confidence = r.confidence, note = r.note, photoFilename = r.photoFilename,
            source = r.source, memberId = r.memberId,
            measurementSessionId = r.measurementSessionId, measurementSequence = r.measurementSequence,
            sessionTargetCount = r.sessionTargetCount, sessionIntervalSeconds = r.sessionIntervalSeconds,
            sessionEndedAt = r.sessionEndedAt,
        )
    }
}

/** Do not relabel a stale family or consecutive-session camera draft as the owner's. */
internal fun BpReadingDraft?.forWorkout(ownerId: String, now: Instant = Instant.now()): BpReadingDraft {
    val draft = this?.takeIf { it.matches(null) && (it.memberId.isBlank() || it.memberId == ownerId) }
    return (draft ?: BpReadingDraft(timestamp = now)).copy(memberId = ownerId)
}
