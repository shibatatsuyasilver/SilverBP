package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MedicationTargetsTest {
    private val monday = LocalDate.of(2026, 1, 5)
    private val zone = ZoneId.of("Asia/Taipei")
    private val slot = MedicationScheduleEntity("s", "m", 127, 8, 0, enabled = true)
    private fun at(day: Long, hour: Int = 0): Long =
        monday.plusDays(day).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private val start = MedicationRevisionEntity(
        "start", "m", "Old", "", "medication", MedicationRevisionEntity.encodeSchedules(listOf(slot)),
        at(1), null, MedicationStatus.ACTIVE, MedicationChange.START, null, at(1), at(1),
    )

    @Test fun effectiveSlotsCoverStartEditPauseResumeAndABackdatedStop() {
        val edit = start.copy(id = "edit", changeType = MedicationChange.SCHEDULE, effectiveAt = at(2, 12),
            schedulesJson = MedicationRevisionEntity.encodeSchedules(listOf(slot.copy(id = "later", hour = 18))))
        val paused = edit.copy(id = "pause", status = MedicationStatus.PAUSED,
            changeType = MedicationChange.PAUSE, effectiveAt = at(3, 18))
        val resumed = edit.copy(id = "resume", changeType = MedicationChange.RESUME, effectiveAt = at(4, 18))
        val stop = edit.copy(id = "stop", changeType = MedicationChange.DISCONTINUE,
            status = MedicationStatus.DISCONTINUED, effectiveAt = at(5), discontinuedAt = at(5), recordedAt = at(7))
        val superseded = start.copy(id = "late", changeType = MedicationChange.DOSE, effectiveAt = at(6))
        val targets = weeklyMedicationTargets(
            monday, zone, emptyList(), listOf(stop, resumed, paused, edit, start, superseded),
        )
        assertEquals(listOf(at(1), at(2), at(2), at(4)), targets.map { it.dayStart })
        assertEquals(listOf(8, 8, 18, 18), targets.map { it.slot.hour })
        val taken = MedicationDoseEntity("d", at(1), "m", 8, scheduleId = "s", taken = true, updatedAt = at(1, 8))
        assertEquals(1, targets.takenCount(listOf(
            taken, taken.copy(dayStart = at(6)), taken.copy(dayStart = at(2), medicationId = "foreign"),
        )))
    }

    @Test fun baselineDoesNotProjectAnEditedScheduleBackInTimeOrDuplicateLegacyLogs() {
        val baseline = start.copy(id = "existing", changeType = MedicationChange.BASELINE,
            effectiveAt = at(4), startedAt = null, schedulesJson = MedicationRevisionEntity.encodeSchedules(
                listOf(slot, slot.copy(id = "same-time")),
            ))
        val targets = weeklyMedicationTargets(monday, zone, listOf(slot), listOf(baseline), at(5, 8))
        assertEquals(2, targets.size)
        val legacy = MedicationDoseEntity("d", at(4), "m", 8, taken = true, updatedAt = at(4, 8))
        assertEquals(1, targets.takenCount(listOf(legacy)))
    }
}
