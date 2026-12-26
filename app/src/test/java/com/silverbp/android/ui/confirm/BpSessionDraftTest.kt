package com.silverbp.android.ui.confirm

import com.silverbp.android.core.Arm
import com.silverbp.android.core.Posture
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BpSessionDraftTest {
    private val step = BpSessionStep(
        sessionId = "session",
        memberId = "family",
        sequence = 2,
        targetCount = 3,
        intervalSeconds = 120,
        arm = Arm.Right,
        posture = Posture.Standing,
        beforeMedication = false,
    )
    private val captured = BpReadingDraft(
        systolic = 132,
        diastolic = 81,
        pulse = 72,
        timestamp = Instant.EPOCH,
        source = Source.CameraGemma,
        confidence = 0.85,
        irregularHeartbeat = true,
    )
    private val measuredAt = Instant.parse("2026-12-26T16:00:00Z")

    @Test fun cameraAndManualFallbackCarryTheSameSettings() {
        for (input in listOf(captured, BpReadingDraft())) {
            val reading = input.forSession(step, measuredAt).toReading()
            assertEquals(measuredAt, reading.timestamp)
            assertEquals(step.memberId, reading.memberId)
            assertEquals(step.arm, reading.arm)
            assertEquals(step.posture, reading.posture)
            assertFalse(reading.beforeMedication)
            assertEquals(step.sessionId, reading.measurementSessionId)
            assertEquals(step.sequence, reading.measurementSequence)
            assertEquals(step.targetCount, reading.sessionTargetCount)
            assertEquals(step.intervalSeconds, reading.sessionIntervalSeconds)
            assertNull(reading.sessionEndedAt)
            assertEquals(input.source, reading.source)
            assertEquals(input.confidence, reading.confidence, 0.0)
            assertEquals(input.systolic, reading.systolic)
            assertEquals(input.diastolic, reading.diastolic)
            assertEquals(input.pulse, reading.pulse)
            assertEquals(input.irregularHeartbeat, reading.irregularHeartbeat)
        }
    }

    @Test fun staleCaptureCannotBeUsedForAnotherStepMemberOrStandaloneReading() {
        val draft = captured.forSession(step)
        assertTrue(draft.matches(step))
        assertFalse(draft.matches(step.copy(memberId = "owner")))
        assertFalse(draft.matches(step.copy(sessionId = "other")))
        assertFalse(draft.matches(step.copy(sequence = 1)))
        assertFalse(draft.matches(step.copy(targetCount = 2)))
        assertFalse(draft.matches(step.copy(intervalSeconds = 60)))
        assertFalse(draft.matches(null))
        assertFalse(captured.matches(step))
    }

    @Test fun editingKeepsTheOriginalSequenceAndEndMarker() {
        val original = captured.forSession(step, measuredAt).toReading("photo.jpg")
            .copy(sessionEndedAt = measuredAt.plusSeconds(15))
        val draft = BpReadingDraft.fromReading(original).copy(systolic = 126, note = "updated")
        assertTrue(draft.matches(step))
        val updated = draft.toReading()
        assertEquals(126, updated.systolic)
        assertEquals("updated", updated.note)
        assertEquals(original.photoFilename, updated.photoFilename)
        assertEquals(original.sessionEndedAt, updated.sessionEndedAt)
        assertEquals(original.measurementSequence, updated.measurementSequence)
        assertEquals(original.memberId, updated.memberId)
    }

    @Test fun workoutCaptureUsesOwnerAndPreservesPhotoTimeWithoutAdoptingAnotherMembersDraft() {
        val fresh = captured.forWorkout("owner", measuredAt)
        assertEquals("owner", fresh.toReading().memberId)
        assertEquals(captured.timestamp, fresh.timestamp)
        assertEquals(measuredAt, null.forWorkout("owner", measuredAt).timestamp)
        assertEquals(captured.systolic, fresh.systolic)
        assertEquals("owner", null.forWorkout("owner", measuredAt).memberId)
        assertFalse(captured.copy(memberId = "family").forWorkout("owner").isValid)
        assertFalse(captured.forSession(step).forWorkout("owner").isValid)
    }

    @Test fun standaloneReadingRetainsMonitorTimestampAndNoSessionFields() {
        val single = captured.forSession(null, measuredAt)
        assertSame(captured, single)
        assertTrue(single.matches(null))
        val reading = single.toReading()
        assertEquals(Instant.EPOCH, reading.timestamp)
        assertNull(reading.measurementSessionId)
        assertNull(reading.measurementSequence)
        assertNull(reading.sessionTargetCount)
        assertNull(reading.sessionIntervalSeconds)
        assertNull(reading.sessionEndedAt)
    }
}
