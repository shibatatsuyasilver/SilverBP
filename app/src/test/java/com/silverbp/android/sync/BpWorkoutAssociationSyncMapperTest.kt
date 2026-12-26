package com.silverbp.android.sync

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.db.FakeBpWorkoutAssociationDao
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.core.db.SyncOutboxEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.LwwMerger
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.transport.SyncRecordCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BpWorkoutAssociationSyncMapperTest {

    private fun fixture(id: String = "assoc-001") = BpWorkoutAssociationEntity(
        id = id,
        bpReadingId = "bp-001",
        sessionId = "session-001",
        sessionType = "cardio",
        contextType = "pre",
        createdAt = 1_730_000_000_500L,
        hlcUpdatedAt = "0".repeat(32),
    )

    @Test
    fun assoc_cbor_round_trip_preserves_record() {
        val mapper = BpWorkoutAssociationSyncMapper(FakeBpWorkoutAssociationDao(), FakeSyncDao())
        val hlc = Hlc.of(1_730_000_001_000L, 0, 0xABCDL)
        val original = mapper.encode(fixture(), hlc)
        val decoded = SyncRecordCodec.decode(SyncRecordCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun assoc_round_trip_apply_preserves_context_and_type() = runTest {
        val dao = FakeBpWorkoutAssociationDao()
        val mapper = BpWorkoutAssociationSyncMapper(dao, FakeSyncDao())
        val entity = fixture().copy(sessionType = "strength", contextType = "post")
        val hlc = Hlc.of(1_730_000_001_000L, 0, 0xABCDL)
        val decoded = SyncRecordCodec.decode(SyncRecordCodec.encode(mapper.encode(entity, hlc)))
        mapper.apply(decoded)

        val stored = dao.forSession(entity.sessionId).single()
        assertEquals(entity.copy(hlcUpdatedAt = hlc.packed), stored)
        assertEquals("strength", stored.sessionType)
        assertEquals("post", stored.contextType)
        assertEquals(SyncEntityType.BP_WORKOUT_ASSOCIATION, decoded.type)
    }

    @Test
    fun assoc_tombstone_writes_tombstone_without_row() = runTest {
        val dao = FakeBpWorkoutAssociationDao()
        val syncDao = FakeSyncDao()
        val mapper = BpWorkoutAssociationSyncMapper(dao, syncDao)
        val tombstone = mapper.encode(fixture(), Hlc.of(1L, 0, 1L)).copy(
            deletedAt = 1_730_000_010_000L,
            payload = emptyMap(),
        )
        mapper.apply(tombstone)
        assertEquals(0, dao.listAll().size)
        val ts = syncDao.tombstoneFor(SyncEntityType.BP_WORKOUT_ASSOCIATION.tableName, fixture().id)
        assertEquals(tombstone.deletedAt, ts?.deletedAt)
    }

    @Test
    fun unlink_and_relink_agree_between_restore_and_lan_even_if_old_tombstone_arrives_last() = runTest {
        val dao = FakeBpWorkoutAssociationDao()
        val syncDao = FakeSyncDao()
        val mapper = BpWorkoutAssociationSyncMapper(dao, syncDao)
        val gate = LwwMerger(
            inner = { mapper.apply(it) },
            localHlc = {
                LwwTables.resolveLocalHlc(
                    dao.findById(it.pk)?.hlcUpdatedAt,
                    syncDao.tombstoneFor(it.type.tableName, it.pk)?.hlc,
                )
            },
        )
        val versions = RestoreVersions()
        val created = mapper.encode(fixture(), Hlc.of(1000L, 0, 1L))
        val removed = created.copy(hlc = Hlc.of(2000L, 0, 1L), deletedAt = 2000L, payload = emptyMap())
        val changed = mapper.encode(fixture().copy(bpReadingId = "bp-002"), Hlc.of(3000L, 0, 1L))
        assertTrue(gate.apply(created))
        assertEquals(RestoreDecision.Insert, versions.simulate(created))
        assertTrue(gate.apply(removed))
        assertEquals(RestoreDecision.Delete, versions.simulate(removed))
        assertTrue(dao.listAll().isEmpty())
        assertTrue(versions.ids(created.type).isEmpty())
        assertTrue(gate.apply(changed))
        assertEquals(RestoreDecision.Insert, versions.simulate(changed))
        assertFalse(gate.apply(removed))
        assertEquals(RestoreDecision.KeepNewerLocal, versions.simulate(removed))
        assertEquals("bp-002", dao.listAll().single().bpReadingId)
        assertEquals(setOf(created.pk), versions.ids(created.type))
    }

    @Test
    fun lww_assoc_tombstone_blocks_stale_live_resurrection() = runTest {
        val dao = FakeBpWorkoutAssociationDao()
        val syncDao = FakeSyncDao().apply {
            val tombHlc = Hlc.of(5_000L, 0, 0xABCDL)
            upsertTombstone(
                TombstoneEntity(
                    entityType = SyncEntityType.BP_WORKOUT_ASSOCIATION.tableName,
                    pk = fixture().id,
                    hlc = tombHlc.packed,
                    deletedAt = 5_000L,
                ),
            )
        }
        val mapper = BpWorkoutAssociationSyncMapper(dao, syncDao)
        val gate = LwwMerger(
            inner = { rec -> mapper.apply(rec) },
            localHlc = { rec ->
                LwwTables.resolveLocalHlc(
                    dao.findById(rec.pk)?.hlcUpdatedAt,
                    syncDao.tombstoneFor(rec.type.tableName, rec.pk)?.hlc,
                )
            },
        )

        val stalePeerAssoc = mapper.encode(fixture(), Hlc.of(2_000L, 0, 0xABCDL))

        assertFalse(gate.apply(stalePeerAssoc))
        assertEquals(0, dao.listAll().size)
    }

    // --- in-memory fakes (no Room / Robolectric required) ---

    private class FakeSyncDao : SyncDao {
        override suspend fun allDevices(): List<com.silverbp.android.core.db.SyncDeviceEntity> = emptyList()
        private val tombstones = mutableMapOf<Pair<String, String>, TombstoneEntity>()
        private val devices = mutableMapOf<String, SyncDeviceEntity>()
        private val outbox = mutableListOf<SyncOutboxEntity>()
        private var nextSeq = 1L
        override suspend fun upsertTombstone(tombstone: TombstoneEntity) {
            tombstones[tombstone.entityType to tombstone.pk] = tombstone
        }
        override suspend fun rawHlc(query: androidx.sqlite.db.SupportSQLiteQuery): String? = null
        override suspend fun tombstoneFor(entityType: String, pk: String): TombstoneEntity? =
            tombstones[entityType to pk]
        override suspend fun tombstonesSince(sinceHlc: String): List<TombstoneEntity> =
            tombstones.values.filter { it.hlc > sinceHlc }.sortedBy { it.hlc }
        override suspend fun gcTombstones(pruneBeforeHlc: String): Int {
            val n = tombstones.values.count { it.hlc < pruneBeforeHlc }
            tombstones.entries.removeIf { it.value.hlc < pruneBeforeHlc }
            return n
        }
        override suspend fun upsertDevice(device: SyncDeviceEntity) { devices[device.deviceId] = device }
        override fun devicesFlow(): Flow<List<SyncDeviceEntity>> =
            flowOf(devices.values.sortedByDescending { it.lastSeenAt })
        override suspend fun device(deviceId: String): SyncDeviceEntity? = devices[deviceId]
        override suspend fun touchDevice(deviceId: String, nowMs: Long, hlc: String) {
            devices[deviceId]?.let { devices[deviceId] = it.copy(lastSeenAt = nowMs, lastHlcSeen = hlc) }
        }
        override suspend fun forgetDevice(deviceId: String) { devices.remove(deviceId) }
        override suspend fun minLastHlcSeen(): String? = devices.values.minOfOrNull { it.lastHlcSeen }
        override suspend fun enqueueOutbox(entry: SyncOutboxEntity): Long {
            val seq = nextSeq++
            outbox += entry.copy(seq = seq)
            return seq
        }
        override suspend fun peekOutbox(limit: Int): List<SyncOutboxEntity> =
            outbox.sortedBy { it.seq }.take(limit)
        override suspend fun ackOutboxThrough(seq: Long): Int {
            val n = outbox.count { it.seq <= seq }
            outbox.removeAll { it.seq <= seq }
            return n
        }
    }
}
