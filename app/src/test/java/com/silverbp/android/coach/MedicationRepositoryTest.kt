package com.silverbp.android.coach

import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationKind
import com.silverbp.android.core.db.MedicationScheduleDao
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.reporting.VisitSummary
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.MedicationDoseSyncMapperTest.FakeDoseDao
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MedicationRepositoryTest {
    private val ownerId = "owner-member"
    private val memberId = "member-a"
    private val otherMemberId = "member-b"

    @Test
    fun save_new_medication_sets_current_member_and_stamps_hlc() = runTest {
        val medicationDao = FakeMedicationDao()
        val scheduleDao = FakeScheduleDao(medicationDao)
        val hlc = Hlc.of(1_730_000_000_000L, 0, 0xA1L).packed
        val repo = repo(medicationDao, scheduleDao, sync = FakeLocalSyncWriter(hlc))

        repo.saveForCurrentMember(
            medication = medication(id = "med-1", memberId = ""),
            scheduleRows = listOf(schedule(id = "sched-1", medicationId = "ignored-med")),
        )

        assertEquals(memberId, medicationDao.rows["med-1"]!!.memberId)
        assertEquals(hlc, medicationDao.rows["med-1"]!!.hlcUpdatedAt)
        assertEquals("med-1", scheduleDao.rows["sched-1"]!!.medicationId)
        assertEquals(hlc, scheduleDao.rows["sched-1"]!!.hlcUpdatedAt)
    }

    @Test
    fun observe_for_member_backfills_blank_member_ids_to_owner_and_scopes_results() = runTest {
        val medicationDao = FakeMedicationDao().apply {
            upsert(medication(id = "legacy", name = "Legacy", memberId = ""))
            upsert(medication(id = "owner-med", name = "Owner", memberId = ownerId))
            upsert(medication(id = "other-med", name = "Other", memberId = otherMemberId))
        }
        val scheduleDao = FakeScheduleDao(medicationDao).apply {
            upsert(schedule(id = "legacy-schedule", medicationId = "legacy"))
            upsert(schedule(id = "other-schedule", medicationId = "other-med"))
        }
        val hlc = Hlc.of(1_730_000_000_001L, 0, 0xA2L).packed
        val repo = repo(
            medicationDao = medicationDao,
            scheduleDao = scheduleDao,
            current = ownerId,
            sync = FakeLocalSyncWriter(hlc),
        )

        val ownerMeds = repo.observeForMember(ownerId).first()

        assertEquals(setOf("legacy", "owner-med"), ownerMeds.map { it.id }.toSet())
        assertEquals(ownerId, medicationDao.rows["legacy"]!!.memberId)
        assertEquals(hlc, medicationDao.rows["legacy"]!!.hlcUpdatedAt)
        assertFalse(ownerMeds.any { it.id == "other-med" })
        assertEquals(
            setOf("legacy-schedule"),
            repo.observeSchedulesForMember(ownerId).first().map { it.id }.toSet(),
        )
    }

    @Test
    fun save_deletes_removed_schedule_with_tombstone_and_stamps_remaining_rows() = runTest {
        val medicationDao = FakeMedicationDao().apply {
            upsert(medication(id = "med-1", memberId = memberId, hlc = "old-med-hlc"))
        }
        val scheduleDao = FakeScheduleDao(medicationDao).apply {
            upsert(schedule(id = "keep", medicationId = "med-1", hlc = "old-keep-hlc"))
            upsert(schedule(id = "remove", medicationId = "med-1", hlc = "old-remove-hlc"))
        }
        val tombstones = mutableListOf<TombstoneEntity>()
        val cancelled = mutableListOf<String>()
        val hlc = Hlc.of(1_730_000_000_002L, 0, 0xA3L).packed
        val repo = repo(
            medicationDao = medicationDao,
            scheduleDao = scheduleDao,
            sync = FakeLocalSyncWriter(hlc),
            tombstones = tombstones,
            cancelReminder = { cancelled += it },
        )

        repo.saveForCurrentMember(
            medication = medication(id = "med-1", name = "Updated", memberId = memberId),
            scheduleRows = listOf(schedule(id = "keep", medicationId = "med-1", hour = 9)),
        )

        assertEquals(hlc, medicationDao.rows["med-1"]!!.hlcUpdatedAt)
        assertEquals("Updated", medicationDao.rows["med-1"]!!.name)
        assertEquals(9, scheduleDao.rows["keep"]!!.hour)
        assertEquals(hlc, scheduleDao.rows["keep"]!!.hlcUpdatedAt)
        assertEquals(listOf("remove"), cancelled)
        assertNull(scheduleDao.rows["remove"])
        assertEquals(
            setOf(SyncEntityType.MEDICATION_SCHEDULE.tableName to "remove"),
            tombstones.map { it.entityType to it.pk }.toSet(),
        )
        assertTrue(tombstones.all { it.hlc == hlc })
    }

    @Test
    fun delete_discontinues_parent_and_schedules_in_one_transaction_then_cancels_reminders() = runTest {
        val med = medication("med-1")
        val medicationDao = FakeMedicationDao().apply { upsert(med) }
        val active = schedule("sched-1", med.id)
        val disabled = schedule("sched-2", med.id).copy(enabled = false)
        val scheduleDao = FakeScheduleDao(medicationDao).apply { upsertAll(listOf(active, disabled)) }
        val tombstones = mutableListOf<TombstoneEntity>()
        val cancelled = mutableListOf<String>()
        var transactions = 0
        val hlc = Hlc.of(1_730_000_000_003L, 0, 0xA4L).packed
        val repo = repo(
            medicationDao, scheduleDao,
            sync = FakeLocalSyncWriter(hlc),
            tombstones = tombstones,
            inTransaction = { block ->
                transactions++
                block()
                assertTrue(cancelled.isEmpty())
                assertEquals(123L, medicationDao.findById(med.id)?.discontinuedAt)
                assertTrue(scheduleDao.all().none { it.enabled })
            },
            cancelReminder = { cancelled += it },
        )

        repo.delete(med.id)

        assertEquals(1, transactions)
        assertEquals(med.copy(discontinuedAt = 123L, hlcUpdatedAt = hlc), medicationDao.findById(med.id)?.copy(currentRevisionId = null))
        assertEquals(active.copy(enabled = false, endedAt = 123L, hlcUpdatedAt = hlc), scheduleDao.findById(active.id))
        assertEquals(disabled.copy(hlcUpdatedAt = hlc), scheduleDao.findById(disabled.id))
        assertEquals(listOf(active.id, disabled.id), cancelled)
        assertTrue(tombstones.isEmpty())
        assertTrue(repo.observeForMember(memberId).first().isEmpty())
        assertTrue(repo.observeSchedulesForMember(memberId).first().isEmpty())
        assertNull(repo.findForCurrentMember(med.id))
        assertEquals(listOf(active.id), scheduleDao.forAdherence(memberId, 0L).map { it.id })
    }

    @Test
    fun edit_and_remove_without_sync_keep_taken_skipped_and_legacy_doses_in_member_history() = runTest {
        val med = medication("med-1", hlc = "original").copy(kind = MedicationKind.SUPPLEMENT)
        val medicationDao = FakeMedicationDao().apply { upsert(med) }
        val morning = schedule("s1", med.id, hlc = "original")
        val evening = schedule("s2", med.id, hour = 18)
        val scheduleDao = FakeScheduleDao(medicationDao).apply { upsertAll(listOf(morning, evening)) }
        val repo = repo(medicationDao, scheduleDao)
        val dose = MedicationDoseEntity("d1", 10L, med.id, 8, scheduleId = morning.id, taken = true, updatedAt = 11L)
        val history = listOf(
            dose,
            dose.copy(id = "d2", scheduledHour = 18, scheduleId = evening.id, taken = false),
            dose.copy(id = "d3", dayStart = 20L, scheduleId = null),
        )
        suspend fun reportedDoses() = VisitSummary.build(
            memberId, "Member", Instant.EPOCH, Instant.ofEpochMilli(200L),
            HypertensionGuideline.Taiwan2022, emptyList(), repo.observeHistoryForMember(memberId).first(), history,
        ).doses

        val edit = med.copy(name = "Edited", dose = "2")
        val moved = morning.copy(hour = 9, minute = 30)
        assertTrue(repo.saveForCurrentMember(edit, listOf(moved)))
        val saved = requireNotNull(repo.findForCurrentMember(med.id))
        assertEquals(edit, saved.medication.copy(currentRevisionId = null))
        assertEquals(listOf(moved), saved.schedules)
        assertEquals(history, reportedDoses())

        repo.delete(med.id)
        assertEquals(edit.copy(discontinuedAt = 123L), medicationDao.findById(med.id)?.copy(currentRevisionId = null))
        assertEquals(moved.copy(enabled = false, endedAt = 123L), scheduleDao.findById(moved.id))
        assertEquals(history, reportedDoses())
        assertTrue(repo.observeHistoryForMember(otherMemberId).first().isEmpty())
    }

    @Test
    fun repeated_delete_and_stale_edit_cannot_reactivate_or_restamp_a_removed_medication() = runTest {
        val med = medication("m")
        val medications = FakeMedicationDao().apply { upsert(med) }
        val row = schedule("s", med.id)
        val schedules = FakeScheduleDao(medications).apply { upsert(row) }
        val cancelled = mutableListOf<String>()
        val repo = repo(medications, schedules, sync = FakeLocalSyncWriter("only-once"), cancelReminder = { cancelled += it })

        repo.delete(med.id)
        repo.delete(med.id)
        assertFalse(repo.saveForCurrentMember(med.copy(name = "Stale"), listOf(row)))

        assertEquals(med.copy(discontinuedAt = 123L, hlcUpdatedAt = "only-once"), medications.findById(med.id)?.copy(currentRevisionId = null))
        assertTrue(schedules.allEnabled().isEmpty())
        assertEquals(listOf(row.id), cancelled)
    }

    @Test
    fun unknown_and_other_member_removals_or_edits_leave_medication_and_reminders_untouched() = runTest {
        val other = medication("other", memberId = otherMemberId)
        val medications = FakeMedicationDao().apply { upsert(other) }
        val reminder = schedule("s", other.id)
        val schedules = FakeScheduleDao(medications).apply { upsert(reminder) }
        val repo = repo(medications, schedules, sync = FakeLocalSyncWriter(), cancelReminder = { error("unexpected") })

        repo.delete("missing")
        repo.delete(other.id)
        assertFalse(repo.saveForCurrentMember(other, emptyList()))
        assertFalse(repo.saveForCurrentMember(medication("mine"), listOf(reminder)))
        assertNull(repo.findForCurrentMember(other.id))
        assertEquals(listOf(other), medications.observeAll().first())
        assertEquals(listOf(reminder), schedules.allEnabled())
    }

    @Test
    fun failed_commit_does_not_cancel_reminder_work() = runTest {
        val medications = FakeMedicationDao().apply { upsert(medication("m")) }
        val schedules = FakeScheduleDao(medications).apply { upsert(schedule("s", "m")) }
        val cancelled = mutableListOf<String>()
        val failure = IllegalStateException("commit failed")
        val repo = repo(
            medications, schedules,
            inTransaction = { block -> block(); throw failure },
            cancelReminder = { cancelled += it },
        )

        assertEquals(failure, runCatching { repo.delete("m") }.exceptionOrNull())
        assertTrue(cancelled.isEmpty())
    }

    @Test
    fun removal_without_any_schedule_still_retains_the_parent() = runTest {
        val med = medication("m")
        val medications = FakeMedicationDao().apply { upsert(med) }
        val repo = repo(medications, FakeScheduleDao(medications), cancelReminder = { error("unexpected") })
        repo.delete(med.id)
        assertEquals(med.copy(discontinuedAt = 123L),
            repo.observeHistoryForMember(memberId).first().single().copy(currentRevisionId = null))
        assertTrue(repo.observeForMember(memberId).first().isEmpty())
    }

    @Test
    fun reconcile_orphans_rehomes_memberless_medications_and_leaves_valid_members() = runTest {
        // "ghost-member" is not in the member set → orphan (e.g. an imported med
        // whose owning member row never made it across). owner/member-a are valid.
        val medicationDao = FakeMedicationDao(memberIds = setOf(ownerId, memberId)).apply {
            upsert(medication(id = "orphan", name = "Orphan", memberId = "ghost-member"))
            upsert(medication(id = "owner-med", name = "Owner", memberId = ownerId))
            upsert(medication(id = "member-med", name = "Member", memberId = memberId))
        }
        val scheduleDao = FakeScheduleDao(medicationDao)
        val hlc = Hlc.of(1_730_000_000_010L, 0, 0xB1L).packed
        val repo = repo(
            medicationDao = medicationDao,
            scheduleDao = scheduleDao,
            current = ownerId,
            sync = FakeLocalSyncWriter(hlc),
        )

        repo.reconcileOrphans()

        // Orphan is re-homed to the owner and re-stamped, so it now shows in the
        // owner's member-scoped list and can be deleted from the manage screen.
        assertEquals(ownerId, medicationDao.rows["orphan"]!!.memberId)
        assertEquals(hlc, medicationDao.rows["orphan"]!!.hlcUpdatedAt)
        assertTrue(repo.observeForMember(ownerId).first().any { it.id == "orphan" })
        // A legitimate member's medication is left exactly where it is.
        assertEquals(memberId, medicationDao.rows["member-med"]!!.memberId)
        assertEquals("0", medicationDao.rows["member-med"]!!.hlcUpdatedAt)
        assertEquals(ownerId, medicationDao.rows["owner-med"]!!.memberId)
    }

    private fun repo(
        medicationDao: FakeMedicationDao,
        scheduleDao: FakeScheduleDao,
        current: String = memberId,
        sync: LocalSyncWriter? = null,
        tombstones: MutableList<TombstoneEntity> = mutableListOf(),
        inTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
        cancelReminder: (String) -> Unit = {},
    ) = MedicationHistoryRepository(
        medications = medicationDao,
        schedules = scheduleDao,
        revisions = FakeMedicationRevisionDao(medicationDao, scheduleDao),
        doses = FakeDoseDao(),
        currentMemberId = { current },
        ownerMemberId = { ownerId },
        localSync = sync,
        writeTombstone = { tombstones += it },
        inTransaction = inTransaction,
        nowMs = { 123L },
        cancelReminder = cancelReminder,
    )

    private fun medication(
        id: String,
        name: String = "Medication $id",
        memberId: String = this.memberId,
        hlc: String = "0",
    ) = MedicationEntity(
        id = id,
        name = name,
        dose = "10 mg",
        kind = MedicationKind.MEDICATION,
        hlcUpdatedAt = hlc,
        memberId = memberId,
    )

    private fun schedule(
        id: String,
        medicationId: String,
        hour: Int = 8,
        hlc: String = "0",
    ) = MedicationScheduleEntity(
        id = id,
        medicationId = medicationId,
        daysOfWeekMask = DayOfWeekMask.ALL,
        hour = hour,
        minute = 0,
        enabled = true,
        hlcUpdatedAt = hlc,
    )

    /**
     * @param memberIds the set of member ids that "exist" (models the `member`
     *   table for the orphan queries). `null` means every non-blank memberId is
     *   treated as valid, so `countOrphanedMemberIds` returns 0 — the default the
     *   pre-existing tests rely on to keep the lazy backfill a no-op.
     */
    internal class FakeMedicationDao(
        private val memberIds: Set<String>? = null,
    ) : MedicationDao {
        val rows = linkedMapOf<String, MedicationEntity>()

        override fun observeAll(): Flow<List<MedicationEntity>> =
            flowOf(rows.values.sortedBy { it.name })

        override fun observeByKind(kind: String): Flow<List<MedicationEntity>> =
            flowOf(rows.values.filter { it.kind == kind && it.discontinuedAt == null && it.pausedAt == null }.sortedBy { it.name })

        override fun observeForMember(memberId: String): Flow<List<MedicationEntity>> =
            flowOf(rows.values.filter { it.memberId == memberId && it.discontinuedAt == null && it.pausedAt == null }.sortedBy { it.name })

        override fun observeHistoryForMember(memberId: String): Flow<List<MedicationEntity>> =
            flowOf(rows.values.filter { it.memberId == memberId }.sortedBy { it.name })

        override suspend fun findById(id: String): MedicationEntity? = rows[id]

        override suspend fun countBlankMemberIds(): Int =
            rows.values.count { it.memberId.isBlank() }

        override suspend fun backfillBlankMemberIds(ownerId: String, hlc: String?): Int {
            var count = 0
            for ((id, row) in rows.toList()) {
                if (row.memberId.isBlank()) {
                    rows[id] = row.copy(
                        memberId = ownerId,
                        hlcUpdatedAt = hlc ?: row.hlcUpdatedAt,
                    )
                    count++
                }
            }
            return count
        }

        override suspend fun countOrphanedMemberIds(): Int {
            val valid = memberIds ?: return 0
            return rows.values.count { it.memberId.isNotBlank() && it.memberId !in valid }
        }

        override suspend fun rehomeOrphanedMedications(ownerId: String, hlc: String?): Int {
            val valid = memberIds ?: return 0
            var count = 0
            for ((id, row) in rows.toList()) {
                if (row.memberId.isNotBlank() && row.memberId !in valid) {
                    rows[id] = row.copy(
                        memberId = ownerId,
                        hlcUpdatedAt = hlc ?: row.hlcUpdatedAt,
                    )
                    count++
                }
            }
            return count
        }

        override suspend fun upsert(m: MedicationEntity) {
            rows[m.id] = m
        }
    }

    internal class FakeScheduleDao(
        private val medications: FakeMedicationDao,
    ) : MedicationScheduleDao {
        val rows = linkedMapOf<String, MedicationScheduleEntity>()

        private fun activeRows() = rows.values.filter { row ->
            medications.rows[row.medicationId]?.let { it.discontinuedAt == null } == true
        }

        override fun observeAll(): Flow<List<MedicationScheduleEntity>> =
            flowOf(sorted(activeRows()))

        override fun observeForMedication(medicationId: String): Flow<List<MedicationScheduleEntity>> =
            flowOf(sorted(activeRows().filter { it.medicationId == medicationId }))

        override fun observeForMember(memberId: String): Flow<List<MedicationScheduleEntity>> =
            flowOf(
                sorted(
                    activeRows().filter { row ->
                        medications.rows[row.medicationId]?.memberId == memberId
                    },
                ),
            )

        override suspend fun all(): List<MedicationScheduleEntity> =
            sorted(rows.values)

        override suspend fun allEnabled(): List<MedicationScheduleEntity> =
            sorted(activeRows().filter { it.enabled && medications.rows[it.medicationId]?.pausedAt == null })

        override suspend fun forAdherence(memberId: String, from: Long): List<MedicationScheduleEntity> =
            rows.values.filter { row ->
                val parent = medications.rows[row.medicationId] ?: return@filter false
                parent.memberId == memberId && if (parent.discontinuedAt == null) row.enabled
                else row.endedAt?.let { it > from } == true
            }

        override suspend fun forMedication(medicationId: String): List<MedicationScheduleEntity> =
            sorted(rows.values.filter { it.medicationId == medicationId })

        override suspend fun findById(id: String): MedicationScheduleEntity? = rows[id]

        override suspend fun upsert(s: MedicationScheduleEntity) {
            rows[s.id] = s
        }

        override suspend fun upsertAll(list: List<MedicationScheduleEntity>) {
            list.forEach { rows[it.id] = it }
        }

        override suspend fun deleteById(id: String) {
            rows.remove(id)
        }

        override suspend fun deleteForMedication(medicationId: String) {
            rows.entries.removeIf { it.value.medicationId == medicationId }
        }

        private fun sorted(rows: Collection<MedicationScheduleEntity>): List<MedicationScheduleEntity> =
            rows.sortedWith(compareBy({ it.medicationId }, { it.hour }, { it.minute }))
    }

    private class FakeLocalSyncWriter(vararg hlcs: String) : LocalSyncWriter {
        private val queue = ArrayDeque(hlcs.toList())

        override fun nextHlc(): String = queue.removeFirst()

        override suspend fun delete(type: SyncEntityType, pk: String) {
            error("MedicationRepository uses explicit transaction-scoped tombstones")
        }
        override suspend fun stamp(type: SyncEntityType, pk: String) {}
    }
}
