package com.silverbp.android.care

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareAction
import com.silverbp.android.sync.care.CareCipher
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareEnvelope
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.care.CareRecord
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.pairing.PairingKeyStore
import com.silverbp.android.sync.transport.NoiseXk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CareGrantRepositoryTest {
    private lateinit var a: SilverBpDatabase
    private lateinit var b: SilverBpDatabase
    private lateinit var sender: CareGrantRepository
    private lateinit var receiver: CareGrantRepository
    private lateinit var senderKeys: Keys
    private lateinit var receiverKeys: Keys
    private var now = 100L

    private class Keys : PairingKeyStore {
        val pair = NoiseXk.generateKeyPair()
        private val peers = mutableMapOf<String, ByteArray>()
        override fun loadOrCreateStaticKey() = pair.privateKey to pair.publicKey
        override fun loadOrCreateNodeId() = 1L
        override fun storeRootKey(key: ByteArray, deviceId: String) { peers[deviceId] = key.copyOf() }
        override fun rootKey(deviceId: String): ByteArray? = peers[deviceId]?.copyOf()
        override fun forget(deviceId: String) { peers.remove(deviceId) }
    }

    @Before fun setup() = runBlocking {
        fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java).build()
        a = database(); b = database()
        val ak = Keys(); val bk = Keys()
        senderKeys = ak; receiverKeys = bk
        ak.storeRootKey(bk.pair.publicKey, "b"); bk.storeRootKey(ak.pair.publicKey, "a")
        a.syncDao().upsertDevice(SyncDeviceEntity("b", "Receiver", bk.pair.publicKey, 0, Hlc.ZERO.packed))
        b.syncDao().upsertDevice(SyncDeviceEntity("a", "Sender", ak.pair.publicKey, 0, Hlc.ZERO.packed))
        sender = CareGrantRepository(a, "a", HlcClock(1, now = { now }), ak) { now }
        receiver = CareGrantRepository(b, "b", HlcClock(2, now = { now }), bk) { now }
        a.memberDao().upsert(member("owner", true))
        a.memberDao().upsert(member("other", false))
        a.bpDao().insert(reading("allowed", "owner", 100))
        a.bpDao().insert(reading("foreign", "other", 100))
        a.bpDao().insert(reading("outside", "owner", 200))
    }

    @After fun close() { a.close(); b.close() }

    private fun member(id: String, owner: Boolean) = MemberEntity(id = id, displayName = id, isOwner = owner,
        birthYear = null, hasDiabetes = false, hasCKD = false, hasASCVD = false, guideline = "taiwan2022",
        colorIndex = 0, sortOrder = 0, createdAt = 0, updatedAt = 0)

    private fun reading(id: String, member: String, timestamp: Long) = BpReadingEntity(id, 120, 80, null,
        timestamp, "left", "sitting", "morning", true, "secret.jpg", 1.0, "manual", "private note", false,
        null, member, 0, 0)

    private suspend fun grant() = sender.create("owner", CareRecipientKind.Device, "b", "b", setOf(CareDataType.BloodPressure), 100, 200, 300)
    private suspend fun deliver() = sender.source("b", receiverKeys.pair.publicKey).recordsSince(Hlc.ZERO, 100).also { records -> records.forEach { receiver.sink("a", senderKeys.pair.publicKey).apply(it) } }
    private suspend fun accept(id: String) {
        deliver()
        receiver.accept(id)
        receiver.source("a", senderKeys.pair.publicKey).recordsSince(Hlc.ZERO, 100).forEach { sender.sink("b", receiverKeys.pair.publicKey).apply(it) }
    }

    @Test fun consentFiltersBothEndsAndNeverMutatesRecipientClinicalTables() = runBlocking {
        assertTrue(sender.source("b", receiverKeys.pair.publicKey).recordsSince(Hlc.ZERO, 100).isEmpty())
        val id = grant()
        val offer = deliver().single()
        val envelope = Json.decodeFromString<CareEnvelope>((offer.payload.getValue(1) as SyncValue.Text).value)
        assertEquals(CareAction.Offer, envelope.action)
        assertNull(envelope.ciphertext)
        assertTrue(receiver.state(b.careGrantDao().find(id)!!).records.isEmpty())
        accept(id)
        val snapshot = deliver().single()
        val received = receiver.state(b.careGrantDao().find(id)!!).records
        assertEquals(listOf("BloodPressure:allowed"), received.map { it.id })
        assertFalse(received.single().values.containsKey("note"))
        assertEquals(0, b.bpDao().count())
        assertEquals(0, b.memberDao().count())
        assertTrue(snapshot.type == SyncEntityType.CARE_SHARE)
        // An identical replay is a no-op; source deletions replace the snapshot.
        receiver.sink("a", senderKeys.pair.publicKey).apply(snapshot)
        a.openHelper.writableDatabase.execSQL("DELETE FROM bp_reading WHERE id = 'allowed'")
        deliver()
        assertTrue(receiver.state(b.careGrantDao().find(id)!!).records.isEmpty())
    }

    @Test fun revokePurgesOfflineCopyAndOldOfferCannotResurrectGrant() = runBlocking {
        val id = grant(); val oldOffer = deliver().single(); accept(id)
        val oldSnapshot = deliver().single()
        sender.revoke(id)
        assertTrue(runCatching { sender.export(id) }.isFailure)
        deliver()
        assertNull(b.careGrantDao().find(id)!!.snapshotJson)
        receiver.sink("a", senderKeys.pair.publicKey).apply(oldOffer)
        receiver.sink("a", senderKeys.pair.publicKey).apply(oldSnapshot)
        assertFalse(receiver.state(b.careGrantDao().find(id)!!).grant.isActive(now))
        assertTrue(runCatching { receiver.accept(id) }.isFailure)
    }

    @Test fun expiryArchiveUnpairAndMissingMembersFailClosed() = runBlocking {
        val id = grant(); accept(id); deliver()
        now = 300
        assertTrue(receiver.state(b.careGrantDao().find(id)!!).records.isEmpty())
        receiver.prune()
        assertNull(b.careGrantDao().find(id)!!.snapshotJson)
        now = 100
        val next = grant(); accept(next)
        a.memberDao().archive("owner", now)
        assertTrue(runCatching { sender.export(next) }.isFailure)
        deliver()
        assertFalse(receiver.state(b.careGrantDao().find(next)!!).grant.isActive(now))
        a.memberDao().unarchive("owner", now)
        val third = grant(); accept(third)
        sender.forgetPeer("b")
        assertTrue(runCatching { sender.export(third) }.isFailure)
        assertTrue(runCatching { sender.create("missing", CareRecipientKind.Device, "b", "b", setOf(CareDataType.Weight), 0, 200, 300) }.isFailure)
        assertTrue(runCatching { sender.create("other", CareRecipientKind.Device, "b", "b", setOf(CareDataType.Diet), 0, 200, 300) }.isFailure)
    }

    @Test fun manualMemberExportRechecksScopeAndRestoreRevokesConsent() = runBlocking {
        val id = sender.create("owner", CareRecipientKind.Member, "other", null, setOf(CareDataType.BloodPressure), 100, 200, 300)
        assertEquals(listOf("BloodPressure:allowed"), sender.export(id).records.map { it.id })
        assertTrue(sender.source("b", receiverKeys.pair.publicKey).recordsSince(Hlc.ZERO, 100).isEmpty())
        sender.revokeAll()
        assertTrue(runCatching { sender.export(id) }.isFailure)
    }

    @Test fun receiverRejectsValidlyEncryptedOutOfScopeDataAndLegacyWrites() = runBlocking {
        val id = grant(); accept(id)
        val snapshot = deliver().single()
        val scope = receiver.state(b.careGrantDao().find(id)!!).grant
        val sequence = HlcClock(10, now = { 1_000L }).next()
        val foreign = CareRecord("foreign", "other", CareDataType.BloodPressure, 100, mapOf("systolic" to "120"))
        val envelope = CareCipher.seal(scope, listOf(foreign), sequence.packed, senderKeys.pair.privateKey, receiverKeys.pair.publicKey)
        val bad = snapshot.copy(hlc = sequence, payload = mapOf(1 to SyncValue.Text(Json.encodeToString(envelope))))
        assertTrue(runCatching { receiver.sink("a", senderKeys.pair.publicKey).apply(bad) }.isFailure)
        assertEquals(listOf("BloodPressure:allowed"), receiver.state(b.careGrantDao().find(id)!!).records.map { it.id })
        assertTrue(runCatching { receiver.sink("a", senderKeys.pair.publicKey).apply(snapshot.copy(type = SyncEntityType.BP_READING)) }.isFailure)
        assertEquals(0, b.bpDao().count())
    }
}
