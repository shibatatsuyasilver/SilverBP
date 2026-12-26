package com.silverbp.android.sync

import com.silverbp.android.backup.BackupManager
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestorePlanBuilder
import com.silverbp.android.backup.RestoreSnapshot
import com.silverbp.android.backup.RestoreTestBackup
import com.silverbp.android.coach.FakeMedicationRevisionDao
import com.silverbp.android.coach.MedicationRepositoryTest.FakeMedicationDao
import com.silverbp.android.coach.MedicationRepositoryTest.FakeScheduleDao
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.transport.SyncRecordCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class MedicationRevisionSyncMapperTest {
    private val medications = FakeMedicationDao()
    private val schedules = FakeScheduleDao(medications)
    private val doses = MedicationDoseSyncMapperTest.FakeDoseDao()
    private val revisions = FakeMedicationRevisionDao(medications, schedules, doses)
    private val sync = LwwGateIntegrationTest.FakeSyncDao()
    private val medicationMapper = MedicationSyncMapper(medications, sync, schedules, erase = {
        revisions.deleteMedication(it.pk)
        sync.upsertTombstone(it)
    })
    private val mapper = MedicationRevisionSyncMapper(revisions, medications, sync)
    private val doseMapper = MedicationDoseSyncMapper(doses, medications, sync)
    private val hlc = Hlc.of(500, 0, 1)
    private val parent = MedicationEntity("med", "Example", "b", memberId = "owner", startedAt = 100,
        pausedAt = 500, currentRevisionId = "pause", hlcUpdatedAt = hlc.packed)
    private val schedule = MedicationScheduleEntity("slot", parent.id, 127, 8, 30, true)
    private val revision = MedicationRevisionEntity(
        id = "original", medicationId = parent.id, name = parent.name, dose = "a", kind = parent.kind,
        schedulesJson = MedicationRevisionEntity.encodeSchedules(listOf(schedule)),
        startedAt = 100, discontinuedAt = null, status = MedicationStatus.ACTIVE,
        changeType = MedicationChange.START, reason = "範例", effectiveAt = 100, recordedAt = 200,
        hlcUpdatedAt = hlc.packed,
    )
    private val dose = MedicationDoseEntity("entry", 100, parent.id, 8, 30, schedule.id, true, 200,
        hlcUpdatedAt = hlc.packed, revisionId = revision.id)

    private fun wire(record: SyncRecord) = SyncRecordCodec.decode(SyncRecordCodec.encode(record))

    private inline fun <reified T> unusedDao(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, _, _ -> error("Unexpected DAO call") } as T

    @Test fun encryptedMergeAppliesPreviewedChangesAndRestoresLinkedAndLegacyLogsSeparately() = runTest {
        val sink = CombinedRoomSyncSink(
            bpMapper = BpReadingSyncMapper(unusedDao(), sync),
            exerciseSessionMapper = ExerciseSessionSyncMapper(unusedDao(), sync),
            routePointMapper = RoutePointSyncMapper(unusedDao()),
            medicationMapper = medicationMapper,
            medicationScheduleMapper = MedicationScheduleSyncMapper(schedules, sync, medications),
            medicationDoseMapper = doseMapper,
            medicationRevisionMapper = mapper,
            dailyStepLogMapper = DailyStepLogSyncMapper(unusedDao()),
            achievementMapper = AchievementSyncMapper(unusedDao()),
            coachPlanMapper = CoachPlanSyncMapper(unusedDao()),
            coachTaskMapper = CoachTaskSyncMapper(unusedDao()),
            sleepLogMapper = SleepLogSyncMapper(unusedDao()),
            dietCheckMapper = DietCheckSyncMapper(unusedDao()),
            syncDao = sync,
        )
        val owner = SyncRecord(SyncEntityType.MEMBER, "owner", hlc, null,
            mapOf(1 to SyncValue.Text("Test"), 2 to SyncValue.Bool(true)))
        val record = doseMapper.encode(dose, hlc)
        val old = doseMapper.encode(dose.copy(id = "old", dayStart = 50), hlc)
        val active = parent.copy(pausedAt = null, currentRevisionId = revision.id, dose = revision.dose)
        val data = RestoreTestBackup(listOf(
            owner, record, old.copy(payload = old.payload - 8), mapper.encode(revision, hlc),
            medicationMapper.encode(active, hlc),
        ), schema = 26)
        data.read().use { backup ->
            val settings = SettingsKvSyncMapper({ emptyMap() }) { _, _ -> error("Unexpected settings write") }
            val preferences = settings.planRestore(backup.settings())
            fun planner() = RestorePlanBuilder(
                backup,
                RestoreSnapshot(
                    RestoreVersions().apply { simulate(owner) }, owner.pk, mapOf(owner.pk to "Test"), 0, preferences,
                ),
                BackupManager.ImportMode.Merge,
            )
            val preview = planner().preview()
            assertTrue(revisions.all().isEmpty() && doses.all().isEmpty())
            val result = planner().apply(sink, 0)
            preview.verifyRoomResult(result)
            assertEquals(4, result.total(RestoreDecision.Insert))
            assertEquals(revision, revisions.all().single())
            assertEquals(dose, doses.findById(dose.id))
            assertNull(requireNotNull(doses.findById("old")).revisionId)
        }
    }

    @Test fun versionedParentRevisionsAndDoseRoundTripWithoutRewritingSnapshots() = runTest {
        medicationMapper.apply(wire(medicationMapper.encode(parent, hlc)))
        assertEquals(parent, medications.findById(parent.id))
        val pause = revision.copy(id = "pause", status = MedicationStatus.PAUSED, dose = "b",
            changeType = MedicationChange.PAUSE, reason = null, effectiveAt = 500, recordedAt = 500)
        val stop = pause.copy(id = "stop", status = MedicationStatus.DISCONTINUED,
            changeType = MedicationChange.DISCONTINUE, discontinuedAt = 600, effectiveAt = 600, recordedAt = 650)
        for (row in listOf(revision, pause, stop)) {
            mapper.apply(wire(mapper.encode(row, hlc)))
            assertEquals(row, revisions.findById(row.id))
            assertEquals(schedule, revisions.findById(row.id)?.schedules()?.single())
        }
        doseMapper.apply(wire(doseMapper.encode(dose, hlc)))
        assertEquals(dose, doses.findById(dose.id))
        mapper.apply(wire(mapper.encode(revision.copy(dose = "changed"), Hlc.of(700, 0, 1))))
        assertEquals(revision, revisions.findById(revision.id))
    }

    @Test fun olderPayloadCannotResumeMedicationOrInventOrEraseHistoricalLinks() = runTest {
        medications.upsert(parent)
        val parentRecord = medicationMapper.encode(parent.copy(dose = "edited"), hlc)
        medicationMapper.apply(wire(parentRecord.copy(payload = parentRecord.payload - 6 - 7 - 8)))
        val updated = requireNotNull(medications.findById(parent.id))
        assertEquals(parent.pausedAt, updated.pausedAt)
        assertEquals(parent.startedAt, updated.startedAt)
        assertNull(updated.currentRevisionId)
        val old = doseMapper.encode(dose, hlc)
        doseMapper.apply(wire(old.copy(payload = old.payload - 8)))
        assertNull(doses.findById(dose.id)?.revisionId)
        doses.upsert(dose)
        val edit = doseMapper.encode(dose.copy(taken = false), Hlc.of(600, 0, 1))
        doseMapper.apply(wire(edit.copy(payload = edit.payload - 8)))
        assertEquals(revision.id, doses.findById(dose.id)?.revisionId)
        assertEquals(false, doses.findById(dose.id)?.taken)
    }

    @Test fun onlyExplicitErasureDropsOrphansInsteadOfDeferringForParent() = runTest {
        val record = mapper.encode(revision, hlc)
        assertTrue(runCatching { mapper.apply(record) }.exceptionOrNull() is OrphanRecordException)
        val marker = TombstoneEntity(SyncEntityType.MEDICATION.tableName, parent.id, hlc.packed, 500,
            permanentDelete = true)
        val erase = wire(requireNotNull(marker.toSyncRecord()))
        assertTrue(erase.erasesMedication)
        assertFalse(wire(requireNotNull(marker.copy(permanentDelete = false).toSyncRecord())).erasesMedication)
        medications.upsert(parent)
        medicationMapper.apply(erase)
        assertNull(medications.findById(parent.id))
        assertEquals(marker, sync.tombstoneFor(marker.entityType, marker.pk))
        mapper.apply(record)
        doseMapper.apply(doseMapper.encode(dose, hlc))
        val scheduleMapper = MedicationScheduleSyncMapper(schedules, sync, medications)
        scheduleMapper.apply(scheduleMapper.encode(schedule, hlc))
        assertTrue(revisions.all().isEmpty() && doses.all().isEmpty() && schedules.all().isEmpty())
    }

    @Test fun malformedScheduleSnapshotIsRejectedBeforeInsertion() = runTest {
        medications.upsert(parent)
        val row = mapper.encode(revision, hlc)
        mapper.apply(row.copy(payload = row.payload + (5 to SyncValue.Text("invalid"))))
        assertTrue(revisions.all().isEmpty())
    }
}
