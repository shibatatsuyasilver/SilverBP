package com.silverbp.android.core

import android.content.ContextWrapper
import com.silverbp.android.core.db.BpDao
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.MemberDao
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.health.HealthConnectBpBridge
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * Pins the §3-5 invariant that a non-owner BP row ALWAYS has hcRecordId == null
 * (adversarial finding 3): re-attributing a previously-mirrored owner reading to
 * a family member must drop the inherited mirror id, otherwise the non-owner row
 * would point at the owner's Health Connect record (a cross-member privacy bug).
 */
class BpRepositoryTest {

    private val ownerId = "owner-uuid"
    private val memberId = "member-uuid"

    private fun reading(id: UUID, member: String, hcRecordId: String?) = BpReading(
        id = id,
        systolic = 120,
        diastolic = 80,
        pulse = 70,
        timestamp = Instant.ofEpochMilli(1_730_000_000_000L),
        memberId = member,
        hcRecordId = hcRecordId,
    )

    @Test
    fun reattributing_mirrored_owner_reading_to_member_clears_hcRecordId() = runTest {
        val bpDao = FakeBpDao()
        val repo = BpRepository(bpDao, ownerRepo())
        val id = UUID.randomUUID()

        // 1. Owner reading already mirrored: row carries hcRecordId = "abc".
        bpDao.seed(reading(id, ownerId, "abc").toEntityWith(ownerId, "abc"))

        // 2. Edit reattributes it to a non-owner member; the rebuilt reading
        //    carries hcRecordId = null (ConfirmReadingViewModel doesn't set it).
        repo.upsert(reading(id, memberId, hcRecordId = null))

        // 3. The persisted non-owner row must NOT have recovered "abc" off the
        //    existing row.
        val stored = bpDao.findById(id.toString())!!
        assertEquals(memberId, stored.memberId)
        assertNull("non-owner row must always have hcRecordId == null (§3-5)", stored.hcRecordId)
    }

    @Test
    fun editing_owner_reading_keeps_existing_hcRecordId() = runTest {
        val bpDao = FakeBpDao()
        val repo = BpRepository(bpDao, ownerRepo())
        val id = UUID.randomUUID()
        bpDao.seed(reading(id, ownerId, "abc").toEntityWith(ownerId, "abc"))

        // Editing an owner reading without re-supplying the mirror id keeps it.
        repo.upsert(reading(id, ownerId, hcRecordId = null))

        assertEquals("abc", bpDao.findById(id.toString())!!.hcRecordId)
    }

    @Test
    fun new_non_owner_reading_is_never_mirrored() = runTest {
        val bpDao = FakeBpDao()
        val repo = BpRepository(bpDao, ownerRepo())
        val id = UUID.randomUUID()

        repo.upsert(reading(id, memberId, hcRecordId = null))

        assertNull(bpDao.findById(id.toString())!!.hcRecordId)
    }

    @Test
    fun workout_capture_requires_the_current_owner_at_write_time() = runTest {
        val dao = FakeBpDao()
        val repo = BpRepository(dao, ownerRepo())
        val reading = reading(UUID.randomUUID(), ownerId, null)
        for (other in listOf(memberId, "")) {
            val error = runCatching { repo.upsertForOwner(reading.copy(memberId = other)) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
        assertEquals(0, dao.count())
        repo.upsertForOwner(reading)
        assertEquals(ownerId, dao.findById(reading.id.toString())?.memberId)
    }

    @Test
    fun local_upsert_stamps_hlc_from_sync_clock() = runTest {
        val bpDao = FakeBpDao()
        val localSync = FakeLocalSyncWriter(Hlc.of(1_730_000_010_000L, 0, 0xABCDL).packed)
        val repo = BpRepository(bpDao, ownerRepo(), localSync = localSync)
        val id = UUID.randomUUID()

        repo.upsert(reading(id, ownerId, hcRecordId = null))

        assertEquals(localSync.hlc, bpDao.findById(id.toString())!!.hlcUpdatedAt)
    }

    @Test
    fun local_delete_delegates_to_tombstone_writer() = runTest {
        val bpDao = FakeBpDao()
        val localSync = FakeLocalSyncWriter(Hlc.of(1_730_000_010_000L, 0, 0xABCDL).packed)
        val repo = BpRepository(bpDao, ownerRepo(), localSync = localSync)
        val id = UUID.randomUUID()

        repo.delete(id)

        assertEquals(SyncEntityType.BP_READING to id.toString(), localSync.deleted.single())
    }

    /**
     * #14 delete→HC-mirror path (observable half). The refactored [BpRepository.delete]
     * now loads `existing` first and, only when the row was actually mirrored AND a
     * bridge is wired AND the master toggle is on, asks the bridge to remove the HC
     * record. Here the row carries a non-null hcRecordId but no bridge is wired
     * (`healthConnect == null`, the production default for these tests), so the
     * HC-delete branch must short-circuit safely while the tombstone is still written.
     */
    @Test
    fun deleting_mirrored_reading_still_tombstones_when_no_bridge_wired() = runTest {
        val bpDao = FakeBpDao()
        val localSync = FakeLocalSyncWriter(Hlc.of(1_730_000_010_000L, 0, 0xABCDL).packed)
        val repo = BpRepository(bpDao, ownerRepo(), localSync = localSync)
        val id = UUID.randomUUID()
        // Row already mirrored to Health Connect (carries an hcRecordId).
        bpDao.seed(reading(id, ownerId, "abc").toEntityWith(ownerId, "abc"))

        repo.delete(id)

        assertEquals(SyncEntityType.BP_READING to id.toString(), localSync.deleted.single())
    }

    @Test
    fun deleting_mirrored_reading_without_sync_writer_removes_row() = runTest {
        val bpDao = FakeBpDao()
        // No localSync and no bridge: delete() must fall back to dao.delete and the
        // HC-delete branch must stay skipped even though the row was mirrored.
        val repo = BpRepository(bpDao, ownerRepo())
        val id = UUID.randomUUID()
        bpDao.seed(reading(id, ownerId, "abc").toEntityWith(ownerId, "abc"))

        repo.delete(id)

        assertNull(bpDao.findById(id.toString()))
    }

    /**
     * #14 delete→HC-mirror branch executed end-to-end. Wiring the REAL
     * [HealthConnectBpBridge] (around a null-base context) takes the
     * `existing.hcRecordId != null && bridge != null && enabled` path so the
     * actual `healthConnect.delete(pk)` line runs — it can't reach Health
     * Connect from a JVM test (client() == null), so it no-ops without throwing
     * while the local tombstone is still written.
     */
    @Test
    fun deleting_mirrored_reading_with_bridge_enabled_runs_hc_delete_branch() = runTest {
        val bpDao = FakeBpDao()
        val localSync = FakeLocalSyncWriter(Hlc.of(1_730_000_010_000L, 0, 0xABCDL).packed)
        val repo = BpRepository(
            bpDao,
            ownerRepo(),
            healthConnect = HealthConnectBpBridge(NoopContext()),
            healthConnectEnabled = { true },
            localSync = localSync,
        )
        val id = UUID.randomUUID()
        bpDao.seed(reading(id, ownerId, "abc").toEntityWith(ownerId, "abc"))

        repo.delete(id)

        assertEquals(SyncEntityType.BP_READING to id.toString(), localSync.deleted.single())
    }

    @Test
    fun upsert_rejects_out_of_range_values_before_persisting() = runTest {
        val bpDao = FakeBpDao()
        val repo = BpRepository(bpDao, ownerRepo())
        val id = UUID.randomUUID()

        val thrown = runCatching {
            repo.upsert(reading(id, ownerId, hcRecordId = null).copy(systolic = 300))
        }.exceptionOrNull()

        assertTrue(thrown is IllegalArgumentException)
        assertNull(bpDao.findById(id.toString()))
    }

    private val sessionId = UUID.randomUUID().toString()

    private fun sessionReading(sequence: Int, target: Int = 3) =
        reading(UUID.randomUUID(), ownerId, null).copy(
            measurementSessionId = sessionId,
            measurementSequence = sequence,
            sessionTargetCount = target,
            sessionIntervalSeconds = 60,
        )

    @Test
    fun onlyOriginalOwnerReadingsReachHealthConnect() = runTest {
        val writes = mutableListOf<UUID>()
        val deletes = mutableListOf<String>()
        val bridge = object : BpHealthConnectBridge {
            override suspend fun write(reading: BpReading): String {
                writes += reading.id
                return "mirror-${reading.id}"
            }
            override suspend fun delete(readingId: String) {
                deletes += readingId
            }
        }
        val dao = FakeBpDao()
        val repo = BpRepository(dao, ownerRepo(), bridge, healthConnectEnabled = { true })
        val complete = (1..2).map { sessionReading(it, target = 2) }
        complete.forEach { repo.upsert(it) }
        val early = sessionReading(1).copy(measurementSessionId = "early")
        repo.upsert(early)
        repo.endSession(ownerId, "early")
        val family = sessionReading(1).copy(measurementSessionId = "family", memberId = memberId)
        repo.upsert(family)
        repo.endSession(memberId, "family")

        assertEquals(4, dao.count())
        assertEquals((complete + early).map { it.id }, writes)
        assertTrue(dao.findUnmirrored(ownerId).isEmpty())
        assertNull(repo.findById(family.id)?.hcRecordId)
        repo.delete(family.id)
        repo.delete(early.id)
        assertEquals(listOf(early.id.toString()), deletes)
    }

    @Test
    fun finalReadingClosesAllRowsInOneWriteAndAdvancesTheirSyncClocks() = runTest {
        val dao = FakeBpDao()
        var transactions = 0
        val sync = object : LocalSyncWriter {
            var counter = 0L
            override fun nextHlc() = Hlc.of(++counter, 0, 1L).packed
            override suspend fun delete(type: SyncEntityType, pk: String) = error("unused")
            override suspend fun stamp(type: SyncEntityType, pk: String) = error("unused")
        }
        val repo = BpRepository(dao, ownerRepo(), localSync = sync, inTransaction = { block ->
            transactions++
            block()
        })
        val readings = (1..3).map { sessionReading(it) }
        repo.upsert(readings[0])
        repo.upsert(readings[1])
        val before = dao.sessionReadings(sessionId)
        assertTrue(before.all { it.sessionEndedAt == null })
        repo.upsert(readings[2])

        val rows = dao.sessionReadings(sessionId)
        assertEquals(3, transactions)
        assertEquals(3, dao.count())
        assertEquals(readings.map { it.id.toString() }, rows.map { it.id })
        assertTrue(rows.map { it.sessionEndedAt }.distinct().single() != null)
        assertTrue(before.zip(rows).all { (old, new) -> new.hlcUpdatedAt > old.hlcUpdatedAt })
        assertTrue(rows.all { it.hlcUpdatedAt != "0" })
    }

    @Test
    fun earlyFinishIsMemberScopedAndDoesNotAllowAnotherAppend() = runTest {
        val repo = BpRepository(FakeBpDao(), ownerRepo())
        val first = sessionReading(1)
        val second = sessionReading(2)
        repo.upsert(first)
        repo.upsert(second)
        repo.endSession(memberId, sessionId)
        assertNull(repo.findById(first.id)?.sessionEndedAt)
        repo.endSession(ownerId, sessionId)
        val saved = repo.observeSession(ownerId, sessionId).first()
        assertEquals(listOf(first.id, second.id), saved.map { it.id })
        assertTrue(saved.map { it.sessionEndedAt }.distinct().single() != null)
        assertTrue(runCatching { repo.upsert(sessionReading(3)) }.exceptionOrNull() is IllegalArgumentException)
        repo.endSession(ownerId, sessionId)
        assertEquals(saved, repo.observeSession(ownerId, sessionId).first())
    }

    @Test
    fun rejectsMixedMembersDuplicateSlotsAndChangedSessionConfiguration() = runTest {
        val repo = BpRepository(FakeBpDao(), ownerRepo())
        val first = sessionReading(1)
        repo.upsert(first)
        val second = sessionReading(2)
        listOf(
            first.copy(memberId = memberId),
            second.copy(memberId = memberId),
            second.copy(memberId = ""),
            second.copy(measurementSequence = 1),
            second.copy(measurementSequence = 3),
            second.copy(sessionTargetCount = 2),
            second.copy(sessionIntervalSeconds = 90),
            second.copy(measurementSessionId = null),
        ).forEach { invalid ->
            assertTrue(runCatching { repo.upsert(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(1, repo.count(ownerId))
        assertEquals(0, repo.count(memberId))
    }

    @Test
    fun staleEditorAndDeleteUndoCannotDetachOrReopenCompletedSession() = runTest {
        val repo = BpRepository(FakeBpDao(), ownerRepo())
        val first = sessionReading(1, target = 2)
        val second = sessionReading(2, target = 2)
        repo.upsert(first)
        val stale = requireNotNull(repo.findById(first.id))
        repo.upsert(second)
        val endedAt = requireNotNull(repo.findById(second.id)?.sessionEndedAt)
        repo.upsert(reading(first.id, ownerId, null).copy(systolic = 133))
        val edited = requireNotNull(repo.findById(first.id))
        assertEquals(133, edited.systolic)
        assertTrue(runCatching { repo.restore(stale) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(edited, repo.findById(first.id))
        assertEquals(stale.createdAt, edited.createdAt)
        assertEquals(endedAt, edited.sessionEndedAt)

        repo.delete(first.id)
        val retained = repo.observeSession(ownerId, sessionId).first().single()
        assertEquals(2, retained.measurementSequence)
        assertEquals(endedAt, retained.sessionEndedAt)
        repo.restore(stale)
        val rows = repo.observeSession(ownerId, sessionId).first()
        assertEquals(listOf(first.id, second.id), rows.map { it.id })
        assertTrue(rows.all { it.sessionEndedAt == endedAt })
    }

    private fun BpReading.toEntityWith(member: String, hc: String?) = BpReadingEntity(
        id = id.toString(),
        systolic = systolic,
        diastolic = diastolic,
        pulse = pulse,
        timestamp = timestamp.toEpochMilli(),
        arm = arm.raw,
        posture = posture.raw,
        partOfDay = partOfDay.raw,
        beforeMedication = beforeMedication,
        photoFilename = photoFilename,
        confidence = confidence,
        source = source.raw,
        note = note,
        irregularHeartbeat = irregularHeartbeat,
        medicationId = medicationId?.toString(),
        memberId = member,
        createdAt = createdAt.toEpochMilli(),
        updatedAt = updatedAt.toEpochMilli(),
        hcRecordId = hc,
    )

    private fun ownerRepo(): MemberRepository {
        val dao = FakeMemberDao()
        // Seed the owner synchronously so ownerId() resolves to ownerId.
        dao.seedOwner(ownerId)
        return MemberRepository(dao)
    }

    // --- in-memory fakes ---

    /**
     * Null-base context: the real [HealthConnectBpBridge.client] resolves to
     * null under the stubbed android.jar, so write/delete no-op without
     * touching Health Connect. Same proven trick as `ModelDownloaderTest`.
     */
    private class NoopContext : ContextWrapper(null)

    internal class FakeBpDao : BpDao {
        private val rows = mutableMapOf<String, BpReadingEntity>()
        fun seed(e: BpReadingEntity) { rows[e.id] = e }
        override fun observeLatest(): Flow<BpReadingEntity?> = flowOf(rows.values.maxByOrNull { it.timestamp })
        override fun observeAll(): Flow<List<BpReadingEntity>> = flowOf(rows.values.toList())
        override fun observeRange(from: Long, to: Long): Flow<List<BpReadingEntity>> = flowOf(emptyList())
        override fun observeLatest(memberId: String): Flow<BpReadingEntity?> =
            flowOf(rows.values.filter { it.memberId == memberId }.maxByOrNull { it.timestamp })
        override fun observeAll(memberId: String): Flow<List<BpReadingEntity>> =
            flowOf(rows.values.filter { it.memberId == memberId })
        override fun observeSession(memberId: String, sessionId: String): Flow<List<BpReadingEntity>> =
            flowOf(rows.values.filter { it.memberId == memberId && it.measurementSessionId == sessionId }
                .sortedBy { it.measurementSequence })
        override fun observeOpenSession(memberId: String): Flow<List<BpReadingEntity>> = error("unused")
        override suspend fun sessionReadings(sessionId: String) = rows.values
            .filter { it.measurementSessionId == sessionId }.sortedBy { it.measurementSequence }
        override suspend fun markMirrored(id: String, ownerId: String, recordId: String) {
            val row = rows[id] ?: return
            if (row.memberId == ownerId) rows[id] = row.copy(hcRecordId = recordId)
        }
        override fun observeFiltered(
            memberId: String, startInclusive: Long, endExclusive: Long, keyword: String,
            anyArm: Boolean, arms: List<String>, anyPosture: Boolean, postures: List<String>,
            beforeMedication: Boolean?, irregularHeartbeat: Boolean?,
            minSystolic: Double?, maxSystolic: Double?, minDiastolic: Double?, maxDiastolic: Double?,
            minPulse: Double?, maxPulse: Double?,
        ): Flow<List<BpReadingEntity>> = error("unused")
        override fun observeRange(memberId: String, from: Long, to: Long): Flow<List<BpReadingEntity>> = flowOf(emptyList())
        override suspend fun count(memberId: String): Int = rows.values.count { it.memberId == memberId }
        override suspend fun findById(id: String): BpReadingEntity? = rows[id]
        override suspend fun insert(r: BpReadingEntity) { rows[r.id] = r }
        override suspend fun update(r: BpReadingEntity) { rows[r.id] = r }
        override suspend fun delete(id: String) { rows.remove(id) }
        override suspend fun count(): Int = rows.size
        override suspend fun findUnmirrored(ownerId: String): List<BpReadingEntity> =
            rows.values.filter { it.hcRecordId == null && it.memberId == ownerId }
    }

    internal class FakeMemberDao : MemberDao {
        private val rows = mutableMapOf<String, MemberEntity>()
        fun seedOwner(id: String) {
            rows[id] = MemberEntity(
                id = id, displayName = "", isOwner = true, birthYear = null,
                hasDiabetes = false, hasCKD = false, hasASCVD = false,
                guideline = "taiwan2022", colorIndex = 0, sortOrder = 0,
                archived = false, createdAt = 1L, updatedAt = 1L,
            )
        }
        override fun observeActive(): Flow<List<MemberEntity>> =
            flowOf(rows.values.filter { !it.archived }.sortedBy { it.sortOrder })
        override suspend fun getAll(): List<MemberEntity> = rows.values.sortedBy { it.sortOrder }
        override suspend fun getOwner(): MemberEntity? = rows.values.firstOrNull { it.isOwner }
        override suspend fun findById(id: String): MemberEntity? = rows[id]
        override suspend fun upsert(m: MemberEntity) { rows[m.id] = m }
        override suspend fun archive(id: String, now: Long) {}
        override suspend fun unarchive(id: String, now: Long) {}
        override suspend fun updateSortOrder(id: String, sortOrder: Int, now: Long) {}
        override suspend fun count(): Int = rows.size
        override suspend fun deleteById(id: String) { rows.remove(id) }
    }

    private class FakeLocalSyncWriter(val hlc: String) : LocalSyncWriter {
        val deleted = mutableListOf<Pair<SyncEntityType, String>>()
        override fun nextHlc(): String = hlc
        override suspend fun delete(type: SyncEntityType, pk: String) {
            deleted += type to pk
        }
        override suspend fun stamp(type: SyncEntityType, pk: String) {}
    }
}
