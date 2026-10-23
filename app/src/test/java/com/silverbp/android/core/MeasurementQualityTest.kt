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
}
