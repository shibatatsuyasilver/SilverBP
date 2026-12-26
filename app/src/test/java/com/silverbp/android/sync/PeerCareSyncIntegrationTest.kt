package com.silverbp.android.sync

import com.silverbp.android.care.CareDashboardRepository
import com.silverbp.android.care.CareDashboardSelection
import com.silverbp.android.care.CareFreshness
import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.care.CareGrantStore
import com.silverbp.android.core.db.CareGrantDao
import com.silverbp.android.core.db.CareGrantEntity
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareAction
import com.silverbp.android.sync.care.CareCipher
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareEnvelope
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.care.CareRecord
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.pairing.PairingKeyStore
import com.silverbp.android.sync.pairing.PairingService
import com.silverbp.android.sync.pairing.QrPairingPayload
import com.silverbp.android.sync.protocol.ProtocolCodec
import com.silverbp.android.sync.protocol.ProtocolMessage
import com.silverbp.android.sync.protocol.SyncRecordSink
import com.silverbp.android.sync.protocol.SyncRecordSource
import com.silverbp.android.sync.transport.FrameChannel
import com.silverbp.android.sync.transport.MemoryPipe
import com.silverbp.android.sync.transport.NoiseXk
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

/** Real pairing, consent adapters and Noise sessions; only storage and LAN I/O are in memory. */
class PeerCareSyncIntegrationTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun openDashboardTracksTheFirstSnapshotAndRemoteRevocation() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        val recipient = peers.b
        val dashboard = CareDashboardRepository(recipient.grants, flowOf(recipient.store.peers.values.toList())) {
            recipient.now
        }
        val state = dashboard.observe(flowOf(CareDashboardSelection(peers.a.grantId))).stateIn(backgroundScope)
        assertEquals(CareFreshness.NotSynced, state.value.selected!!.freshness)
        assertNull(state.value.selected!!.lastSyncAt)

        peers.round()
        runCurrent()
        assertEquals(peers.a.allowed().sortedByDescending { it.timestamp }, state.value.page!!.records)
        assertEquals(2, state.value.selected!!.summary.bloodPressure!!.count)

        peers.a.grants.revoke(peers.a.grantId)
        peers.round()
        runCurrent()
        assertTrue(state.value.members.isEmpty())
        assertNull(state.value.selection.grantId)
        assertNull(state.value.page)
        assertEquals(recipient.originalRows, recipient.store.records)
    }

    @Test
    fun prescriptionChangesStayInsideConsentedSnapshotsAndRespectLegacyPeers() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        val sender = peers.a
        val revision = sender.record("revision", CareDataType.Medication, 1_500).copy(
            values = mapOf("name" to "Example", "changeType" to "PAUSE", "reason" to "private"),
        )
        sender.store.records += revision
        sender.store.records += revision.copy(id = "other", memberId = "other-member")
        sender.store.records += revision.copy(id = "past", timestamp = 999)
        peers.round()
        assertEquals(sender.allowed() + revision.copy(values = revision.values - "reason"),
            peers.b.snapshot(sender.grantId))
        assertTrue(sender.sent.all { it.type == SyncEntityType.CARE_SHARE })
        // A source invoked without a negotiated HELLO must send the old field set.
        val oldLog = sender.record("legacy", CareDataType.Medication, 1_500).copy(
            values = mapOf("name" to "Example", "dose" to "unverified", "taken" to "1"),
        )
        sender.store.records += oldLog
        peers.round(sourceA = SyncRecordSource { hlc, limit -> sender.source.recordsSince(hlc, limit) })
        assertEquals(sender.allowed() + oldLog.copy(values = oldLog.values - "dose"),
            peers.b.snapshot(sender.grantId))
    }

    @Test
    fun pairingThenBidirectionalSyncRequiresConsentAndFiltersTypePeriodAndMember() = runTest {
        val peers = Peers()
        peers.pair()
        // Pairing authenticates a peer; it does not authorize any clinical data.
        peers.each { assertTrue(it.sent.isEmpty()); assertTrue(it.received.isEmpty()) }

        peers.offerAndAccept()
        peers.round()
        peers.each { peer ->
            val other = peers.other(peer)
            assertEquals(other.allowed(), peer.snapshot(other.grantId))
            assertEquals(peer.sent, other.received)
            assertTrue(peer.sent.all { it.type == SyncEntityType.CARE_SHARE })
            val snapshot = peer.sent.single { envelope(it).action == CareAction.Snapshot }
            val message = envelope(snapshot)
            assertNotNull(message.ciphertext)
            assertNotNull(message.nonce)
            // Inspect what LEFT the sender, not just the receiver's filtered view.
            assertEquals(peer.allowed(), CareCipher.open(
                message, snapshot.hlc.packed, other.keys.pair.privateKey, peer.keys.pair.publicKey,
            ))
            assertTrue(peer.watermark > Hlc.ZERO)
            val plainRecords = ProtocolCodec.encode(ProtocolMessage.Records(peer.sent))
            assertTrue(peer.frames.isNotEmpty())
            assertFalse(peer.frames.any { it.contentEquals(plainRecords) })
            assertFalse(peer.frames.any { it.toString(Charsets.ISO_8859_1).contains("BloodPressure:${peer.id}-from") })
            assertEquals(peer.originalRows, peer.store.records) // No write-back to clinical storage.
        }
        // A later round uses persisted peer keys and watermarks, with no QR/SAS ceremony.
        val previousWatermark = peers.b.watermark
        peers.round()
        assertTrue(peers.b.watermark > previousWatermark)
        assertEquals(peers.a.allowed(), peers.b.snapshot(peers.a.grantId))
    }

    @Test
    fun eitherPeerCanRevokeAndSubsequentRoundsNeverSendThatGrantsClinicalData() = runTest {
        for (revokeAtSource in listOf(true, false)) {
            val peers = Peers()
            peers.pair()
            peers.offerAndAccept()
            peers.round()
            val oldSnapshot = peers.a.sent.single { envelope(it).action == CareAction.Snapshot }
            val revoker = if (revokeAtSource) peers.a else peers.b
            revoker.grants.revoke(peers.a.grantId)
            // New, otherwise eligible data must not bypass a revoked grant.
            peers.a.store.records += peers.a.record("after-revoke", CareDataType.BloodPressure, 1_600)
            peers.round()
            assertEquals(CareAction.Revoke, envelope(revoker.sent.single { it.pk == peers.a.grantId }).action)
            assertNull(peers.b.store.grants.find(peers.a.grantId)!!.snapshotJson)
            // With recipient-side revocation the source learns of it during the first round.
            // Every subsequent round must emit only a tombstone, never a clinical snapshot.
            repeat(2) {
                peers.round()
                assertEquals(CareAction.Revoke, envelope(peers.a.sent.single { it.pk == peers.a.grantId }).action)
                assertTrue(peers.b.snapshot(peers.a.grantId).isEmpty())
                assertFalse(peers.a.grants.state(peers.a.store.grants.find(peers.a.grantId)!!).accepted)
            }
            // Deliver an old snapshot over a NEW authenticated Noise session, not straight to the sink.
            peers.round(sourceA = SyncRecordSource { _, _ -> listOf(oldSnapshot) })
            assertTrue(peers.b.snapshot(peers.a.grantId).isEmpty())
            assertNull(peers.b.store.grants.find(peers.a.grantId)!!.snapshotJson)
            // Revoking A -> B does not revoke the independent B -> A grant.
            assertEquals(peers.b.allowed(), peers.a.snapshot(peers.b.grantId))
        }
    }

    @Test
    fun expiredConsentSendsRevocationInsteadOfSnapshot() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        peers.round()
        peers.each { it.now = 3_000 }
        peers.round()
        peers.each { peer ->
            assertTrue(peer.sent.isNotEmpty())
            assertTrue(peer.sent.all { envelope(it).action == CareAction.Revoke })
            assertTrue(peer.snapshot(peers.other(peer).grantId).isEmpty())
        }
    }

    @Test
    fun replacingPeerIdentityCannotInheritConsentOrUseAnOldSession() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        peers.round()
        val originalKey = peers.b.keys.pair.publicKey
        val staleSource = LanSyncAdapters.buildSource("b", originalKey, peers.a.grants)
        val staleSink = LanSyncAdapters.buildSink("b", originalKey, peers.a.grants)
        val acceptance = peers.b.sent.first { envelope(it).action == CareAction.Accept }
        val replacement = NoiseXk.generateKeyPair().publicKey
        peers.a.keys.storeRootKey(replacement, "b")
        assertTrue(runCatching { peers.a.grants.rememberPeer("b", replacement) }.isFailure)
        assertArrayEquals(originalKey, peers.a.store.peers.getValue("b").pubKey)
        // A changed trust entry invalidates both directions of a session already in progress.
        assertTrue(runCatching { staleSource.recordsSince(Hlc.ZERO, 100) }.isFailure)
        assertTrue(runCatching { staleSink.apply(acceptance) }.isFailure)
        // Also reject a DB-key change even if the key store still contains the old key.
        peers.a.keys.storeRootKey(originalKey, "b")
        val oldPeer = peers.a.store.peers.getValue("b")
        peers.a.store.peers["b"] = oldPeer.copy(pubKey = replacement)
        assertTrue(runCatching { staleSource.recordsSince(Hlc.ZERO, 100) }.isFailure)
        assertTrue(runCatching { staleSink.apply(acceptance) }.isFailure)
    }

    @Test
    fun forgetAndPairAgainRetainsRevocationsAndRequiresFreshConsent() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        peers.round()
        peers.a.grants.forgetPeer("b")
        peers.a.keys.forget("b")
        assertNull(peers.a.store.peers["b"])
        assertTrue(runCatching { peers.a.source.recordsSince(Hlc.ZERO, 100) }.isFailure)
        peers.a.keys.storeRootKey(peers.b.keys.pair.publicKey, "b")
        peers.a.grants.rememberPeer("b", peers.b.keys.pair.publicKey)
        val outgoing = peers.a.source.recordsSince(Hlc.ZERO, 100)
        assertTrue(outgoing.isNotEmpty())
        assertTrue(outgoing.all { envelope(it).action == CareAction.Revoke })
        assertTrue(runCatching { peers.a.grants.export(peers.a.grantId) }.isFailure)
    }

    @Test
    fun authenticatedPeerCannotFillDatabaseWithUnlimitedUnacceptedOffers() = runTest {
        val peers = Peers()
        peers.pair()
        val id = peers.a.grants.create(peers.a.memberId, CareRecipientKind.Device, "b", "b",
            setOf(CareDataType.BloodPressure), 1_000, 2_000, 3_000)
        val offer = peers.a.source.recordsSince(Hlc.ZERO, 100).single { it.pk == id }
        val original = envelope(offer)
        val sink = peers.b.sink
        suspend fun send(index: Int) {
            val grant = original.grant.copy(id = "offered-$index")
            sink.apply(offer.copy(pk = grant.id, hlc = peers.a.coordinator.clock.next(), payload = mapOf(
                1 to SyncValue.Text(Json.encodeToString(original.copy(grant = grant))),
            )))
        }
        repeat(CareGrantRepository.MAX_GRANTS_PER_PEER) { send(it) }
        assertTrue(runCatching { send(CareGrantRepository.MAX_GRANTS_PER_PEER) }.isFailure)
        assertEquals(CareGrantRepository.MAX_GRANTS_PER_PEER, peers.b.store.grants.rows.size)
        assertTrue(peers.b.store.grants.rows.values.all { !it.accepted && it.snapshotJson == null })
    }

    @Test
    fun exportIndependentlyEnforcesConsentProjection() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        assertEquals(peers.a.allowed(), peers.a.grants.export(peers.a.grantId).records)
        peers.a.grants.revoke(peers.a.grantId)
        assertTrue(runCatching { peers.a.grants.export(peers.a.grantId) }.isFailure)
    }

    @Test
    fun oversizedIncomingCareRoundIsRejectedBeforeAnyGrantOrWatermarkIsWritten() = runTest {
        val peers = Peers()
        peers.pair()
        val id = peers.a.grants.create(peers.a.memberId, CareRecipientKind.Device, "b", "b",
            setOf(CareDataType.BloodPressure), 1_000, 2_000, 3_000)
        val offer = peers.a.source.recordsSince(Hlc.ZERO, 100).single { it.pk == id }
        val original = envelope(offer)
        // Each envelope fits the per-record bound; their UTF-8 bytes exceed
        // the whole-round bound, including when character count stays below it.
        val oversized = (0..1).map { index ->
            val grant = original.grant.copy(id = "round-$index")
            offer.copy(pk = grant.id, hlc = peers.a.coordinator.clock.next(), payload = mapOf(
                1 to SyncValue.Text(Json.encodeToString(original.copy(grant = grant,
                    ciphertext = "藥".repeat(700_000)))),
            ))
        }
        val before = peers.b.watermark
        val failure = runCatching { peers.round(SyncRecordSource { _, _ -> oversized }) }.exceptionOrNull()
        assertEquals("Care transfer exceeds limit", failure?.message)
        assertTrue(peers.b.store.grants.rows.isEmpty())
        assertEquals(before, peers.b.watermark)
    }

    @Test
    fun validPeerCannotWidenScopeSpoofSourceOrWriteClinicalRows() = runTest {
        val peers = Peers()
        peers.pair()
        peers.offerAndAccept()
        peers.round()
        val snapshot = peers.a.sent.single { envelope(it).action == CareAction.Snapshot }
        val grant = envelope(snapshot).grant
        suspend fun assertRejected(message: CareEnvelope) {
            val record = snapshot.copy(hlc = peers.a.coordinator.clock.next(), payload = mapOf(
                1 to SyncValue.Text(Json.encodeToString(message)),
            ))
            assertTrue(runCatching { peers.b.sink.apply(record) }.isFailure)
        }
        assertRejected(CareEnvelope(CareAction.Offer, grant.copy(sourceDeviceId = "third-device")))
        assertRejected(CareEnvelope(CareAction.Offer, grant.copy(memberId = peers.b.memberId)))
        assertRejected(CareEnvelope(CareAction.Offer, grant.copy(dataTypes = CareGrant.ALL_TYPES)))
        val sequence = peers.a.coordinator.clock.next()
        val wrongMember = peers.a.allowed().map { it.copy(memberId = peers.b.memberId) }
        val encrypted = CareCipher.seal(grant, wrongMember, sequence.packed,
            peers.a.keys.pair.privateKey, peers.b.keys.pair.publicKey)
        assertTrue(runCatching { peers.b.sink.apply(snapshot.copy(hlc = sequence,
            payload = mapOf(1 to SyncValue.Text(Json.encodeToString(encrypted))))) }.isFailure)
        assertTrue(runCatching { peers.b.sink.apply(snapshot.copy(type = SyncEntityType.BP_READING)) }.isFailure)
        for (type in SyncEntityType.entries.filter { it.tableName.startsWith("training_") }) {
            assertTrue(runCatching { peers.b.sink.apply(snapshot.copy(type = type)) }.isFailure)
        }
        assertEquals(peers.a.allowed(), peers.b.snapshot(grant.id))
        assertEquals(peers.b.originalRows, peers.b.store.records)
    }

    private class Peers {
        val a = Peer("a", "b", 1)
        val b = Peer("b", "a", 2)
        fun other(peer: Peer) = if (peer === a) b else a
        suspend fun each(block: suspend (Peer) -> Unit) { block(a); block(b) }

        suspend fun pair() = pipes { ca, cb ->
            val pa = PairingService(a.keys)
            val pb = PairingService(b.keys)
            val qr = QrPairingPayload(publicKey = b.keys.pair.publicKey, bonjourServiceName = b.id, deviceId = b.id)
            coroutineScope {
                val ja = async { pa.runHandshakeAsJoiner(ca, a.id, qr) }
                val jb = async { pb.runHandshakeAsQrShower(cb) }
                val oa = ja.await()
                val ob = jb.await()
                assertEquals(oa.sas, ob.sas)
                assertArrayEquals(oa.handshakeHash, ob.handshakeHash)
                assertEquals(b.id, oa.peerDeviceId)
                assertEquals(a.id, ob.peerDeviceId)
                assertNull(a.keys.rootKey(b.id))
                assertNull(b.keys.rootKey(a.id))
                pa.confirmAndPersist(oa)
                pb.confirmAndPersist(ob)
                assertArrayEquals(b.keys.pair.publicKey, a.keys.rootKey(b.id))
                assertArrayEquals(a.keys.pair.publicKey, b.keys.rootKey(a.id))
                a.grants.rememberPeer(b.id, oa.peerStaticPub)
                b.grants.rememberPeer(a.id, ob.peerStaticPub)
            }
            coroutineScope {
                val ja = async {
                    pa.runInitialSyncRound(a.id, a.coordinator.clock, a.source, a.sink, { a.watermark }, { a.watermark = it })
                }
                val jb = async {
                    pb.runInitialSyncRound(b.id, b.coordinator.clock, b.source, b.sink, { b.watermark }, { b.watermark = it })
                }
                ja.await(); jb.await()
            }
        }

        suspend fun offerAndAccept() {
            for (peer in listOf(a, b)) {
                peer.grantId = peer.grants.create(
                    peer.memberId, CareRecipientKind.Device, peer.peerId, peer.peerId,
                    setOf(CareDataType.BloodPressure, CareDataType.Medication), 1_000, 2_000, 3_000,
                )
            }
            // An unaccepted offer may repeat, but must never carry a snapshot.
            repeat(2) {
                round()
                each { peer ->
                    val offer = envelope(peer.sent.single())
                    assertEquals(CareAction.Offer, offer.action)
                    assertNull(offer.ciphertext)
                    assertTrue(peer.snapshot(other(peer).grantId).isEmpty())
                }
            }
            a.grants.accept(b.grantId)
            b.grants.accept(a.grantId)
            round() // Exchange explicit recipient acceptance before sending data.
            each { peer -> assertTrue(peer.grants.state(peer.store.grants.rows.getValue(peer.grantId)).accepted) }
        }

        suspend fun round(sourceA: SyncRecordSource = a.source) = pipes { ca, cb ->
            coroutineScope {
                val ja = async { a.sync(ca, sourceA) }
                val jb = async { b.sync(cb, b.source) }
                ja.await(); jb.await()
            }
        }

        private suspend fun pipes(block: suspend (FrameChannel, FrameChannel) -> Unit) {
            each { it.sent.clear(); it.received.clear(); it.frames.clear() }
            val (ca, cb) = MemoryPipe.create()
            try {
                block(RecordingChannel(ca, a.frames), RecordingChannel(cb, b.frames))
            } finally {
                ca.close(); cb.close()
            }
        }
    }

    private class Peer(val id: String, val peerId: String, nodeId: Long) {
        val memberId = "$id-owner"
        val keys = Keys(nodeId)
        val coordinator = SyncCoordinator(id, keys)
        var now = 1_500L
        var watermark = Hlc.ZERO
        var grantId = ""
        val originalRows = listOf(
            record("from", CareDataType.BloodPressure, 1_000),
            record("last", CareDataType.BloodPressure, 1_999),
            record("medication", CareDataType.Medication, 1_500),
            record("before", CareDataType.BloodPressure, 999),
            record("until", CareDataType.BloodPressure, 2_000),
            record("after", CareDataType.BloodPressure, 2_001),
            record("other-member", CareDataType.BloodPressure, 1_500, "$id-other"),
            record("glucose", CareDataType.Glucose, 1_500),
            record("weight", CareDataType.Weight, 1_500),
        )
        val store = MemoryStore(memberId, originalRows)
        val grants = CareGrantRepository(store, id, coordinator.clock, keys) { now }
        val sent = mutableListOf<SyncRecord>()
        val received = mutableListOf<SyncRecord>()
        val frames = mutableListOf<ByteArray>()
        // Keep adapters alive across accept/revoke: stale adapter instances must re-read consent.
        private val careSource by lazy { LanSyncAdapters.buildSource(peerId, store.peers.getValue(peerId).pubKey, grants) }
        private val careSink by lazy { LanSyncAdapters.buildSink(peerId, store.peers.getValue(peerId).pubKey, grants) }
        val source = object : SyncRecordSource {
            override suspend fun recordsSince(peerLastHlcSeen: Hlc, limit: Int) =
                careSource.recordsSince(peerLastHlcSeen, limit).also { sent.addAll(it) }
            override suspend fun recordsForPeer(peer: ProtocolMessage.Hello, limit: Int) =
                careSource.recordsForPeer(peer, limit).also { sent.addAll(it) }
        }
        val sink = SyncRecordSink { record -> received += record; careSink.apply(record) }

        suspend fun sync(channel: FrameChannel, source: SyncRecordSource) = PeerSyncRunner.syncOverChannel(
            id, store.peers.getValue(peerId), coordinator, channel, source, sink,
            { watermark }, { watermark = it },
        )

        suspend fun snapshot(id: String) = grants.state(requireNotNull(store.grants.find(id))).records

        fun record(suffix: String, type: CareDataType, time: Long, member: String = memberId) = CareRecord(
            "${type.name}:$id-$suffix", member, type, time,
            when (type) {
                CareDataType.BloodPressure -> mapOf("systolic" to "123", "diastolic" to "76", "note" to "PRIVATE-$id")
                CareDataType.Medication -> mapOf("name" to "Sample medicine", "dose" to "Sample dose", "photo" to "PRIVATE-$id.jpg")
                else -> mapOf("value" to "PRIVATE-$id")
            },
        )

        fun allowed() = listOf(
            record("from", CareDataType.BloodPressure, 1_000).copy(values = mapOf("systolic" to "123", "diastolic" to "76")),
            record("last", CareDataType.BloodPressure, 1_999).copy(values = mapOf("systolic" to "123", "diastolic" to "76")),
            record("medication", CareDataType.Medication, 1_500).copy(values = mapOf("name" to "Sample medicine", "dose" to "Sample dose")),
        )
    }

    /** Deliberately returns ALL candidate rows; filtering must come from production CarePolicy. */
    private class MemoryStore(private val memberId: String, initial: List<CareRecord>) : CareGrantStore {
        override val grants = MemoryGrants()
        val peers = mutableMapOf<String, SyncDeviceEntity>()
        val records = initial.toMutableList()
        override suspend fun member(id: String) = if (id == memberId) MemberEntity(
            id = id, displayName = "Sample member", isOwner = true, birthYear = null,
            hasDiabetes = false, hasCKD = false, hasASCVD = false, guideline = "taiwan2022",
            colorIndex = 0, sortOrder = 0, createdAt = 0, updatedAt = 0,
        ) else null
        override suspend fun ownerId() = memberId
        override suspend fun peer(id: String) = peers[id]
        override suspend fun putPeer(peer: SyncDeviceEntity) { peers[peer.deviceId] = peer }
        override suspend fun removePeer(id: String) { peers.remove(id) }
        override suspend fun collect(grant: CareGrant, now: Long) = records.toList()
        // runTest confines both peers to one scheduler; these fake operations never suspend.
        override suspend fun <T> withTransaction(block: suspend () -> T): T = block()
    }

    private class MemoryGrants : CareGrantDao {
        val rows = sortedMapOf<String, CareGrantEntity>()
        private val changes = MutableStateFlow<List<CareGrantEntity>>(emptyList())
        override fun observeAll() = changes
        override fun observeMetadata() = changes.map { rows -> rows.map { it.copy(snapshotJson = null) } }
        override suspend fun getAll() = rows.values.toList()
        override suspend fun find(id: String) = rows[id]
        override suspend fun forPeer(peerId: String) = rows.values.filter { it.peerDeviceId == peerId }
        override suspend fun upsert(grant: CareGrantEntity) { rows[grant.id] = grant; changes.value = getAll() }
        override suspend fun clear() { rows.clear(); changes.value = emptyList() }
    }

    private class Keys(private val nodeId: Long) : PairingKeyStore {
        val pair = NoiseXk.generateKeyPair()
        private val peers = mutableMapOf<String, ByteArray>()
        override fun loadOrCreateStaticKey() = pair.privateKey to pair.publicKey
        override fun loadOrCreateNodeId() = nodeId
        override fun storeRootKey(key: ByteArray, deviceId: String) { peers[deviceId] = key.copyOf() }
        override fun rootKey(deviceId: String) = peers[deviceId]?.copyOf()
        override fun forget(deviceId: String) { peers.remove(deviceId) }
    }

    private class RecordingChannel(private val delegate: FrameChannel, private val frames: MutableList<ByteArray>) : FrameChannel {
        override suspend fun send(frame: ByteArray) { frames += frame.copyOf(); delegate.send(frame) }
        override suspend fun receive() = delegate.receive()
        override suspend fun close() = delegate.close()
    }

    companion object {
        private fun envelope(record: SyncRecord): CareEnvelope =
            Json.decodeFromString((record.payload.getValue(1) as SyncValue.Text).value)
    }
}
