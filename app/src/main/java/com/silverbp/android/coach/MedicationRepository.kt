package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleDao
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

data class MedicationEditData(
    val medication: MedicationEntity,
    val schedules: List<MedicationScheduleEntity>,
)

class MedicationRepository(
    private val medications: MedicationDao,
    private val schedules: MedicationScheduleDao,
    private val currentMemberId: suspend () -> String,
    private val ownerMemberId: suspend () -> String,
    private val localSync: LocalSyncWriter? = null,
    private val writeTombstone: suspend (TombstoneEntity) -> Unit = {},
    private val inTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val cancelReminder: (scheduleId: String) -> Unit = {},
) {
    @Volatile private var legacyBackfillChecked = false

    fun observeForMember(memberId: String): Flow<List<MedicationEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(medications.observeForMember(memberId))
    }

    /** Keep discontinued parents available to member-scoped dose reports. */
    fun observeHistoryForMember(memberId: String): Flow<List<MedicationEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(medications.observeHistoryForMember(memberId))
    }

    fun observeSchedulesForMember(memberId: String): Flow<List<MedicationScheduleEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(schedules.observeForMember(memberId))
    }

    suspend fun findForCurrentMember(medicationId: String): MedicationEditData? {
        ensureLegacyBackfilled()
        val memberId = currentMemberId()
        val medication = medications.findById(medicationId)
            ?.takeIf { it.memberId == memberId && it.discontinuedAt == null }
            ?: return null
        return MedicationEditData(
            medication = medication,
            schedules = schedules.forMedication(medicationId),
        )
    }

    /** Returns false if this editor no longer has an active, member-owned target. */
    suspend fun saveForCurrentMember(
        medication: MedicationEntity,
        scheduleRows: List<MedicationScheduleEntity>,
    ): Boolean {
        ensureLegacyBackfilled()
        val currentMember = currentMemberId()
        var saved = false
        val removedIds = mutableListOf<String>()
        inTransaction {
            // Read inside the write transaction so a stale editor cannot undo removal.
            val existing = medications.findById(medication.id)
            if (existing?.discontinuedAt != null || medication.discontinuedAt != null) return@inTransaction
            if (existing != null && existing.memberId.isNotBlank() && existing.memberId != currentMember) {
                return@inTransaction
            }
            val existingById = schedules.forMedication(medication.id).associateBy { it.id }
            // A new schedule id must not overwrite another medication's reminder.
            if (scheduleRows.any { it.id !in existingById && schedules.findById(it.id) != null }) {
                return@inTransaction
            }
            val hlc = localSync?.nextHlc()
            medications.upsert(
                medication.copy(
                    memberId = currentMember,
                    hlcUpdatedAt = hlc ?: existing?.hlcUpdatedAt ?: medication.hlcUpdatedAt,
                ),
            )
            val schedulesToSave = scheduleRows.map { row ->
                row.copy(
                    medicationId = medication.id,
                    hlcUpdatedAt = hlc ?: existingById[row.id]?.hlcUpdatedAt ?: row.hlcUpdatedAt,
                    endedAt = null,
                )
            }
            if (schedulesToSave.isNotEmpty()) schedules.upsertAll(schedulesToSave)

            val incomingIds = schedulesToSave.mapTo(mutableSetOf()) { it.id }
            removedIds += existingById.keys - incomingIds
            val deletedAt = nowMs()
            for (id in removedIds) {
                // Dose rows reference the medication, so a removed time slot
                // can still be deleted independently of the historical logs.
                schedules.deleteById(id)
                if (hlc != null) {
                    writeTombstone(
                        TombstoneEntity(SyncEntityType.MEDICATION_SCHEDULE.tableName, id, hlc, deletedAt),
                    )
                }
            }
            saved = true
        }
        removedIds.forEach(cancelReminder)
        return saved
    }

    /**
     * Normal removal is a discontinuation. Sync the parent and schedules as
     * updates so the medication remains the owner of its historical doses.
     */
    suspend fun delete(medicationId: String) {
        ensureLegacyBackfilled()
        val memberId = currentMemberId()
        val scheduleIds = mutableListOf<String>()
        inTransaction {
            val existing = medications.findById(medicationId) ?: return@inTransaction
            if (existing.memberId != memberId || existing.discontinuedAt != null) return@inTransaction

            val at = nowMs()
            val hlc = localSync?.nextHlc()
            medications.upsert(existing.copy(discontinuedAt = at, hlcUpdatedAt = hlc ?: existing.hlcUpdatedAt))
            val disabled = schedules.forMedication(medicationId).map { it.discontinued(at, hlc) }
            if (disabled.isNotEmpty()) schedules.upsertAll(disabled)
            disabled.mapTo(scheduleIds) { it.id }
        }
        // WorkManager is outside Room. Only cancel after a successful commit.
        scheduleIds.forEach(cancelReminder)
    }

    suspend fun ensureLegacyBackfilled() {
        if (legacyBackfillChecked) return
        if (medications.countBlankMemberIds() > 0) {
            medications.backfillBlankMemberIds(
                ownerId = ownerMemberId(),
                hlc = localSync?.nextHlc(),
            )
        }
        reconcileOrphans()
        legacyBackfillChecked = true
    }

    /**
     * Re-home medications whose [MedicationEntity.memberId] resolves to no member
     * row back to the local owner, so a cross-device import that stranded a
     * medication under a foreign/absent member doesn't leave it invisible to the
     * member-scoped manage screen (and thus undeletable). A genuine family
     * member's medication (its member row exists) is left untouched.
     *
     * Unlike [ensureLegacyBackfilled] this is NOT gated by the once-per-process
     * flag, so callers can force a fresh sweep right after an import even when the
     * lazy backfill has already run earlier this session.
     */
    suspend fun reconcileOrphans() {
        if (medications.countOrphanedMemberIds() > 0) {
            medications.rehomeOrphanedMedications(
                ownerId = ownerMemberId(),
                hlc = localSync?.nextHlc(),
            )
        }
    }
}
