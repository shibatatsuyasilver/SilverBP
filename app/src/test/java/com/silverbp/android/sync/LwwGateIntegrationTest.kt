package com.silverbp.android.sync

import androidx.sqlite.db.SupportSQLiteQuery
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.core.db.BpDao
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.core.db.SyncOutboxEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.LwwMerger
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * App-side integration of the B6 LWW gate over a real [BpReadingSyncMapper] —
 * the exact composition [CombinedRoomSyncSink] uses (LwwMerger →
 * LwwTables.resolveLocalHlc(local row hlc, tombstone hlc) → mapper.apply). Pins
 * that a stale peer copy can no longer REPLACE a newer local edit and that a
 * stale tombstone can no longer resurrect-then-delete a newer row — the data
 * loss the audit flagged.
 */
class LwwGateIntegrationTest {

    private val node = 0x1234_5678_9ABC_DEF0L

    private fun reading(id: String, sys: Int, hlc: Hlc) = BpReadingEntity(
        id = id,
        systolic = sys,
        diastolic = 80,
        pulse = 70,
        timestamp = 1_730_000_000_000L,
        arm = "left",
        posture = "sitting",
        partOfDay = "morning",
        beforeMedication = false,
        photoFilename = null,
        confidence = 1.0,
        source = "manual",
        note = "",
        irregularHeartbeat = false,
        medicationId = null,
        memberId = "owner-1",
        createdAt = 1L,
        updatedAt = 1L,
        hlcUpdatedAt = hlc.packed,
    )

    /** Builds the gate exactly as CombinedRoomSyncSink does for a bp_reading. */
    private fun gateOver(bpDao: BpDao, syncDao: SyncDao): LwwMerger {
        val mapper = BpReadingSyncMapper(bpDao, syncDao)
        return LwwMerger(
            inner = { rec -> mapper.apply(rec) },
            localHlc = { rec ->
                val (table, pkCol) = LwwTables.pkColumnFor(rec.type) ?: return@LwwMerger null
                LwwTables.resolveLocalHlc(
                    syncDao.localRowHlc(table, pkCol, rec.pk),
                    syncDao.tombstoneFor(rec.type.tableName, rec.pk)?.hlc,
                )
            },
        )
    }

    @Test
    fun stale_peer_copy_does_not_overwrite_newer_local_edit() = runTest {
        // Local row was edited at hlc=5000 (sys=150). Peer ships its old copy
        // (hlc=2000, sys=120). The edit must survive.
        val localHlc = Hlc.of(5_000L, 0, node)
        val bpDao = FakeBpDao().apply { insert(reading("r1", 150, localHlc)) }
        val syncDao = FakeSyncDao().apply { liveHlc = localHlc.packed }
        val gate = gateOver(bpDao, syncDao)

        val stalePeer = SyncRecord(
            type = SyncEntityType.BP_READING,
            pk = "r1",
            hlc = Hlc.of(2_000L, 0, node),
            deletedAt = null,
            payload = mapOf(1 to SyncValue.Int64(120), 2 to SyncValue.Int64(80), 4 to SyncValue.Int64(1L)),
        )
        val applied = gate.apply(stalePeer)

        assertFalse("stale peer record must be rejected", applied)
        assertEquals("local edit must survive", 150, bpDao.findById("r1")?.systolic)
    }

    @Test
    fun newer_peer_edit_overwrites_local() = runTest {
        val bpDao = FakeBpDao().apply { insert(reading("r1", 120, Hlc.of(1_000L, 0, node))) }
        val syncDao = FakeSyncDao().apply { liveHlc = Hlc.of(1_000L, 0, node).packed }
        val gate = gateOver(bpDao, syncDao)

        val newer = SyncRecord(
            type = SyncEntityType.BP_READING,
            pk = "r1",
            hlc = Hlc.of(9_000L, 0, node),
            deletedAt = null,
            payload = mapOf(1 to SyncValue.Int64(160), 2 to SyncValue.Int64(95), 4 to SyncValue.Int64(1L)),
        )
        assertTrue(gate.apply(newer))
        assertEquals(160, bpDao.findById("r1")?.systolic)
    }

    @Test
    fun stale_tombstone_does_not_delete_newer_local_row() = runTest {
        // Local row re-added/edited at hlc=8000; an older delete (hlc=3000)
        // must NOT take it out.
        val localHlc = Hlc.of(8_000L, 0, node)
        val bpDao = FakeBpDao().apply { insert(reading("r1", 130, localHlc)) }
        val syncDao = FakeSyncDao().apply { liveHlc = localHlc.packed }
        val gate = gateOver(bpDao, syncDao)

        val staleTomb = SyncRecord(
            type = SyncEntityType.BP_READING,
            pk = "r1",
            hlc = Hlc.of(3_000L, 0, node),
            deletedAt = 3_000L,
            payload = emptyMap(),
        )
        assertFalse(gate.apply(staleTomb))
        assertNotNull("newer row must survive a stale tombstone", bpDao.findById("r1"))
    }

    @Test
    fun newer_tombstone_deletes_and_records_tombstone() = runTest {
        val bpDao = FakeBpDao().apply { insert(reading("r1", 130, Hlc.of(2_000L, 0, node))) }
        val syncDao = FakeSyncDao().apply { liveHlc = Hlc.of(2_000L, 0, node).packed }
        val gate = gateOver(bpDao, syncDao)

        val tomb = SyncRecord(
            type = SyncEntityType.BP_READING,
            pk = "r1",
            hlc = Hlc.of(6_000L, 0, node),
            deletedAt = 6_000L,
            payload = emptyMap(),
        )
        assertTrue(gate.apply(tomb))
        assertNull(bpDao.findById("r1"))
        assertNotNull(syncDao.tombstoneFor("bp_reading", "r1"))
    }

    @Test
    fun pre_sync_zero_hlc_loses_to_real_incoming() = runTest {
        // A legacy local row with hlcUpdatedAt="0" must be overwritable by any
        // real inbound HLC (resolveLocalHlc treats "0" as no local trace).
        val bpDao = FakeBpDao().apply { insert(reading("r1", 110, Hlc.ZERO).copy(hlcUpdatedAt = "0")) }
        val syncDao = FakeSyncDao().apply { liveHlc = "0" }
        val gate = gateOver(bpDao, syncDao)

        val incoming = SyncRecord(
            type = SyncEntityType.BP_READING,
            pk = "r1",
            hlc = Hlc.of(1_000L, 0, node),
            deletedAt = null,
            payload = mapOf(1 to SyncValue.Int64(140), 2 to SyncValue.Int64(90), 4 to SyncValue.Int64(1L)),
        )
        assertTrue("real HLC must beat pre-sync '0'", gate.apply(incoming))
        assertEquals(140, bpDao.findById("r1")?.systolic)
    }

    @Test
    fun resolveLocalHlc_picks_greater_of_live_and_tombstone() {
        val older = Hlc.of(1_000L, 0, node).packed
        val newer = Hlc.of(2_000L, 0, node).packed
        assertEquals(Hlc(newer), LwwTables.resolveLocalHlc(live = older, tombstone = newer))
        assertEquals(Hlc(newer), LwwTables.resolveLocalHlc(live = newer, tombstone = older))
        assertNull(LwwTables.resolveLocalHlc(live = null, tombstone = null))
        assertNull(LwwTables.resolveLocalHlc(live = "0", tombstone = null))
        assertNull(LwwTables.resolveLocalHlc(live = "0".repeat(Hlc.HEX_LEN), tombstone = "0"))
    }

    @Test
    fun restore_sink_reports_only_writes_that_pass_the_same_gate_as_preview() = runTest {
        val bp = FakeBpDao()
        val sync = FakeSyncDao()
        val mapper = BpReadingSyncMapper(bp, sync)
        val sink = restoreSink(mapper, sync)
        val actual = RestoreVersions()
        val preview = RestoreVersions()
        val first = mapper.encode(reading("row", 120, Hlc.ZERO), Hlc.of(100, 0, node))
        val edit = mapper.encode(reading("row", 140, Hlc.ZERO), Hlc.of(200, 0, node))
        val deletion = edit.copy(hlc = Hlc.of(300, 0, node), deletedAt = 300, payload = emptyMap())
        suspend fun check(record: SyncRecord, expected: RestoreDecision) {
            assertEquals(expected, preview.simulate(record))
            assertEquals(expected, sink.applyRestore(record, actual))
            assertEquals(preview.ids(record.type), actual.ids(record.type))
        }
        check(first, RestoreDecision.Insert)
        check(edit, RestoreDecision.Update)
        check(first, RestoreDecision.KeepNewerLocal)
        check(edit, RestoreDecision.Duplicate)
        check(first.copy(deletedAt = 100, payload = emptyMap()), RestoreDecision.KeepNewerLocal)
        assertEquals(140, bp.findById("row")?.systolic)
        check(deletion, RestoreDecision.Delete)
        check(deletion, RestoreDecision.Duplicate)
        check(edit, RestoreDecision.KeepNewerLocal)
        assertNull(bp.findById("row"))
        assertEquals(deletion.hlc.packed, sync.tombstoneFor("bp_reading", "row")?.hlc)
        check(deletion.copy(pk = "absent"), RestoreDecision.RecordTombstone)
        check(edit.copy(hlc = Hlc.of(400, 0, node)), RestoreDecision.Insert)
        check(first.copy(type = SyncEntityType.BLOB_META), RestoreDecision.SkipUnsupported)
        // An omitted optional mapper must not count a successful dispatch.
        assertEquals(RestoreDecision.SkipUnsupported, sink.applyRestore(first.copy(type = SyncEntityType.FOOD_LOG), actual))
        assertTrue(actual.ids(SyncEntityType.FOOD_LOG).isEmpty())
    }

    @Test
    fun failed_dispatch_leaves_the_restore_index_unchanged() = runTest {
        val sync = FakeSyncDao()
        val mapper = BpReadingSyncMapper(unusedDao(), sync)
        val sink = restoreSink(mapper, sync)
        val versions = RestoreVersions()
        val record = mapper.encode(reading("r", 120, Hlc.ZERO), Hlc.of(100, 0, node))
        val failure = runCatching { sink.applyRestore(record, versions) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(RestoreDecision.Insert, versions.decide(record))
    }

    private inline fun <reified T> unusedDao(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, _, _ -> error("Unexpected DAO call") } as T

    private fun restoreSink(mapper: BpReadingSyncMapper, sync: SyncDao) = CombinedRoomSyncSink(
        bpMapper = mapper,
        exerciseSessionMapper = ExerciseSessionSyncMapper(unusedDao(), sync),
        routePointMapper = RoutePointSyncMapper(unusedDao()),
        medicationMapper = MedicationSyncMapper(unusedDao(), sync, unusedDao()),
        medicationRevisionMapper = MedicationRevisionSyncMapper(unusedDao(), unusedDao(), sync),
        medicationScheduleMapper = MedicationScheduleSyncMapper(unusedDao(), sync, unusedDao()),
        medicationDoseMapper = MedicationDoseSyncMapper(unusedDao()),
        dailyStepLogMapper = DailyStepLogSyncMapper(unusedDao()),
        achievementMapper = AchievementSyncMapper(unusedDao()),
        coachPlanMapper = CoachPlanSyncMapper(unusedDao()),
        coachTaskMapper = CoachTaskSyncMapper(unusedDao()),
        sleepLogMapper = SleepLogSyncMapper(unusedDao()),
        dietCheckMapper = DietCheckSyncMapper(unusedDao()),
        syncDao = sync,
    )

    // --- fakes ---

    private class FakeBpDao : BpDao {
        private val rows = mutableMapOf<String, BpReadingEntity>()
        override fun observeLatest(): Flow<BpReadingEntity?> = flowOf(rows.values.firstOrNull())
        override fun observeAll(): Flow<List<BpReadingEntity>> = flowOf(rows.values.toList())
        override fun observeRange(from: Long, to: Long): Flow<List<BpReadingEntity>> = flowOf(emptyList())
        override fun observeLatest(memberId: String): Flow<BpReadingEntity?> = flowOf(null)
        override fun observeAll(memberId: String): Flow<List<BpReadingEntity>> = flowOf(emptyList())
        override fun observeSession(memberId: String, sessionId: String): Flow<List<BpReadingEntity>> = error("unused")
        override fun observeOpenSession(memberId: String): Flow<List<BpReadingEntity>> = error("unused")
        override suspend fun sessionReadings(sessionId: String): List<BpReadingEntity> = error("unused")
        override suspend fun markMirrored(id: String, ownerId: String, recordId: String) = error("unused")
        override fun observeFiltered(
            memberId: String, startInclusive: Long, endExclusive: Long, keyword: String,
            anyArm: Boolean, arms: List<String>, anyPosture: Boolean, postures: List<String>,
            beforeMedication: Boolean?, irregularHeartbeat: Boolean?,
            minSystolic: Double?, maxSystolic: Double?, minDiastolic: Double?, maxDiastolic: Double?,
            minPulse: Double?, maxPulse: Double?,
        ): Flow<List<BpReadingEntity>> = error("unused")
        override fun observeRange(memberId: String, from: Long, to: Long): Flow<List<BpReadingEntity>> =
            flowOf(emptyList())
        override suspend fun count(memberId: String): Int = 0
        override suspend fun findById(id: String): BpReadingEntity? = rows[id]
        override suspend fun insert(r: BpReadingEntity) { rows[r.id] = r }
        override suspend fun update(r: BpReadingEntity) { rows[r.id] = r }
        override suspend fun delete(id: String) { rows.remove(id) }
        override suspend fun count(): Int = rows.size
        override suspend fun findUnmirrored(ownerId: String): List<BpReadingEntity> = emptyList()
    }

    internal class FakeSyncDao : SyncDao {
        override suspend fun allDevices(): List<com.silverbp.android.core.db.SyncDeviceEntity> = emptyList()
        /** Controllable live-row hlc returned by [localRowHlc]. */
        var liveHlc: String? = null
        private val tombstones = mutableMapOf<Pair<String, String>, TombstoneEntity>()

        override suspend fun upsertTombstone(tombstone: TombstoneEntity) {
            tombstones[tombstone.entityType to tombstone.pk] = tombstone
        }
        override suspend fun rawHlc(query: SupportSQLiteQuery): String? = liveHlc
        override suspend fun tombstoneFor(entityType: String, pk: String): TombstoneEntity? =
            tombstones[entityType to pk]
        override suspend fun tombstonesSince(sinceHlc: String): List<TombstoneEntity> =
            tombstones.values.filter { it.hlc > sinceHlc }
        override suspend fun gcTombstones(pruneBeforeHlc: String): Int = 0
        override suspend fun upsertDevice(device: SyncDeviceEntity) {}
        override fun devicesFlow(): Flow<List<SyncDeviceEntity>> = flowOf(emptyList())
        override suspend fun device(deviceId: String): SyncDeviceEntity? = null
        override suspend fun touchDevice(deviceId: String, nowMs: Long, hlc: String) {}
        override suspend fun forgetDevice(deviceId: String) {}
        override suspend fun minLastHlcSeen(): String? = null
        override suspend fun enqueueOutbox(entry: SyncOutboxEntity): Long = 0
        override suspend fun peekOutbox(limit: Int): List<SyncOutboxEntity> = emptyList()
        override suspend fun ackOutboxThrough(seq: Long): Int = 0
    }
}
