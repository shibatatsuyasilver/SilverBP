package com.silverbp.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.engine.SyncEntityType.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MedicationHistoryRestoreTest {
    @Test fun encryptedRoundTripAndExplicitEraseMatchThePreview() = runBlocking {
        RestoreFixture().use { source ->
            source.seedLocal()
            val db = source.db
            val med = requireNotNull(db.medicationDao().findById("med")).copy(
                startedAt = 10, pausedAt = 80, currentRevisionId = "pause", hlcUpdatedAt = stamp(80),
            )
            db.medicationDao().upsert(med)
            val first = MedicationRevisionEntity(
                "start", med.id, med.name, "original", med.kind,
                MedicationRevisionEntity.encodeSchedules(db.medicationScheduleDao().all()),
                med.startedAt, null, MedicationStatus.ACTIVE, MedicationChange.START, "private",
                10, 20, stamp(20),
            )
            val paused = first.copy(id = "pause", dose = med.dose, status = MedicationStatus.PAUSED,
                changeType = MedicationChange.PAUSE, effectiveAt = 80, recordedAt = 80, hlcUpdatedAt = stamp(80))
            db.medicationRevisionDao().insert(first)
            db.medicationRevisionDao().insert(paused)
            val dose = MedicationDoseEntity(
                "entry", 40, med.id, 8, 0, "alarm", true, 40, stamp(40), revisionId = first.id,
            )
            db.medicationDoseDao().upsert(dose)
            db.medicationDoseDao().upsert(dose.copy(id = "legacy", dayStart = 5, revisionId = null))

            // The family snapshot stays read-only and excludes reasons and inferred doses.
            val grant = source.grants.create(
                "self", CareRecipientKind.Member, "caregiver", null, setOf(CareDataType.Medication), 0, 200, 300,
            )
            val shared = source.grants.export(grant).records
            assertEquals(2, shared.count { "changeType" in it.values })
            assertFalse(shared.any { "reason" in it.values || "current" in it.values })
            assertEquals("original", shared.single { it.id == "Medication:entry" }.values["dose"])
            assertNull(shared.single { it.id == "Medication:legacy" }.values["dose"])

            val bytes = source.exportData()
            RestoreFixture().use { target ->
                val fresh = target.db
                val before = target.state()
                val replace = target.preview(bytes).replace
                assertTrue(before == target.state())
                assertEquals(mapOf(RestoreDecision.Insert to 2), replace.counts[MEDICATION_REVISION])
                assertEquals(replace.counts, target.restore(bytes, replace).counts)
                assertEquals(med, fresh.medicationDao().findById(med.id))
                assertTrue(fresh.medicationScheduleDao().allEnabled().isEmpty())
                assertEquals(listOf(first, paused), fresh.medicationRevisionDao().all())
                assertEquals(dose, fresh.medicationDoseDao().findById("entry"))
                assertNull(requireNotNull(fresh.medicationDoseDao().findById("legacy")).revisionId)

                db.medicationRevisionDao().deleteMedication(med.id)
                val marker = TombstoneEntity("medication", med.id, stamp(100), 100, permanentDelete = true)
                db.syncDao().upsertTombstone(marker)
                val deleted = source.exportData()
                val merge = target.preview(deleted).merge
                assertEquals(2, merge.cascadeDeletes[MEDICATION_REVISION])
                assertEquals(2, merge.cascadeDeletes[MEDICATION_DOSE])
                assertEquals(1, merge.cascadeDeletes[MEDICATION_SCHEDULE])
                assertEquals(merge.cascadeDeletes, target.restore(deleted, merge).cascadeDeletes)
                assertNull(fresh.medicationDao().findById(med.id))
                assertTrue(fresh.medicationRevisionDao().all().isEmpty())
                assertTrue(fresh.medicationDoseDao().all().isEmpty())
                assertEquals(marker, fresh.syncDao().tombstoneFor("medication", med.id))
            }
        }
    }
}
