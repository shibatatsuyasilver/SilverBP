package com.silverbp.android.exchange

import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ImportDuplicateDetectorTest {
    private val time = Instant.parse("2026-03-11T23:59:45.456Z")
    private val bp = CsvMeasurement.Bp(120, 80, 65)
    private val record = CsvRecord("a", time, bp)

    @Test
    fun existingMatchesIncludeBothEndpointsAcrossMidnight() {
        for (direction in listOf(-1L, 1L)) {
            val detector = ImportDuplicateDetector(listOf(record))
            assertNull(detector.checkAndAdd(record.copy(timestamp = time.plusMillis(direction * 60_001))))
            assertEquals(
                CsvDuplicate.Existing,
                detector.checkAndAdd(record.copy(timestamp = time.plusSeconds(direction * 60))),
            )
        }
    }

    @Test
    fun bloodPressureRequiresSameMemberAndAllThreeValues() {
        val detector = ImportDuplicateDetector(listOf(record))
        assertNull(detector.checkAndAdd(record.copy(memberId = "b")))
        assertNull(detector.checkAndAdd(record.copy(measurement = bp.copy(systolic = 121))))
        assertNull(detector.checkAndAdd(record.copy(measurement = bp.copy(diastolic = 81))))
        assertNull(detector.checkAndAdd(record.copy(measurement = bp.copy(pulse = 64))))
        val noPulse = record.copy(measurement = bp.copy(pulse = null))
        assertNull(detector.checkAndAdd(noPulse))
        assertEquals(CsvDuplicate.InFile, detector.checkAndAdd(noPulse))
        val annotated = record.copy(measurement = bp.copy(arm = Arm.Right, posture = Posture.Supine), note = "備註")
        assertEquals(CsvDuplicate.Existing, detector.checkAndAdd(annotated))
    }

    @Test
    fun fileOrderIsIndependentOfTimestampOrderAndIncludesEarlierDuplicates() {
        val detector = ImportDuplicateDetector(listOf(record))
        fun at(seconds: Long) = detector.checkAndAdd(record.copy(timestamp = time.plusSeconds(seconds)))
        assertEquals(CsvDuplicate.Existing, at(-60))
        assertEquals(CsvDuplicate.InFile, at(-120))
        assertNull(at(300))
        assertNull(at(180))
        assertEquals(CsvDuplicate.InFile, at(240))
        assertEquals(CsvDuplicate.InFile, at(359))
    }

    @Test
    fun canonicalValuesRoundToWholeMgdlAndTenthsOfAKilogram() {
        fun glucose(value: Double) = record.copy(measurement = CsvMeasurement.Glucose(value))
        fun weight(value: Double) = record.copy(measurement = CsvMeasurement.Weight(value))
        val detector = ImportDuplicateDetector(listOf(glucose(90.4), weight(45.36)))
        val mmol = CsvMeasurement.Glucose(GlucoseUnit.mmolToMgdl(5.0), GlucoseUnit.Mmol, MeasureContext.Fasting)
        val pounds = CsvMeasurement.Weight(WeightUnit.lbToKg(100.0), WeightUnit.Lb)
        assertEquals(CsvDuplicate.Existing, detector.checkAndAdd(record.copy(measurement = mmol)))
        assertEquals(CsvDuplicate.Existing, detector.checkAndAdd(record.copy(measurement = pounds)))
        assertNull(detector.checkAndAdd(glucose(90.5)))
        assertNull(detector.checkAndAdd(weight(45.34)))
        // Both normalized keys below are numerically identical to one of the other type.
        assertNull(detector.checkAndAdd(glucose(454.0)))
        assertNull(detector.checkAndAdd(weight(9.0)))
    }

    @Test
    fun readWindowCoversToleranceAtBothEndsOfAnUnsortedFile() {
        val later = time.plusSeconds(700)
        val window = ImportDuplicateDetector.window(listOf(record.copy(timestamp = later), record))
        assertTrue(time.minusSeconds(60) in window)
        assertTrue(later.plusSeconds(60) in window)
        assertFalse(time.minusMillis(60_001) in window)
        assertFalse(later.plusMillis(60_001) in window)
        assertFalse(time in ImportDuplicateDetector.window(emptyList()))
    }

    @Test
    fun confirmationRechecksNewMatchesAndHonorsOnlyExplicitlyAcknowledgedRows() {
        val selected = listOf(record, record)
        ImportDuplicateDetector(emptyList()).verifySelection(selected, emptySet())
        val changed = ImportDuplicateDetector(listOf(record.copy(timestamp = time.plusSeconds(60))))
        assertThrows(CsvPreviewStaleException::class.java) {
            changed.verifySelection(selected, setOf(1))
        }
        changed.verifySelection(selected, setOf(0, 1))
    }
}
