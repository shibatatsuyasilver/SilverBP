package com.silverbp.android.core.measurement

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.MeasurementQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

class BpSessionCalculatorTest {
    private val start = Instant.parse("2026-01-31T23:59:30Z")
    private val first = BpReading(
        memberId = "owner", systolic = 132, diastolic = 81, pulse = 72, timestamp = start,
        measurementSessionId = UUID.randomUUID().toString(), measurementSequence = 1,
        sessionTargetCount = 2, sessionIntervalSeconds = 60,
    )
    private val second = first.copy(
        id = UUID.randomUUID(), systolic = 126, diastolic = 77, pulse = 75,
        timestamp = start.plusSeconds(60), measurementSequence = 2,
    )

    @Test fun twoReadingsHaveOneDerivedAverageAndOriginalsInOrder() {
        val group = BpSessionCalculator.calculate(listOf(second, first))
        assertEquals(listOf(first, second), group.readings)
        assertEquals(129, group.averageSystolic)
        assertEquals(79, group.averageDiastolic)
        assertEquals(74, group.averagePulse)
        assertEquals(6, group.systolicDifference)
        assertEquals(4, group.diastolicDifference)
        assertTrue(group.isComplete)
        assertTrue(group.isEnded)
        assertNull(group.nextStep())
    }

    @Test fun threeReadingsUseOriginalSequenceEvenAfterTimestampEditAndSkipMissingPulse() {
        val one = first.copy(sessionTargetCount = 3, timestamp = start.plusSeconds(3600))
        val two = second.copy(sessionTargetCount = 3, pulse = null)
        val three = two.copy(id = UUID.randomUUID(), measurementSequence = 3,
            systolic = 121, diastolic = 75, pulse = 66, timestamp = start.plusSeconds(120))
        val group = BpSessionCalculator.calculate(listOf(two, three, one))
        assertEquals(listOf(one, two, three), group.readings)
        assertEquals(126, group.averageSystolic)
        assertEquals(78, group.averageDiastolic)
        assertEquals(69, group.averagePulse)
        assertEquals(11, group.systolicDifference)
        assertTrue(group.differsTooMuch)
        assertTrue(group.isComplete)
    }

    @Test fun missingPulseDoesNotBecomeZeroAndQualityUsesStrictExistingThreshold() {
        val one = first.copy(pulse = null)
        val two = second.copy(pulse = null, diastolic = first.diastolic - MeasurementQuality.DIFFERENCE_MMHG)
        val group = BpSessionCalculator.calculate(listOf(one, two))
        assertNull(group.averagePulse)
        assertFalse(group.differsTooMuch)
        val changed = BpSessionCalculator.calculate(listOf(one, two.copy(diastolic = two.diastolic - 1)))
        assertTrue(changed.differsTooMuch)
        assertEquals(2, changed.readings.size)
    }

    @Test fun standaloneOrMalformedRowsCannotBecomeASession() {
        val standalone = BpReading(timestamp = start, systolic = 120, diastolic = 70, memberId = "owner")
        assertNull(BpSessionCalculator.calculateOrNull(emptyList()))
        assertNull(BpSessionCalculator.calculateOrNull(listOf(standalone)))
        listOf(
            second.copy(memberId = "family"),
            second.copy(measurementSessionId = "another"),
            second.copy(measurementSequence = 1),
            second.copy(measurementSequence = 3),
            second.copy(sessionTargetCount = 3),
            second.copy(sessionIntervalSeconds = null),
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                BpSessionCalculator.calculate(listOf(first, invalid))
            }
        }
    }

    @Test fun remainingTimeIsRoundedUpAcrossMidnightAndClampedForClockChanges() {
        fun remaining(millis: Long) = BpSessionCalculator.remainingSeconds(start, 90, start.plusMillis(millis))
        assertEquals(90, remaining(-1000))
        assertEquals(90, remaining(0))
        assertEquals(48, remaining(42_100))
        assertEquals(1, remaining(89_999))
        assertEquals(0, remaining(90_000))
        assertEquals(0, remaining(86_400_000))
    }
}
