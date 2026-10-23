package com.silverbp.android.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class MeasurementQualityTest {
    private val previous = BpReading(systolic = 120, diastolic = 80, timestamp = Instant.EPOCH, memberId = "a")
    private val current = previous.copy(id = java.util.UUID.randomUUID(), timestamp = Instant.EPOCH.plusSeconds(60))

    @Test
    fun `either pressure differing by more than ten triggers hint`() {
        assertFalse(MeasurementQuality.shouldRemeasure(current.copy(systolic = 130, diastolic = 70), listOf(previous)))
        assertTrue(MeasurementQuality.shouldRemeasure(current.copy(systolic = 131), listOf(previous)))
        assertTrue(MeasurementQuality.shouldRemeasure(current.copy(diastolic = 69), listOf(previous)))
    }

    @Test
    fun `only recent prior reading of same member and conditions is compared`() {
        val high = current.copy(systolic = 145)
        assertTrue(MeasurementQuality.shouldRemeasure(high.copy(timestamp = Instant.EPOCH.plusSeconds(600)), listOf(previous)))
        assertFalse(MeasurementQuality.shouldRemeasure(high.copy(timestamp = Instant.EPOCH.plusSeconds(601)), listOf(previous)))
        for (other in listOf(
            previous.copy(memberId = "b"), previous.copy(arm = Arm.Right),
            previous.copy(posture = Posture.Standing), previous.copy(beforeMedication = false),
            previous.copy(timestamp = high.timestamp), previous.copy(timestamp = high.timestamp.plusSeconds(1)),
            previous.copy(id = high.id), previous.copy(systolic = 0),
        )) assertFalse(MeasurementQuality.shouldRemeasure(high, listOf(other)))
        assertFalse(MeasurementQuality.shouldRemeasure(high, emptyList()))
        assertFalse(MeasurementQuality.shouldRemeasure(high.copy(diastolic = 0), listOf(previous)))
    }

    @Test
    fun `uses nearest prior reading regardless of input ordering`() {
        val stable = previous.copy(id = java.util.UUID.randomUUID(), systolic = 144, timestamp = Instant.EPOCH.plusSeconds(30))
        val high = current.copy(systolic = 145)
        assertFalse(MeasurementQuality.shouldRemeasure(high, listOf(stable, previous)))
        assertFalse(MeasurementQuality.shouldRemeasure(high, listOf(previous, stable)))
    }

    @Test fun `comparison supplies actual differences and one minute boundary`() {
        val tooSoon = current.copy(timestamp = previous.timestamp.plusSeconds(59))
        val comparison = MeasurementQuality.reminder(tooSoon, listOf(previous), false, false)!!
        assertTrue(comparison.tooSoon)
        assertFalse(comparison.differsTooMuch)
        assertEquals(previous, comparison.previous)
        assertNull(MeasurementQuality.reminder(current, listOf(previous), false, false))
        val changed = MeasurementQuality.compare(current.copy(systolic = 135, diastolic = 68), listOf(previous))!!
        assertEquals(15, changed.systolicDifference)
        assertEquals(12, changed.diastolicDifference)
        assertEquals(60L, changed.secondsApart)
    }

    @Test fun `crisis edit and explicit save bypass the routine reminder`() {
        val changed = current.copy(systolic = 145)
        assertNotNull(MeasurementQuality.reminder(changed, listOf(previous), false, false))
        assertNull(MeasurementQuality.reminder(changed, listOf(previous), true, false))
        assertNull(MeasurementQuality.reminder(changed, listOf(previous), false, true))
        assertNull(MeasurementQuality.reminder(changed.copy(systolic = 180), listOf(previous), false, false))
        assertNull(MeasurementQuality.reminder(changed.copy(diastolic = 120), listOf(previous), false, false))
    }

    @Test fun `nearest measurement with changed conditions is not skipped for an older match`() {
        val otherArm = previous.copy(id = java.util.UUID.randomUUID(), timestamp = previous.timestamp.plusSeconds(30), arm = Arm.Right)
        assertNull(MeasurementQuality.compare(current.copy(systolic = 150), listOf(previous, otherArm)))
    }
}
