package com.silverbp.android.sync

import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.mapping.SyncRecordMapper

/** Missing parents are retried unless the parent was deliberately erased, including its children. */
internal suspend fun MedicationDao.parentForSync(id: String, syncDao: SyncDao): MedicationEntity? {
    findById(id)?.let { return it }
    if (syncDao.tombstoneFor(SyncEntityType.MEDICATION.tableName, id)?.permanentDelete == true) return null
    throw OrphanRecordException("Missing medication")
}

// A v23 medication tombstone has an empty payload. Do not infer erasure from a delete date.
private const val PERMANENT_DELETE = 9
internal val SyncRecord.erasesMedication: Boolean
    get() = type == SyncEntityType.MEDICATION && isTombstone && payload[PERMANENT_DELETE] == SyncValue.Bool(true)

internal fun TombstoneEntity.toSyncRecord(): SyncRecord? {
    val type = SyncEntityType.entries.firstOrNull { it.tableName == entityType } ?: return null
    val flags = if (type == SyncEntityType.MEDICATION && permanentDelete) {
        mapOf(PERMANENT_DELETE to SyncValue.Bool(true))
    } else emptyMap()
    return SyncRecord(type, pk, Hlc(hlc), deletedAt, flags)
}

/** Every edit gets a new ID. An inbound collision must never rewrite a referenced prescription. */
class MedicationRevisionSyncMapper(
    private val dao: MedicationRevisionDao,
    private val medications: MedicationDao,
    private val syncDao: SyncDao,
) : SyncRecordMapper<MedicationRevisionEntity> {
    override fun encode(entity: MedicationRevisionEntity, hlc: Hlc) = SyncRecord(
        type = SyncEntityType.MEDICATION_REVISION,
        pk = entity.id,
        hlc = hlc,
        deletedAt = null,
        payload = mapOf(
            1 to SyncValue.Text(entity.medicationId),
            2 to SyncValue.Text(entity.name),
            3 to SyncValue.Text(entity.dose),
            4 to SyncValue.Text(entity.kind),
            5 to SyncValue.Text(entity.schedulesJson),
            6 to (entity.startedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            7 to (entity.discontinuedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            8 to SyncValue.Text(entity.status),
            9 to SyncValue.Text(entity.changeType),
            10 to (entity.reason?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            11 to SyncValue.Int64(entity.effectiveAt),
            12 to SyncValue.Int64(entity.recordedAt),
        ),
    )

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.MEDICATION_REVISION)
        // A permanent deletion always travels as a parent tombstone, atomically
        // cascading to all prescriptions, schedules and logs on the receiver.
        if (record.isTombstone || dao.findById(record.pk) != null) return
        val revision = decode(record) ?: return
        medications.parentForSync(revision.medicationId, syncDao) ?: return
        dao.insert(revision)
    }

    /** The transaction-local version index already checked parent, identity and payload. */
    internal suspend fun insertForRestore(record: SyncRecord) {
        dao.insert(requireNotNull(decode(record)))
    }

    companion object {
        /** Shared with F04 so a malformed snapshot is never previewed as a valid insert. */
        internal fun decode(record: SyncRecord): MedicationRevisionEntity? {
            fun text(tag: Int) = (record.payload[tag] as? SyncValue.Text)?.value
            fun millis(tag: Int) = (record.payload[tag] as? SyncValue.Int64)?.value
            val status = text(8) ?: return null
            if (status != MedicationStatus.ACTIVE && status != MedicationStatus.PAUSED &&
                status != MedicationStatus.DISCONTINUED
            ) return null
            if ((status == MedicationStatus.DISCONTINUED) != (millis(7) != null)) return null
            val schedules = text(5) ?: return null
            if (!MedicationRevisionEntity.validSchedules(schedules)) return null
            return MedicationRevisionEntity(
                id = record.pk,
                medicationId = text(1)?.takeIf { it.isNotBlank() } ?: return null,
                name = text(2) ?: return null,
                dose = text(3) ?: return null,
                kind = text(4) ?: return null,
                schedulesJson = schedules,
                startedAt = millis(6),
                discontinuedAt = millis(7),
                status = status,
                changeType = text(9)?.takeIf { it.isNotBlank() } ?: return null,
                reason = text(10),
                effectiveAt = millis(11) ?: return null,
                recordedAt = millis(12) ?: return null,
                hlcUpdatedAt = record.hlc.packed,
            )
        }
    }
}
