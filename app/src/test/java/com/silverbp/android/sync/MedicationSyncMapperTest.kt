package com.silverbp.android.sync

import com.silverbp.android.backup.BackupCodec
import com.silverbp.android.backup.BackupManager
import com.silverbp.android.coach.MedicationRepositoryTest.FakeMedicationDao
import com.silverbp.android.coach.MedicationRepositoryTest.FakeScheduleDao
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicationSyncMapperTest {
    private val medications = FakeMedicationDao()
    private val schedules = FakeScheduleDao(medications)
    private val doses = MedicationDoseSyncMapperTest.FakeDoseDao()
    private val sync = LwwGateIntegrationTest.FakeSyncDao()
    private val medMapper = MedicationSyncMapper(medications, sync, schedules)
    private val scheduleMapper = MedicationScheduleSyncMapper(schedules, sync, medications)
    private val doseMapper = MedicationDoseSyncMapper(doses)
    private val at = 1_730_000_001_000L
    private val hlc = Hlc.of(at, 0, 1L)
    private val med = MedicationEntity(
        id = "med", name = "Sample", dose = "dose", memberId = "member", hlcUpdatedAt = hlc.packed,
    )
    private val schedule = MedicationScheduleEntity(
        id = "slot", medicationId = med.id, daysOfWeekMask = 127, hour = 8, minute = 30,
        enabled = true, hlcUpdatedAt = hlc.packed,
    )
    private val dose = MedicationDoseEntity(
        id = "dose", dayStart = at - 86_400_000L, medicationId = med.id, scheduleId = schedule.id,
        scheduledHour = 8, scheduledMinute = 30, taken = true, updatedAt = at, hlcUpdatedAt = hlc.packed,
    )

    @Test
    fun v23_backup_defaults_to_active_and_restores_schedule_and_dose() = runTest {
        val medicationRecord = medMapper.encode(med, hlc)
        val scheduleRecord = scheduleMapper.encode(schedule, hlc)
        restore(
            23,
            medicationRecord.copy(payload = medicationRecord.payload - 5),
            scheduleRecord.copy(payload = scheduleRecord.payload - 6),
            doseMapper.encode(dose, hlc),
        )

        assertEquals(med, medications.findById(med.id))
        assertEquals(schedule, schedules.allEnabled().single())
        assertEquals(dose, doses.all().single())
    }

    @Test
    fun v24_backup_preserves_inactive_parent_dose_and_which_schedules_previously_ran() = runTest {
        val stopped = med.copy(discontinuedAt = at)
        val ended = schedule.copy(enabled = false, endedAt = at)
        val disabled = schedule.copy(id = "disabled", enabled = false)
        val medicationRecord = medMapper.encode(stopped, hlc)
        val scheduleRecord = scheduleMapper.encode(ended, hlc)
        assertFalse(medicationRecord.isTombstone)
        assertEquals(SyncValue.Int64(at), medicationRecord.payload[5])
        assertEquals(SyncValue.Int64(at), scheduleRecord.payload[6])

        restore(
            24, medicationRecord, scheduleRecord,
            scheduleMapper.encode(disabled, hlc), doseMapper.encode(dose, hlc),
        )

        assertEquals(stopped, medications.findById(med.id))
        assertEquals(ended, schedules.findById(schedule.id))
        assertEquals(disabled, schedules.findById(disabled.id))
        assertTrue(schedules.allEnabled().isEmpty())
        assertEquals(dose, doses.all().single())
    }

    @Test
    fun v23_delete_pair_preserves_local_history_even_when_schedule_tombstone_arrives_first() = runTest {
        medications.upsert(med.copy(hlcUpdatedAt = "0"))
        schedules.upsert(schedule.copy(hlcUpdatedAt = "0"))
        doses.upsert(dose)
        val parentDelete = SyncRecord(SyncEntityType.MEDICATION, med.id, hlc, at, emptyMap())
        val scheduleDelete = parentDelete.copy(type = SyncEntityType.MEDICATION_SCHEDULE, pk = schedule.id)

        restore(23, scheduleDelete, parentDelete)

        assertEquals(med.copy(discontinuedAt = at), medications.findById(med.id))
        assertEquals(schedule.copy(enabled = false, endedAt = at), schedules.findById(schedule.id))
        assertEquals(dose, doses.all().single())
        assertTrue(sync.tombstonesSince("0").isEmpty())
    }

    @Test
    fun merge_disables_existing_reminders_and_legacy_updates_cannot_restart_them() = runTest {
        medications.upsert(med.copy(hlcUpdatedAt = "0"))
        schedules.upsert(schedule)
        val disabled = schedule.copy(id = "disabled", enabled = false)
        schedules.upsert(disabled)
        medMapper.apply(medMapper.encode(med.copy(discontinuedAt = at), hlc))
        assertEquals(schedule.copy(enabled = false, endedAt = at), schedules.findById(schedule.id))
        assertEquals(disabled, schedules.findById(disabled.id))

        val next = Hlc.of(at, 1, 1L)
        val parentEdit = medMapper.encode(med.copy(name = "Edited"), next)
        val incoming = scheduleMapper.encode(schedule.copy(id = "new"), next)
        val oldSlot = scheduleMapper.encode(schedule.copy(enabled = false), next)
        restore(
            23,
            parentEdit.copy(payload = parentEdit.payload - 5),
            incoming.copy(payload = incoming.payload - 6),
            oldSlot.copy(payload = oldSlot.payload - 6),
        )
        assertEquals(at, medications.findById(med.id)?.discontinuedAt)
        assertEquals(at, schedules.findById(schedule.id)?.endedAt)
        assertEquals(at, schedules.findById("new")?.endedAt)
        assertFalse(schedules.findById("new")!!.enabled)
    }

    @Test
    fun unknown_parent_delete_and_independent_schedule_delete_still_store_tombstones() = runTest {
        medications.upsert(med)
        schedules.upsert(schedule.copy(hlcUpdatedAt = "0"))
        val unknownDelete = SyncRecord(SyncEntityType.MEDICATION, "missing", hlc, at, emptyMap())
        val scheduleDelete = unknownDelete.copy(type = SyncEntityType.MEDICATION_SCHEDULE, pk = schedule.id)
        restore(23, unknownDelete, scheduleDelete)

        assertEquals(med, medications.findById(med.id))
        assertNull(medications.findById("missing"))
        assertNull(schedules.findById(schedule.id))
        assertEquals(setOf("missing", schedule.id), sync.tombstonesSince("0").map { it.pk }.toSet())
    }

    private suspend fun restore(schema: Int, vararg records: SyncRecord) {
        val manifest = BackupCodec.Manifest(2, "android", schema, "0000000000000001", false)
        val decoded = BackupCodec.decodePayload(BackupCodec.encodePayload(manifest, records.toList()))
        for (record in BackupManager.recordsInRestoreOrder(decoded.records)) {
            when (record.type) {
                SyncEntityType.MEDICATION -> medMapper.apply(record)
                SyncEntityType.MEDICATION_SCHEDULE -> scheduleMapper.apply(record)
                SyncEntityType.MEDICATION_DOSE -> doseMapper.apply(record)
                else -> error("Unexpected record")
            }
        }
    }
}
