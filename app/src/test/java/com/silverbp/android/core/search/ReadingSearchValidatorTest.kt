package com.silverbp.android.core.search

import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.search.ReadingSearchValidator.parseRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingSearchValidatorTest {
    @Test fun rejectsUnscopedSearchAndEmptyTypeSelection() {
        assertThrows(IllegalArgumentException::class.java) { ReadingSearchFilter(" \t") }
        assertThrows(IllegalArgumentException::class.java) {
            ReadingSearchFilter("member", criteria = ReadingCriteria(types = emptySet()))
        }
        assertEquals(ReadingType.entries.toSet(), ReadingSearchFilter("member").criteria.matchingTypes)
    }

    @Test fun blankAndUnboundedInputsRemainOptional() {
        assertEquals(ValueRange(), parseRange("", " \t "))
        assertFalse(ValueRange().isActive)
        assertTrue(ValueRange(min = 0.0).isActive)
        assertEquals(ValueRange(max = 130.0), parseRange("", "130", wholeNumbers = true))
        assertEquals(ValueRange(min = 42.5), parseRange(" 42.5 ", ""))
    }

    @Test fun bpAndPulseUseIndependentWholeNumberThresholds() {
        val bp = ReadingCriteria(
            systolic = parseRange("120", "130", wholeNumbers = true)!!,
            diastolic = parseRange("80", "80", wholeNumbers = true)!!,
            pulse = parseRange("60", "", wholeNumbers = true)!!,
        )
        assertEquals(setOf(ReadingType.Bp), bp.matchingTypes)
        assertEquals(ValueRange(120.0, 130.0), bp.systolic)
        assertEquals(ValueRange(80.0, 80.0), bp.diastolic)
        assertEquals(ValueRange(60.0), bp.pulse)
        assertNull(parseRange("1.2", "", wholeNumbers = true))
        assertNull(parseRange("", "2147483648", wholeNumbers = true))
    }

    @Test fun glucoseConvertsBothBoundsWithoutRounding() {
        val mmol = parseRange("5,3", "7.8") { GlucoseReading.mgdlFrom(it, GlucoseUnit.Mmol) }
        assertEquals(ValueRange(5.3 * 18.016, 7.8 * 18.016), mmol)
        val mgdl = parseRange("95", "120.5") { GlucoseReading.mgdlFrom(it, GlucoseUnit.Mgdl) }
        assertEquals(ValueRange(95.0, 120.5), mgdl)
    }

    @Test fun weightNormalizesPoundsAndKeepsKg() {
        val pounds = parseRange("122.5", "155") { WeightReading.kgFrom(it, WeightUnit.Lb) }
        assertEquals(ValueRange(122.5 * 0.453592, 155 * 0.453592), pounds)
        val kg = parseRange("60.0", "60.0") { WeightReading.kgFrom(it, WeightUnit.Kg) }
        assertEquals(ValueRange(60.0, 60.0), kg)
    }

    @Test fun invalidInputDoesNotSilentlyRemoveABound() {
        for (text in listOf(".", "abc", "1.0.0", "1e6", "-1", "Infinity", "NaN", "9".repeat(400))) {
            assertNull(parseRange(text, ""))
            assertNull(parseRange("", text))
        }
        assertNull(parseRange("110", "100"))
        assertNull(parseRange("1", "2") { Double.POSITIVE_INFINITY })
        assertThrows(IllegalArgumentException::class.java) { ValueRange(2.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ValueRange(min = -1.0) }
        assertThrows(IllegalArgumentException::class.java) { ValueRange(max = Double.NaN) }
    }

    @Test fun aTypeSpecificConditionRequiresAnApplicableReading() {
        val bp = ReadingCriteria(irregularHeartbeat = false, beforeMedication = false)
        val glucose = ReadingCriteria(glucoseContexts = setOf(MeasureContext.AfterMeal))
        val weight = ReadingCriteria(weightKg = ValueRange(max = 72.0))
        assertEquals(setOf(ReadingType.Bp), bp.matchingTypes)
        assertEquals(setOf(ReadingType.Glucose), glucose.matchingTypes)
        assertEquals(setOf(ReadingType.Weight), weight.matchingTypes)
        assertEquals(
            setOf(ReadingType.Bp, ReadingType.Glucose),
            bp.copy(glucoseContexts = glucose.glucoseContexts).matchingTypes,
        )
    }

    @Test fun switchingTypesDropsHiddenConditionsAndPreservesAlternatives() {
        val bp = ReadingCriteria(
            types = setOf(ReadingType.Bp),
            arms = setOf(Arm.Left, Arm.Right),
            postures = setOf(Posture.Sitting, Posture.Supine),
            beforeMedication = true,
            irregularHeartbeat = true,
            systolic = ValueRange(130.0),
            diastolic = ValueRange(80.0),
            pulse = ValueRange(max = 90.0),
        )
        val all = bp.copy(
            types = ReadingType.entries.toSet(),
            glucoseContexts = setOf(MeasureContext.AfterMeal, MeasureContext.Fasting),
            glucoseMgdl = ValueRange(100.0, 125.0),
            weightKg = ValueRange(60.0),
        )
        assertEquals(bp, all.copy(types = bp.types).normalized())
        assertEquals(
            ReadingCriteria(types = setOf(ReadingType.Weight), weightKg = all.weightKg),
            all.copy(types = setOf(ReadingType.Weight)).normalized(),
        )
        assertEquals(
            ReadingCriteria(
                types = setOf(ReadingType.Glucose),
                glucoseContexts = all.glucoseContexts,
                glucoseMgdl = all.glucoseMgdl,
            ),
            all.copy(types = setOf(ReadingType.Glucose)).normalized(),
        )
    }
}
