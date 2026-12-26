package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicationReminderSchedulerTest {
    private val medication = MedicationEntity(id = "m1", name = "Test", dose = "")
    private val schedule = MedicationScheduleEntity(
        id = "s1",
        medicationId = medication.id,
        daysOfWeekMask = DayOfWeekMask.ALL,
        hour = 8,
        minute = 0,
        enabled = true,
    )

    @Test
    fun enabledScheduleCannotRemindAfterParentDiscontinued() {
        assertTrue(MedicationReminderScheduler.canRemind(schedule, medication))
        val discontinued = medication.copy(discontinuedAt = 123L)
        assertFalse(MedicationReminderScheduler.canRemind(schedule, discontinued))
    }

    @Test
    fun disabledScheduleOrMissingParentCannotRemind() {
        assertFalse(MedicationReminderScheduler.canRemind(schedule.copy(enabled = false), medication))
        assertFalse(MedicationReminderScheduler.canRemind(schedule.copy(endedAt = 123L), medication))
        assertFalse(MedicationReminderScheduler.canRemind(schedule, null))
        assertFalse(MedicationReminderScheduler.canRemind(schedule, medication.copy(id = "m2")))
    }
}
