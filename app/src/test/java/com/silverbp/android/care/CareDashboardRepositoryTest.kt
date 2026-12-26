package com.silverbp.android.care

import com.silverbp.android.core.db.CareGrantDao
import com.silverbp.android.core.db.CareGrantEntity
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.care.CareRecord
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.pairing.PairingKeyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CareDashboardRepositoryTest {
    @Test
    fun onlyValidAcceptedIncomingGrantsCanFetchPayloads() = runTest {
        val f = DashboardFixture { 1_000L }
        listOf(
            row("valid"),
            row("outgoing").copy(incoming = false),
            row("pending").copy(accepted = false),
            row("revoked") { copy(revokedAt = 999) },
            row("expired", expiresAt = 1_000),
            row("future") { copy(createdAt = 1_001) },
            row("wrongTarget") { copy(peerDeviceId = "other", recipientId = "other") },
            row("wrongSource") { copy(sourceDeviceId = "other") },
            row("wrongMember").copy(memberId = "other"),
            row("wrongGrant").copy(id = "other"),
            row("invalid") { copy(dataTypes = 0) },
            row("badScope").copy(scopeJson = "{"),
        ).forEach { f.upsert(it) }

        val state = f.repository.observe(flowOf(CareDashboardSelection("pending"))).first()
        assertEquals("valid", state.members.single().grant.id)
        assertEquals(listOf("valid"), f.payloadReads)
        assertNull(state.page)
        assertNull(state.selection.grantId)
    }

    @Test
    fun staleMetadataCannotFetchAReplacedOrRevokedSnapshot() = runTest {
        val f = DashboardFixture { 1_000L }
        f.put("a", 2_000)
        val metadata = f.grants.metadataChanges.first().single()
        assertNull(metadata.snapshotJson)
        assertTrue(f.grants.metadata(metadata).records.isEmpty())
        f.put("a", 2_000, 1)
        assertNull(f.grants.readSnapshot(metadata))
        val replacement = f.grants.metadataChanges.first().single()
        f.grants.revoke("a")
        assertNull(f.grants.readSnapshot(replacement))
    }

    @Test
    fun selectedMemberAndPageDisappearAtExactExpiryWithoutRoomChanges() = runTest {
        val f = DashboardFixture { testScheduler.currentTime }
        f.put("a", 1_250)
        f.put("b", 5_000)
        val request = CareDashboardSelection("a", CareDataType.Weight, 1)
        val state = f.repository.observe(flowOf(request)).stateIn(backgroundScope)
        advanceTimeBy(1_249)
        runCurrent()
        assertEquals("a", state.value.selected!!.grant.id)
        assertEquals(1, state.value.page!!.records.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals("b", state.value.members.single().grant.id)
        assertEquals(CareDashboardSelection(accessLost = true), state.value.selection)
        assertNull(state.value.page)
        assertEquals(listOf("a", "b"), f.payloadReads)
    }

    @Test
    fun expiryDoesNotWaitForAnotherMembersSlowSnapshotRead() = runTest {
        val f = DashboardFixture { testScheduler.currentTime }
        f.put("a", 500)
        val state = f.repository.observe(flowOf(CareDashboardSelection("a"))).stateIn(backgroundScope)
        val pending = CompletableDeferred<Unit>()
        f.beforeRead = { if (it == "b") pending.await() }
        f.put("b", 5_000)
        runCurrent()
        assertEquals(listOf("a", "b"), f.payloadReads)
        assertEquals("a", state.value.selected!!.grant.id)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(state.value.members.isEmpty())
        assertNull(state.value.page)
        pending.complete(Unit)
        runCurrent()
        assertEquals("b", state.value.members.single().grant.id)
        assertNull(state.value.page)
    }

    @Test
    fun revocationAndUnpairInvalidateOpenPagesWithoutWaitingForATick() = runTest {
        val f = DashboardFixture { testScheduler.currentTime }
        f.put("a", 5_000)
        f.put("b", 5_000)
        val selection = MutableStateFlow(CareDashboardSelection("a"))
        val state = f.repository.observe(selection).stateIn(backgroundScope)
        assertEquals(20, state.value.page!!.records.size)
        f.grants.revoke("a")
        runCurrent()
        assertEquals("b", state.value.members.single().grant.id)
        assertNull(state.value.page)
        selection.value = CareDashboardSelection("b")
        runCurrent()
        assertEquals("b", state.value.selected!!.grant.id)
        f.devices.value = emptyList()
        runCurrent()
        assertTrue(state.value.members.isEmpty())
        assertNull(state.value.selected)
        assertNull(state.value.page)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun syncUsesGrantWatermarkThenDeviceContactOnlyForNonemptySnapshots() = runTest {
        val f = DashboardFixture { 1_000L }
        f.upsert(row("snapshot"))
        f.upsert(row("fallback").copy(lastHlc = Hlc.ZERO.packed))
        f.upsert(row("missing").copy(snapshotJson = null))
        f.upsert(row("empty", count = 0))
        f.upsert(row("outside") { copy(from = 10) })
        val state = f.repository.observe(flowOf(CareDashboardSelection("empty", pageIndex = 3))).first()
        val members = state.members.associateBy { it.grant.id }
        assertEquals(500L, members.getValue("snapshot").lastSyncAt)
        assertEquals("Paired phone", members.getValue("snapshot").deviceName)
        assertEquals(900L, members.getValue("fallback").lastSyncAt)
        for (id in listOf("empty", "missing", "outside")) {
            val member = members.getValue(id)
            assertNull(member.lastSyncAt)
            assertEquals(CareFreshness.NotSynced, member.freshness)
        }
        assertEquals(CareRecordPage(emptyList(), 0, 0, 0), state.page)
    }

    @Test
    fun deviceUpdatesDoNotRefreshAnOlderGrantTimestampOrReadSnapshotsAgain() = runTest {
        val f = DashboardFixture { 1_000L }
        f.upsert(row("dated"))
        f.upsert(row("undated").copy(lastHlc = Hlc.ZERO.packed))
        val state = f.repository.observe(flowOf(CareDashboardSelection())).stateIn(backgroundScope)
        f.devices.value = listOf(f.devices.value.single().copy(lastSeenAt = 990, name = "Tablet"))
        runCurrent()
        val members = state.value.members.associateBy { it.grant.id }
        assertEquals(500L, members.getValue("dated").lastSyncAt)
        assertEquals(990L, members.getValue("undated").lastSyncAt)
        assertTrue(members.values.all { it.deviceName == "Tablet" })
        assertEquals(listOf("dated", "undated"), f.payloadReads)
    }

    @Test
    fun pagesFilterBeforeClampingAndRecalculateAfterReplacement() = runTest {
        val f = DashboardFixture { 1_000L }
        f.put("a", 5_000)
        val selection = MutableStateFlow(CareDashboardSelection("a", pageIndex = -1))
        val state = f.repository.observe(selection).stateIn(backgroundScope)
        fun request(type: CareDataType?, index: Int): CareRecordPage {
            selection.value = CareDashboardSelection("a", type, index)
            runCurrent()
            return state.value.page!!
        }
        assertEquals(0, state.value.page!!.pageIndex)
        assertEquals(3, state.value.page!!.pageCount)
        assertEquals((22L downTo 3L).toList(), request(null, 1).records.map { it.timestamp })
        assertEquals(2, request(null, Int.MAX_VALUE).records.size)
        val weights = request(CareDataType.Weight, 0)
        assertEquals(21, weights.totalCount)
        assertTrue(weights.records.all { it.type == CareDataType.Weight })
        assertEquals(2L, request(CareDataType.Weight, 1).records.single().timestamp)
        assertEquals(0, request(CareDataType.Glucose, 1).pageIndex)
        assertNull(state.value.selection.type)
        assertEquals(listOf("a"), f.payloadReads)

        request(CareDataType.Weight, 1)
        f.put("a", 5_000, count = 1)
        runCurrent()
        assertEquals(1, state.value.selected!!.summary.count)
        assertEquals(CareRecordPage(emptyList(), 0, 0, 0), state.value.page)
        f.upsert(row("a").copy(snapshotJson = "["))
        runCurrent()
        assertTrue(state.value.members.isEmpty())
        assertNull(state.value.page)
    }

    @Test
    fun overviewPrioritizesMembersNeedingAttention() = runTest {
        val day = 86_400_000L
        val f = DashboardFixture { 7 * day + 2 }
        f.put("fresh", 20 * day, count = 3)
        f.put("soon", 8 * day, count = 4)
        f.put("stale", 20 * day, count = 1)
        f.put("empty", 20 * day, count = 0)
        val state = f.repository.observe(flowOf(CareDashboardSelection())).first()
        assertEquals(listOf("empty", "stale", "soon", "fresh"), state.members.map { it.grant.id })
        assertFalse(state.members.last().needsAttention)
        assertNull(state.page)
    }
}

private fun row(id: String, expiresAt: Long = 5_000, count: Int = 1, scope: CareGrant.() -> CareGrant = { this }): CareGrantEntity {
    val grant = CareGrant(
        id, "peer", CareRecipientKind.Device, "local", "local", "member-$id", id,
        CareDataType.BloodPressure.bit or CareDataType.Weight.bit, 0, 10_000, 0, expiresAt,
    )
    val records = List(count) { i ->
        val bp = i % 2 == 0
        CareRecord(
            "$id-$i", grant.memberId, if (bp) CareDataType.BloodPressure else CareDataType.Weight, i + 1L,
            if (bp) mapOf("systolic" to "120", "diastolic" to "75") else mapOf("valueKg" to "62"),
        )
    }
    return CareGrantEntity(id, "peer", grant.memberId, Json.encodeToString(grant.scope()), true, true,
        Hlc.of(500, 0, 2).packed, Json.encodeToString(records))
}

/** Exercise the actual consent repository, failing on any clinical or unscoped read. */
internal class DashboardFixture(val now: () -> Long) : CareGrantDao {
    val devices = MutableStateFlow(listOf(SyncDeviceEntity("peer", "Paired phone", ByteArray(32), 900, Hlc.ZERO.packed)))
    val payloadReads = mutableListOf<String>()
    var beforeRead: suspend (String) -> Unit = {}
    private val rows = MutableStateFlow<List<CareGrantEntity>>(emptyList())
    private val clock = HlcClock(1, now)

    suspend fun put(id: String, expiresAt: Long, count: Int = 42) =
        upsert(row(id, expiresAt, count).copy(lastHlc = clock.next().packed))

    override fun observeAll() = flow<List<CareGrantEntity>> { error("Unscoped read") }
    override fun observeMetadata() = rows.map { all -> all.map { it.copy(snapshotJson = null) } }
    override suspend fun getAll() = rows.value
    override suspend fun find(id: String): CareGrantEntity? {
        payloadReads += id
        beforeRead(id)
        return rows.value.find { it.id == id }
    }
    override suspend fun forPeer(peerId: String) = rows.value.filter { it.peerDeviceId == peerId }
    override suspend fun upsert(grant: CareGrantEntity) {
        rows.value = rows.value.filterNot { it.id == grant.id } + grant
    }
    override suspend fun clear() { rows.value = emptyList() }

    private val store = object : CareGrantStore {
        override val grants = this@DashboardFixture
        override suspend fun member(id: String) = error("Clinical read")
        override suspend fun ownerId() = error("Clinical read")
        override suspend fun collect(grant: CareGrant, now: Long) = error("Clinical read")
        override suspend fun peer(id: String) = devices.value.find { it.deviceId == id }
        override suspend fun putPeer(peer: SyncDeviceEntity) { devices.value = listOf(peer) }
        override suspend fun removePeer(id: String) { devices.value = devices.value.filterNot { it.deviceId == id } }
        override suspend fun <T> withTransaction(block: suspend () -> T) = block()
    }
    private val keys = object : PairingKeyStore {
        override fun storeRootKey(key: ByteArray, deviceId: String) = error("Unexpected pairing")
        override fun rootKey(deviceId: String) = error("Unexpected pairing")
        override fun forget(deviceId: String) = error("Unexpected pairing")
        override fun loadOrCreateNodeId() = error("Unexpected pairing")
        override fun loadOrCreateStaticKey() = error("Unexpected pairing")
    }
    val grants = CareGrantRepository(store, "local", clock, keys, now)
    val repository = CareDashboardRepository(grants, devices, now)
}
