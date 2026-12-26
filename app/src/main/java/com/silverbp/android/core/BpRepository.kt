package com.silverbp.android.core

import com.silverbp.android.core.db.BpDao
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.core.search.ReadingSearchFilter
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

/** The BP mirror accepts individual owner readings only. */
interface BpHealthConnectBridge {
    suspend fun write(reading: BpReading): String?
    suspend fun delete(readingId: String)
}

class BpRepository(
    private val dao: BpDao,
    private val members: MemberRepository,
    private val healthConnect: BpHealthConnectBridge? = null,
    /** Coarse on/off for the Health Connect mirror; defaults off for tests. */
    private val healthConnectEnabled: suspend () -> Boolean = { false },
    private val localSync: LocalSyncWriter? = null,
    /** Production supplies SilverBpDatabase.withGatedTransaction, fakes run inline. */
    private val inTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {

    // ============================================================
    // Member-scoped reads (v18) — the primary API.
    // ============================================================

    fun observeLatest(memberId: String): Flow<BpReading?> =
        dao.observeLatest(memberId).map { it?.toDomain() }

    fun observeAll(memberId: String): Flow<List<BpReading>> =
        dao.observeAll(memberId).map { list -> list.map { it.toDomain() } }

    fun observeSession(memberId: String, sessionId: String): Flow<List<BpReading>> =
        dao.observeSession(memberId, sessionId).map { rows -> rows.map { it.toDomain() } }

    fun observeOpenSession(memberId: String): Flow<List<BpReading>> =
        dao.observeOpenSession(memberId).map { rows -> rows.map { it.toDomain() } }

    fun observeFiltered(filter: ReadingSearchFilter, window: HealthDateWindow): Flow<List<BpReading>> {
        val criteria = filter.criteria
        return dao.observeFiltered(
            memberId = filter.memberId,
            startInclusive = window.startInclusive,
            endExclusive = window.endExclusive,
            keyword = filter.keyword.trim(),
            anyArm = criteria.arms.isEmpty(),
            arms = criteria.arms.map { it.raw },
            anyPosture = criteria.postures.isEmpty(),
            postures = criteria.postures.map { it.raw },
            beforeMedication = criteria.beforeMedication,
            irregularHeartbeat = criteria.irregularHeartbeat,
            minSystolic = criteria.systolic.min,
            maxSystolic = criteria.systolic.max,
            minDiastolic = criteria.diastolic.min,
            maxDiastolic = criteria.diastolic.max,
            minPulse = criteria.pulse.min,
            maxPulse = criteria.pulse.max,
        ).map { rows -> rows.map { it.toDomain() } }
    }

    fun observeRange(memberId: String, from: Instant, to: Instant): Flow<List<BpReading>> =
        dao.observeRange(memberId, from.toEpochMilli(), to.toEpochMilli())
            .map { list -> list.map { it.toDomain() } }

    suspend fun count(memberId: String): Int = dao.count(memberId)

    /**
     * The device owner's member id. Owner-only consumers (Coach, Chat context,
     * exercise/workout BP gates, the anomaly watcher — none of which are
     * member-scoped in Phase 1) call this to scope their reads explicitly
     * instead of relying on a magic un-scoped query.
     */
    suspend fun ownerId(): String = members.ownerId()

    /** Rebind owner-only observers if a restore or member update changes ownership. */
    fun observeOwnerId(): Flow<String> = members.observeActive().map { ownerId() }.distinctUntilChanged()

    suspend fun findById(id: UUID): BpReading? = dao.findById(id.toString())?.toDomain()

    suspend fun upsert(reading: BpReading) = save(reading, restoring = false)

    /** Refuse a workout capture if the owner has changed since confirmation opened. */
    suspend fun upsertForOwner(reading: BpReading) = save(reading, restoring = false, ownerOnly = true)

    /** Snackbar undo can put back a deleted slot, including in a finished session. */
    suspend fun restore(reading: BpReading) = save(reading, restoring = true)

    private suspend fun save(reading: BpReading, restoring: Boolean, ownerOnly: Boolean = false) {
        validate(reading)
        require(reading.measurementSessionId == null || reading.memberId.isNotBlank())
        // Empty memberId (legacy drafts) resolves to the owner so a reading is
        // never stranded without an owner.
        lateinit var ownerId: String
        lateinit var toSave: BpReading
        inTransaction {
            ownerId = members.ownerId()
            if (ownerOnly) require(reading.memberId == ownerId)
            val memberId = reading.memberId.ifBlank { ownerId }
            val now = Instant.now()
            val existing = dao.findById(reading.id.toString())
            val draft = reading.copy(
                memberId = memberId,
                updatedAt = now,
                createdAt = when {
                    existing != null -> Instant.ofEpochMilli(existing.createdAt)
                    restoring -> reading.createdAt
                    else -> now
                },
                // Only owner rows can retain the device owner's mirror id, even
                // when a standalone reading is re-attributed to another member.
                hcRecordId = if (memberId == ownerId) reading.hcRecordId ?: existing?.hcRecordId else null,
            )
            toSave = prepareSessionWrite(draft, existing, restoring)
            val entity = toSave.toEntity().copy(
                hlcUpdatedAt = localSync?.nextHlc() ?: existing?.hlcUpdatedAt ?: "0",
            )
            if (existing == null) dao.insert(entity) else dao.update(entity)
        }

        // Best-effort one-way mirror to Health Connect so the reading flows into
        // Google Health / other health apps. Must never fail the local save: the
        // bridge swallows its own errors and the enabled-check is wrapped so a
        // settings read can't throw out of here. On success we stamp the returned
        // record id back so [com.silverbp.android.health.BpSyncWorker] knows this
        // one is done and won't retry it (mirrors ExerciseRepository.upsert).
        //
        // Owner-only guard (roadmap §3-5): a family member's BP must NOT be
        // written into the device owner's Google Health — that's a correctness /
        // privacy bug. Non-owner rows stay hcRecordId == null by design.
        if (toSave.memberId == ownerId &&
            healthConnect != null &&
            runCatching { healthConnectEnabled() }.getOrDefault(false)
        ) {
            val hcId = healthConnect.write(toSave)
            if (hcId != null && hcId != toSave.hcRecordId) {
                dao.markMirrored(toSave.id.toString(), ownerId, hcId)
            }
        }
    }

    /** Read/check/insert and any final end markers share one transaction. */
    private suspend fun prepareSessionWrite(
        draft: BpReading,
        existing: BpReadingEntity?,
        restoring: Boolean,
    ): BpReading {
        if (existing?.measurementSessionId != null) {
            // A stale editor must not reopen a finished session or detach a row.
            require(!restoring && draft.memberId == existing.memberId)
            require(draft.measurementSessionId == null || draft.measurementSessionId == existing.measurementSessionId)
            return draft.copy(
                medicationId = draft.medicationId ?: existing.medicationId?.let(UUID::fromString),
                measurementSessionId = existing.measurementSessionId,
                measurementSequence = existing.measurementSequence,
                sessionTargetCount = existing.sessionTargetCount,
                sessionIntervalSeconds = existing.sessionIntervalSeconds,
                sessionEndedAt = existing.sessionEndedAt?.let(Instant::ofEpochMilli),
            )
        }
        val sessionId = draft.measurementSessionId
        if (sessionId == null) {
            require(draft.measurementSequence == null && draft.sessionTargetCount == null &&
                draft.sessionIntervalSeconds == null && draft.sessionEndedAt == null)
            return draft
        }

        // Only a newly recorded row can join a group. Never group legacy data.
        require(existing == null && sessionId.isNotBlank())
        val target = requireNotNull(draft.sessionTargetCount)
        val sequence = requireNotNull(draft.measurementSequence)
        val interval = requireNotNull(draft.sessionIntervalSeconds)
        require(target in 2..3 && sequence in 1..target && interval > 0)
        val rows = dao.sessionReadings(sessionId)
        require(rows.all {
            it.memberId == draft.memberId && it.sessionTargetCount == target &&
                it.sessionIntervalSeconds == interval && it.measurementSequence != sequence
        })
        val endedAt = rows.firstNotNullOfOrNull { it.sessionEndedAt }?.let(Instant::ofEpochMilli)
        if (restoring) {
            val end = endedAt ?: draft.sessionEndedAt
            if (end != null) markEnded(rows, end)
            return draft.copy(sessionEndedAt = end)
        }
        require(endedAt == null && draft.sessionEndedAt == null)
        require(sequence == (rows.lastOrNull()?.measurementSequence ?: 0) + 1)
        if (sequence < target) return draft

        markEnded(rows, draft.updatedAt)
        return draft.copy(sessionEndedAt = draft.updatedAt)
    }

    suspend fun endSession(memberId: String, sessionId: String) {
        inTransaction {
            val rows = dao.sessionReadings(sessionId).filter { it.memberId == memberId }
            markEnded(rows, Instant.now())
        }
    }

    /** Stamp each changed row for incremental backup. No additional mirror writes. */
    private suspend fun markEnded(rows: List<BpReadingEntity>, at: Instant) {
        val endedAt = rows.firstNotNullOfOrNull { it.sessionEndedAt } ?: at.toEpochMilli()
        for (row in rows) {
            if (row.sessionEndedAt != null) continue
            dao.update(row.copy(
                sessionEndedAt = endedAt,
                updatedAt = at.toEpochMilli(),
                hlcUpdatedAt = localSync?.nextHlc() ?: row.hlcUpdatedAt,
            ))
        }
    }

    suspend fun delete(id: UUID) {
        val pk = id.toString()
        val existing = dao.findById(pk)
        if (localSync != null) {
            localSync.delete(SyncEntityType.BP_READING, pk)
        } else {
            dao.delete(pk)
        }
        // Best-effort removal of the Health Connect mirror (same gating as the
        // upsert mirror); only attempted when the reading was actually mirrored.
        // Non-owner rows always carry hcRecordId == null, so this is inherently
        // owner-only — no extra member check needed.
        if (existing?.hcRecordId != null && healthConnect != null &&
            runCatching { healthConnectEnabled() }.getOrDefault(false)
        ) {
            healthConnect.delete(pk)
        }
    }

    private fun validate(reading: BpReading) {
        require(reading.systolic in 61..259) {
            "Invalid blood pressure reading: systolic must be 61..259 mmHg"
        }
        require(reading.diastolic in 31..159) {
            "Invalid blood pressure reading: diastolic must be 31..159 mmHg"
        }
        require(reading.diastolic < reading.systolic) {
            "Invalid blood pressure reading: diastolic must be less than systolic"
        }
        reading.pulse?.let { pulse ->
            require(pulse in 20..250) {
                "Invalid blood pressure reading: pulse must be 20..250 bpm"
            }
        }
    }
}
