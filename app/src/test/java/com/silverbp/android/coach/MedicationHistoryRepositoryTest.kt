package com.silverbp.android.coach

import com.silverbp.android.coach.MedicationRepositoryTest.FakeMedicationDao
import com.silverbp.android.coach.MedicationRepositoryTest.FakeScheduleDao
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.MedicationDoseSyncMapperTest.FakeDoseDao
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class MedicationHistoryRepositoryTest {
    private var now = 120_000_000L
    private var owner = "owner"
    private var committing = false
    private val medications = FakeMedicationDao()
    private val schedules = FakeScheduleDao(medications)
    private val doses = FakeDoseDao()
    private val revisions = FakeMedicationRevisionDao(medications, schedules, doses)
    private val cancellations = mutableListOf<String>()
    private val reminders = mutableListOf<String>()
    private val tombstones = mutableListOf<TombstoneEntity>()
    private val med = MedicationEntity("id", "Item", "original", startedAt = 0L)
    private val slot = MedicationScheduleEntity("s", med.id, 127, 8, 0, true)
    private val log = MedicationDoseEntity("entry", 86_400_000L, med.id, 8, 0, slot.id, true, now)
    private val repository = MedicationHistoryRepository(
        medications, schedules, revisions, doses, currentMemberId = { owner }, ownerMemberId = { "owner" },
        localSync = object : LocalSyncWriter {
            private var counter = 0
            override fun nextHlc() = Hlc.of(now, counter++, 1L).packed
            override suspend fun delete(type: SyncEntityType, pk: String) = error("outside transaction")
            override suspend fun stamp(type: SyncEntityType, pk: String) = error("outside transaction")
        },
        writeTombstone = { check(committing); tombstones += it },
        inTransaction = { block ->
            committing = true
            try {
                block()
            } finally {
                committing = false
            }
        },
        nowMs = { now },
        cancelReminder = { check(!committing); cancellations += it },
        reschedule = { check(!committing); reminders += it },
        zone = { ZoneOffset.UTC },
    )

    private suspend fun current() = requireNotNull(medications.findById(med.id))

    @Test
    fun startAndEditsPreserveSnapshotsAndKeepOriginalMeaningOfSameDayLog() = runTest {
        assertTrue(repository.saveForCurrentMember(med, listOf(slot)))
        val first = revisions.all().single()
        assertEquals(MedicationChange.START, first.changeType)
        assertEquals(0L, first.effectiveAt)
        assertEquals(now, first.recordedAt)
        assertEquals(first.id, current().currentRevisionId)
        assertEquals(MedicationStatus.ACTIVE, first.status)
        repository.recordDose(log.copy(revisionId = first.id))
        val original = doses.all().single()
        assertEquals(first.id, original.revisionId)

        now++
        val originalEditor = current()
        assertTrue(repository.saveForCurrentMember(originalEditor.copy(dose = "second"), listOf(slot), " edit "))
        assertFalse(repository.saveForCurrentMember(originalEditor.copy(name = "stale"), listOf(slot)))
        now++
        val moved = slot.copy(daysOfWeekMask = 7, minute = 45)
        assertTrue(repository.saveForCurrentMember(current(), listOf(moved)))
        assertTrue(repository.saveForCurrentMember(current(), listOf(moved))) // no-op
        now++
        assertTrue(repository.saveForCurrentMember(current().copy(dose = "third"), listOf(moved.copy(enabled = false))))
        val history = revisions.all()
        assertEquals(listOf(MedicationChange.START, MedicationChange.DOSE, MedicationChange.SCHEDULE,
            MedicationChange.DOSE_AND_SCHEDULE), history.map { it.changeType })
        assertEquals(first, history.first())
        assertEquals(slot, first.schedules().single())
        assertEquals("edit", history[1].reason)
        assertEquals("second", history[2].dose)
        assertEquals(moved, history[2].schedules().single())
        assertFalse(history[3].schedules().single().enabled)
        assertEquals(4, history.map { it.id }.distinct().size)
        assertEquals(original, doses.all().single())
        val timeline = requireNotNull(repository.observeTimeline(owner, med.id).first())
        assertEquals(first, timeline.revisionFor(original))
        assertEquals(history.reversed(), timeline.revisions)
        assertNull(repository.observeTimeline("other", med.id).first())
    }

    @Test
    fun pauseEditResumeAndDatedDiscontinuationRetainDisabledChoicesAndBlockStaleWork() = runTest {
        val disabled = slot.copy(id = "off", enabled = false)
        val both = listOf(slot, disabled)
        assertTrue(repository.saveForCurrentMember(med, both))
        val firstId = current().currentRevisionId
        assertFalse(repository.resume(med.id))
        assertFalse(repository.discontinue(med.id, -1))
        assertFalse(repository.discontinue(med.id, now + 1))
        now++
        assertTrue(repository.pause(med.id, "break"))
        assertFalse(repository.pause(med.id))
        assertEquals(now, current().pausedAt)
        assertTrue(repository.observeForMember(owner).first().isEmpty())
        assertEquals(setOf(slot.id, disabled.id), cancellations.toSet())
        assertTrue(schedules.allEnabled().isEmpty())
        assertEquals(2, schedules.forMedication(med.id).size)
        repository.recordDose(log)
        assertTrue(doses.all().isEmpty())
        now++
        assertTrue(repository.saveForCurrentMember(current().copy(dose = "during pause"), both))
        assertEquals(MedicationStatus.PAUSED, revisions.all().last().status)
        assertEquals(listOf(med.id), reminders)
        now++
        assertTrue(repository.resume(med.id))
        assertNull(current().pausedAt)
        assertEquals(listOf(med.id, med.id), reminders)
        assertEquals(slot.id, schedules.allEnabled().single().id)
        repository.recordDose(log.copy(revisionId = firstId))
        assertTrue(doses.all().isEmpty())
        repository.recordDose(log.copy(revisionId = current().currentRevisionId))
        val recorded = doses.all().single()
        assertEquals(current().currentRevisionId, recorded.revisionId)
        now++
        assertTrue(repository.discontinue(med.id, at = 86_400_000L, reason = "ended"))
        assertFalse(repository.resume(med.id))
        assertFalse(repository.discontinue(med.id, at = now))
        assertEquals(86_400_000L, current().discontinuedAt)
        assertEquals(86_400_000L, schedules.findById(slot.id)?.endedAt)
        assertNull(schedules.findById(disabled.id)?.endedAt)
        assertTrue(schedules.allEnabled().isEmpty())
        assertEquals(4, cancellations.size)
        assertTrue(tombstones.isEmpty())
        repository.recordDose(log.copy(taken = false))
        assertEquals(recorded, doses.all().single())
        val history = revisions.all()
        assertEquals(listOf(MedicationChange.START, MedicationChange.PAUSE, MedicationChange.DOSE,
            MedicationChange.RESUME, MedicationChange.DISCONTINUE), history.map { it.changeType })
        assertEquals(MedicationStatus.DISCONTINUED, history.last().status)
        assertEquals(86_400_000L, history.last().effectiveAt)
        assertEquals(now, history.last().recordedAt)
    }

    @Test
    fun confirmationAndOwnershipRequiredForCascadeAndPermanentTombstone() = runTest {
        repository.saveForCurrentMember(med, listOf(slot))
        repository.recordDose(log.copy(revisionId = current().currentRevisionId))
        repository.delete(med.id)
        val stopped = current()
        assertFalse(repository.permanentlyDelete(med.id, confirmed = false))
        owner = "other"
        assertFalse(repository.permanentlyDelete(med.id, confirmed = true))
        assertEquals(stopped, current())
        assertEquals(2, revisions.all().size)
        assertEquals(1, doses.all().size)
        assertTrue(tombstones.isEmpty())
        owner = "owner"
        assertTrue(repository.permanentlyDelete(med.id, confirmed = true))
        assertNull(medications.findById(med.id))
        assertTrue(revisions.all().isEmpty())
        assertTrue(doses.all().isEmpty())
        assertTrue(schedules.all().isEmpty())
        assertEquals(listOf(slot.id, slot.id), cancellations)
        assertTrue(tombstones.single().permanentDelete)
        assertEquals(SyncEntityType.MEDICATION.tableName, tombstones.single().entityType)
        assertEquals(med.id, tombstones.single().pk)
        assertFalse(repository.saveForCurrentMember(med, listOf(slot), editing = true))
    }

    @Test
    fun notificationWithNoSnapshotCannotAttributeADoseToALaterPrescription() = runTest {
        medications.upsert(med.copy(memberId = owner, startedAt = null))
        schedules.upsert(slot)
        assertTrue(repository.saveForCurrentMember(current().copy(dose = "updated"), listOf(slot)))
        repository.recordDose(log)
        assertTrue(doses.all().isEmpty())
        val revision = requireNotNull(current().currentRevisionId)
        val tap = requireNotNull(MedicationActionReceiver.markTakenDose(
            med.id, slot.id, log.dayStart, slot.hour, slot.minute, now, revisionId = revision,
        ))
        repository.recordDose(tap)
        assertEquals(revision, doses.all().single().revisionId)
        assertTrue(repository.saveForCurrentMember(current().copy(dose = "changed again"), listOf(slot)))
        repository.recordDose(tap.copy(taken = false))
        assertTrue(doses.all().single().taken)
    }

    @Test
    fun notificationForSingleLegacySlotCorrectsTheExistingLogWithoutInventingASnapshot() = runTest {
        medications.upsert(med.copy(memberId = owner, startedAt = null))
        schedules.upsert(slot)
        doses.upsert(log.copy(id = "older", scheduleId = null, taken = false))
        repository.recordDose(log)
        val saved = doses.all().single()
        assertTrue(saved.taken)
        assertEquals("older", saved.id)
        assertNull(saved.revisionId)
        assertTrue(revisions.all().isEmpty())
    }

    @Test
    fun legacyLogCorrectionsRemainUnknownAndNewLogsGetFirstObservedSnapshot() = runTest {
        medications.upsert(med.copy(memberId = owner, startedAt = null))
        val later = slot.copy(id = "late", hour = 18)
        schedules.upsertAll(listOf(slot, later))
        doses.upsert(log)
        repository.recordDose(log.copy(taken = false))
        assertNull(doses.rows.getValue(log.id).revisionId)
        assertTrue(revisions.all().isEmpty())
        repository.recordDose(log.copy(id = "new", scheduleId = later.id, scheduledHour = 18))
        val snapshot = revisions.all().single()
        assertEquals(MedicationChange.BASELINE, snapshot.changeType)
        assertNull(snapshot.startedAt)
        assertEquals(now, snapshot.effectiveAt)
        val timeline = requireNotNull(repository.observeTimeline(owner, med.id).first())
        assertNull(timeline.revisionFor(log))
        assertNull(timeline.revisionFor(log.copy(revisionId = "missing")))
        assertNull(timeline.revisionFor(log.copy(medicationId = "foreign", revisionId = snapshot.id)))
        val linked = doses.rows.getValue("new")
        assertEquals(snapshot, timeline.revisionFor(linked))
        now++
        repository.saveForCurrentMember(current().copy(dose = "new"), listOf(slot, later.copy(hour = 19)))
        repository.recordDose(log.copy(taken = true, revisionId = current().currentRevisionId))
        assertTrue(doses.rows.getValue(log.id).taken)
        assertNull(doses.rows.getValue(log.id).revisionId)
        repository.recordDose(linked.copy(taken = false, scheduledHour = 19, revisionId = current().currentRevisionId))
        val corrected = doses.rows.getValue("new")
        assertEquals(18, corrected.scheduledHour)
        assertEquals(snapshot.id, corrected.revisionId)
        assertNotEquals(current().currentRevisionId, corrected.revisionId)
        assertFalse(corrected.taken)
    }
}
