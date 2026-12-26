package com.silverbp.android.ui.coach

import com.silverbp.android.R
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class MedicationLifecycleTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-03-10T16:30:00Z").toEpochMilli()
    private val today = LocalDate.of(2026, 3, 11)
    private val start = Instant.parse("2026-03-03T16:00:00Z").toEpochMilli()
    private val medication = MedicationEntity("id", "Example", "", startedAt = start)

    @Test fun actionsReflectLifecycleAndKeepDeleteSeparateFromDiscontinue() {
        assertEquals(
            listOf(MedicationAction.Pause, MedicationAction.Discontinue, MedicationAction.PermanentDelete),
            medication.availableActions(),
        )
        assertEquals(
            listOf(MedicationAction.Resume, MedicationAction.Discontinue, MedicationAction.PermanentDelete),
            medication.copy(pausedAt = now).availableActions(),
        )
        assertEquals(
            listOf(MedicationAction.PermanentDelete),
            medication.copy(discontinuedAt = now).availableActions(),
        )
    }

    @Test fun discontinuedTodayUsesCurrentInstantAndPastDateUsesLocalMidnight() {
        assertEquals(today, now.medicationDate(zone))
        assertEquals(now, discontinuationTime(today, start, now, zone))
        assertEquals(
            Instant.parse("2026-03-09T16:00:00Z").toEpochMilli(),
            discontinuationTime(today.minusDays(1), start, now, zone),
        )
        assertEquals(start, discontinuationTime(start.medicationDate(zone), start, now, zone))
    }

    @Test fun invalidDatesAreBlockedAndLegacyMedicationNeedsNoGuessedStart() {
        val beforeStart = start.medicationDate(zone).minusDays(1)
        assertNull(discontinuationTime(beforeStart, start, now, zone))
        assertNull(discontinuationTime(today.plusDays(1), null, now, zone))
        assertEquals(
            beforeStart.atStartOfDay(zone).toInstant().toEpochMilli(),
            discontinuationTime(beforeStart, null, now, zone),
        )
    }

    @Test fun initialObservationIsNeverLabeledAsThePrescriptionStart() {
        assertEquals(R.string.medication_changed_baseline, medicationChangeLabel(MedicationChange.BASELINE))
        assertEquals(R.string.medication_changed_start, medicationChangeLabel(MedicationChange.START))
        assertEquals(R.string.medication_changed_both, medicationChangeLabel(MedicationChange.DOSE_AND_SCHEDULE))
        assertEquals(R.string.medication_changed_edit, medicationChangeLabel("UNKNOWN"))
    }
}
