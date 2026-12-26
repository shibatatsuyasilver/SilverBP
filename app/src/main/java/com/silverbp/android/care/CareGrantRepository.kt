package com.silverbp.android.care

import com.silverbp.android.core.db.CareGrantEntity
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareAction
import com.silverbp.android.sync.care.CareCipher
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareEnvelope
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CarePolicy
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.care.CareRecord
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.pairing.PairingKeyStore
import com.silverbp.android.sync.protocol.ProtocolMessage
import com.silverbp.android.sync.protocol.SyncRecordSink
import com.silverbp.android.sync.protocol.SyncRecordSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.security.MessageDigest

data class CareGrantState(val grant: CareGrant, val incoming: Boolean, val accepted: Boolean, val records: List<CareRecord>)

internal val CareRecord.legacyMedicationDose: Boolean
    get() = type == CareDataType.Medication && "taken" in values && values["snapshot"] != "1"

/** Older peers joined every log to today's dose. Do not retain or display that inference. */
internal fun CareRecord.withoutInferredDose() =
    if (legacyMedicationDose && "dose" in values) copy(values = values - "dose") else this

@Serializable
data class CareExport(val format: String = "SilverBP-care-1", val grant: CareGrant, val records: List<CareRecord>)

class CareGrantRepository internal constructor(
    private val store: CareGrantStore,
    private val localDeviceId: String,
    private val clock: HlcClock,
    private val keys: PairingKeyStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(
        db: SilverBpDatabase,
        localDeviceId: String,
        clock: HlcClock,
        keys: PairingKeyStore,
        now: () -> Long = System::currentTimeMillis,
    ) : this(RoomCareGrantStore(db), localDeviceId, clock, keys, now)

    private val dao = store.grants
    val changes = dao.observeAll()
    internal val metadataChanges = dao.observeMetadata()

    internal fun metadata(row: CareGrantEntity) =
        CareGrantState(decode(row), row.incoming, row.accepted, emptyList())

    private fun activeIncoming(row: CareGrantEntity, grant: CareGrant, at: Long): Boolean =
        row.incoming && row.accepted && row.id == grant.id && row.memberId == grant.memberId &&
            row.peerDeviceId == grant.sourceDeviceId && grant.sourceDeviceId != localDeviceId &&
            grant.peerDeviceId == localDeviceId && grant.isActive(at)

    /** Check consent before fetching the payload, then verify the row still matches the observed revision. */
    internal suspend fun readSnapshot(metadata: CareGrantEntity): CareSnapshot? {
        val grant = decode(metadata)
        if (!activeIncoming(metadata, grant, now())) return null
        grant.validate()
        val row = dao.find(metadata.id) ?: return null
        if (row.copy(snapshotJson = null) != metadata || !grant.isActive(now())) return null
        val records = row.snapshotJson?.let { Json.decodeFromString<List<CareRecord>>(it) }.orEmpty()
        return CareSnapshot.create(grant, records, now())
    }

    fun state(row: CareGrantEntity): CareGrantState {
        val state = metadata(row)
        if (!activeIncoming(row, state.grant, now())) return state
        val payload = row.snapshotJson ?: return state
        val decoded = Json.decodeFromString<List<CareRecord>>(payload)
        return state.copy(records = CarePolicy.filter(state.grant, decoded, now()).map(CareRecord::withoutInferredDose))
    }

    suspend fun create(
        memberId: String,
        recipientKind: CareRecipientKind,
        recipientId: String,
        peerDeviceId: String?,
        types: Set<CareDataType>,
        from: Long,
        until: Long,
        expiresAt: Long,
    ): String = store.withTransaction {
        val member = store.member(memberId)
        require(member != null && !member.archived)
        if (recipientKind == CareRecipientKind.Member) {
            val recipient = store.member(recipientId)
            require(recipient != null && !recipient.archived && recipientId != memberId)
        }
        if (peerDeviceId != null) {
            require(store.peer(peerDeviceId) != null && peerDeviceId != localDeviceId)
            require(dao.forPeer(peerDeviceId).size < MAX_GRANTS_PER_PEER) { "Care grant limit reached" }
        }
        if (store.ownerId() != memberId) require(types.none { it in OWNER_ONLY_TYPES })
        val grant = CareGrant(
            UUID.randomUUID().toString(), localDeviceId, recipientKind, recipientId, peerDeviceId,
            memberId, member.displayName.take(120), types.fold(0L) { mask, type -> mask or type.bit },
            from, until, now(), expiresAt,
        )
        grant.validate()
        dao.upsert(CareGrantEntity(grant.id, peerDeviceId, memberId, Json.encodeToString(grant),
            incoming = false, accepted = peerDeviceId == null, lastHlc = Hlc.ZERO.packed, snapshotJson = null))
        grant.id
    }

    suspend fun accept(id: String) = store.withTransaction {
        val row = requireNotNull(dao.find(id))
        val grant = decode(row)
        require(row.incoming && grant.peerDeviceId == localDeviceId && grant.isActive(now()))
        require(row.peerDeviceId?.let { store.peer(it) } != null)
        dao.upsert(row.copy(accepted = true))
    }

    suspend fun revoke(id: String) = store.withTransaction { dao.find(id)?.let { revokeRow(it) }; Unit }

    internal suspend fun revocationCount(): Int = dao.getAll().count { needsRevocation(it, decode(it)) }

    suspend fun revokeAll(): Int = store.withTransaction {
        dao.getAll().count { revokeRow(it) }
    }

    suspend fun forgetPeer(peerId: String) = store.withTransaction {
        dao.forPeer(peerId).forEach { revokeRow(it) }
        store.removePeer(peerId)
    }

    /** A device id cannot transfer consent to a replacement cryptographic identity. */
    suspend fun rememberPeer(peerId: String, publicKey: ByteArray) = store.withTransaction {
        require(peerId != localDeviceId && publicKey.size == 32)
        require(keys.rootKey(peerId)?.let { MessageDigest.isEqual(it, publicKey) } == true)
        val previous = store.peer(peerId)
        require(previous == null || MessageDigest.isEqual(previous.pubKey, publicKey)) {
            "Forget the previous peer before replacing its identity"
        }
        if (previous == null) dao.forPeer(peerId).forEach { revokeRow(it) }
        store.putPeer(SyncDeviceEntity(peerId, previous?.name ?: peerId, publicKey.copyOf(), now(),
            previous?.lastHlcSeen ?: Hlc.ZERO.packed))
    }

    private fun needsRevocation(row: CareGrantEntity, grant: CareGrant): Boolean =
        grant.revokedAt == null || row.accepted || row.snapshotJson != null

    private suspend fun revokeRow(row: CareGrantEntity): Boolean {
        val grant = decode(row)
        if (!needsRevocation(row, grant)) return false
        val revoked = if (grant.revokedAt == null) grant.copy(revision = grant.revision + 1,
            revokedAt = maxOf(now(), grant.createdAt)) else grant
        dao.upsert(row.copy(scopeJson = Json.encodeToString(revoked), accepted = false, snapshotJson = null))
        return true
    }

    /** Called by the UI timer and every transfer. Retain tombstones to reject offline replay. */
    suspend fun prune() = store.withTransaction {
        for (row in dao.getAll()) {
            val grant = decode(row)
            val unavailable = if (row.incoming) false else !sourceExists(grant)
            val unpaired = row.peerDeviceId != null && store.peer(row.peerDeviceId) == null
            val changedIdentity = if (row.incoming) grant.peerDeviceId != localDeviceId else grant.sourceDeviceId != localDeviceId
            if (!grant.isActive(now()) || unavailable || unpaired || changedIdentity) revokeRow(row)
        }
    }

    private suspend fun sourceExists(grant: CareGrant): Boolean {
        val member = store.member(grant.memberId)
        if (member == null || member.archived) return false
        if (OWNER_ONLY_TYPES.any(grant::includes) && store.ownerId() != grant.memberId) return false
        if (grant.recipientKind == CareRecipientKind.Member) {
            val recipient = store.member(grant.recipientId)
            if (recipient == null || recipient.archived) return false
        }
        return true
    }

    /** Recipient-scoped backup/export. Consent is re-read, never accepted from a stale UI object. */
    suspend fun export(id: String): CareExport = store.withTransaction {
        val row = requireNotNull(dao.find(id))
        val grant = decode(row)
        require(!row.incoming && grant.sourceDeviceId == localDeviceId && grant.isActive(now()) && sourceExists(grant))
        if (row.peerDeviceId != null) require(store.peer(row.peerDeviceId) != null && row.accepted)
        val records = CarePolicy.filter(grant, store.collect(grant, now()), now())
        require(grant.isActive(now()))
        CareExport(grant = grant, records = records)
    }

    fun source(peerId: String, authenticatedPublicKey: ByteArray): SyncRecordSource {
        val pinnedKey = authenticatedPublicKey.copyOf()
        suspend fun collect(limit: Int, supportsHistory: Boolean): List<SyncRecord> {
            prune()
            return store.withTransaction {
                val peer = authenticatedPeer(peerId, pinnedKey)
                val rows = dao.forPeer(peerId)
                // Atomic snapshots are never truncated or selected by the legacy clinical watermark.
                // Every active grant is resent so historical data is delivered after a new consent.
                require(rows.size <= limit)
                var transferBytes = 0L
                rows.mapNotNull { row ->
                    val grant = decode(row)
                    val sequence = clock.next()
                    val envelope = when {
                        grant.revokedAt != null -> CareEnvelope(CareAction.Revoke, grant)
                        row.incoming && row.accepted -> CareEnvelope(CareAction.Accept, grant)
                        row.incoming -> null
                        !row.accepted -> CareEnvelope(CareAction.Offer, grant)
                        else -> {
                            val records = CarePolicy.filter(grant, store.collect(grant, now()), now(), supportsHistory)
                            CareCipher.seal(grant, records, sequence.packed, keys.loadOrCreateStaticKey().first, peer.pubKey)
                        }
                    } ?: return@mapNotNull null
                    val encoded = Json.encodeToString(envelope)
                    require(encoded.length <= MAX_ENVELOPE_CHARS) { "Care snapshot exceeds transfer limit" }
                    transferBytes += encoded.toByteArray(Charsets.UTF_8).size
                    require(transferBytes <= CarePolicy.MAX_TRANSFER_BYTES) { "Care transfer exceeds limit" }
                    SyncRecord(SyncEntityType.CARE_SHARE, grant.id, sequence, null, mapOf(1 to SyncValue.Text(encoded)))
                }
            }
        }
        return object : SyncRecordSource {
            override suspend fun recordsSince(peerLastHlcSeen: Hlc, limit: Int) = collect(limit, false)
            override suspend fun recordsForPeer(peer: ProtocolMessage.Hello, limit: Int) =
                collect(limit, peer.supportsPrescriptionHistory)
        }
    }

    fun sink(peerId: String, authenticatedPublicKey: ByteArray): SyncRecordSink {
        val pinnedKey = authenticatedPublicKey.copyOf()
        return SyncRecordSink { record ->
            // Legacy peers cannot write to clinical tables through care sharing.
            require(record.type == SyncEntityType.CARE_SHARE && !record.isTombstone)
            clock.validateRemote(record.hlc)
            val encoded = (record.payload[1] as? SyncValue.Text)?.value ?: error("Missing care envelope")
            require(encoded.length <= MAX_ENVELOPE_CHARS)
            val message = Json.decodeFromString<CareEnvelope>(encoded)
            val grant = message.grant
            grant.validate()
            require(record.pk == grant.id)
            store.withTransaction {
                val peer = authenticatedPeer(peerId, pinnedKey)
                val existing = dao.find(grant.id)
                if (existing == null) require(dao.forPeer(peerId).size < MAX_GRANTS_PER_PEER) {
                    "Care grant limit reached"
                }
                if (existing != null) {
                    require(existing.peerDeviceId == peerId)
                    if (record.hlc <= Hlc(existing.lastHlc)) return@withTransaction
                    val old = decode(existing)
                    require(sameScope(old, grant))
                    if (old.revokedAt != null) return@withTransaction
                    require(grant.revision >= old.revision)
                }
                when (message.action) {
                    CareAction.Offer -> {
                        require(grant.sourceDeviceId == peerId && grant.peerDeviceId == localDeviceId)
                        require(grant.revokedAt == null && grant.revision == 1L)
                        if (!grant.isActive(now())) return@withTransaction
                        if (existing == null) dao.upsert(CareGrantEntity(grant.id, peerId, grant.memberId,
                            Json.encodeToString(grant), true, false, record.hlc.packed, null))
                    }
                    CareAction.Accept -> {
                        val row = requireNotNull(existing)
                        require(!row.incoming && grant.sourceDeviceId == localDeviceId && grant.peerDeviceId == peerId)
                        require(grant == decode(row) && grant.isActive(now()) && sourceExists(grant))
                        dao.upsert(row.copy(accepted = true, lastHlc = record.hlc.packed))
                    }
                    CareAction.Revoke -> {
                        require(grant.revokedAt != null && grant.revision > 1)
                        require((grant.sourceDeviceId == peerId && grant.peerDeviceId == localDeviceId) ||
                            (grant.sourceDeviceId == localDeviceId && grant.peerDeviceId == peerId))
                        require(existing != null || grant.sourceDeviceId == peerId)
                        // Persist revocation even if its offer was never received.
                        val row = existing ?: CareGrantEntity(grant.id, peerId, grant.memberId,
                            Json.encodeToString(grant), true, false, Hlc.ZERO.packed, null)
                        dao.upsert(row.copy(scopeJson = Json.encodeToString(grant), accepted = false,
                            lastHlc = record.hlc.packed, snapshotJson = null))
                    }
                    CareAction.Snapshot -> {
                        val row = requireNotNull(existing)
                        require(row.incoming && row.accepted && grant.sourceDeviceId == peerId && grant.peerDeviceId == localDeviceId)
                        require(grant == decode(row) && grant.isActive(now()))
                        val records = CareCipher.open(message, record.hlc.packed, keys.loadOrCreateStaticKey().first, peer.pubKey)
                        val allowed = CarePolicy.filter(grant, records, now())
                        require(records == allowed) { "Out-of-scope care snapshot" }
                        // Replacement propagates source deletions without ambiguous, member-less tombstones.
                        dao.upsert(row.copy(lastHlc = record.hlc.packed,
                            snapshotJson = Json.encodeToString(allowed.map(CareRecord::withoutInferredDose))))
                    }
                }
            }
        }
    }

    private suspend fun authenticatedPeer(peerId: String, publicKey: ByteArray): SyncDeviceEntity {
        val peer = requireNotNull(store.peer(peerId))
        require(publicKey.size == 32 && MessageDigest.isEqual(peer.pubKey, publicKey))
        require(keys.rootKey(peerId)?.let { MessageDigest.isEqual(it, publicKey) } == true)
        return peer
    }

    private fun decode(row: CareGrantEntity): CareGrant = Json.decodeFromString(row.scopeJson)

    private fun sameScope(a: CareGrant, b: CareGrant): Boolean =
        a.copy(revision = 1, revokedAt = null) == b.copy(revision = 1, revokedAt = null)

    companion object {
        val OWNER_ONLY_TYPES = setOf(CareDataType.Diet, CareDataType.Exercise, CareDataType.Sleep)
        private const val MAX_ENVELOPE_CHARS = 4_000_000
        internal const val MAX_GRANTS_PER_PEER = 256
    }
}
