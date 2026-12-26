package com.silverbp.android.coach

import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.core.db.BpWorkoutAssociationDao
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** All local mutations re-read authoritative rows inside one gated Room transaction. */
class BpWorkoutAssociationRepository(
    private val dao: BpWorkoutAssociationDao,
    private val localSync: LocalSyncWriter,
    private val ownerId: suspend () -> String,
    private val findWorkout: suspend (id: String, type: String) -> WorkoutBpSession?,
    private val inTransaction: suspend (suspend () -> Unit) -> Unit,
) {
    fun observeAll(): Flow<List<BpWorkoutAssociationEntity>> = dao.observeAll()

    /** All links with a local workout, including legacy rows the user may need to unlink. */
    fun observeForExistingWorkouts(): Flow<List<BpWorkoutAssociationEntity>> = dao.observeForExistingWorkouts()

    /** Keep the safety read bounded to the selected history and below SQLite's bind limit. */
    suspend fun postReadingIds(ids: List<String>): Set<String> =
        ids.chunked(500).flatMap { dao.forReadingsWithWorkout(it) }
            .filter { it.contextType == "post" }.mapTo(mutableSetOf()) { it.bpReadingId }

    fun observeForSession(sessionId: String): Flow<List<BpWorkoutAssociationEntity>> =
        dao.observeForSession(sessionId)

    suspend fun forSession(sessionId: String): List<BpWorkoutAssociationEntity> =
        dao.forSession(sessionId)

    suspend fun forBpReadingId(bpReadingId: String): List<BpWorkoutAssociationEntity> =
        dao.forBpReadingId(bpReadingId)

    /** Retains the original ID-returning API, with the same checks as a manual edit. */
    suspend fun addAssociation(
        bpReadingId: String,
        sessionId: String,
        sessionType: String,
        contextType: String,
    ): String = requireNotNull(replace(bpReadingId, sessionId, sessionType, contextType))

    /** A stale picker selection or conflicting link leaves the previous pairing untouched. */
    suspend fun setAssociation(
        bpReadingId: String,
        sessionId: String,
        sessionType: String,
        contextType: String,
    ): Boolean = replace(bpReadingId, sessionId, sessionType, contextType) != null

    private suspend fun replace(
        bpReadingId: String,
        sessionId: String,
        sessionType: String,
        contextType: String,
    ): String? {
        if (contextType != "pre" && contextType != "post") return null
        var result: String? = null
        inTransaction {
            val workout = findWorkout(sessionId, sessionType) ?: return@inTransaction
            val owner = ownerId()
            val links = dao.forSession(sessionId).filter { it.sessionType == sessionType }
            // Only two groups are needed, even with many legacy duplicates.
            val opposite = if (contextType == "pre") "post" else "pre"
            val oppositeLink = links.filter { it.contextType == opposite }.maxWithOrNull(WorkoutBpComparisonEngine.linkOrder)
            val ids = listOfNotNull(bpReadingId, oppositeLink?.bpReadingId)
            val rows = dao.ownerReadingsForPairing(owner, ids)
            if (rows.none { it.id == bpReadingId }) return@inTransaction
            val related = dao.forReadingsWithWorkout(rows.map { it.id })
            val engine = WorkoutBpComparisonEngine(
                owner,
                rows.map { it.toDomain() },
                (links + related).distinctBy { it.id },
            )
            if (!engine.canSet(workout, contextType, bpReadingId)) return@inTransaction

            // Keep the original sync identity on edit. Use the same UUID on
            // different devices creating this slot so existing LWW resolves it.
            val slot = links.filter { it.contextType == contextType }
            val current = slot.maxWithOrNull(WorkoutBpComparisonEngine.linkOrder)
            val id = current?.id ?: UUID.nameUUIDFromBytes(
                "bp-workout:$sessionType:$sessionId:$contextType".toByteArray(),
            ).toString()
            if (current == null && dao.findById(id) != null) return@inTransaction
            val duplicates = slot.filter { it.id != id }
            duplicates.forEach { dao.deleteById(it.id) }
            tombstone(duplicates)
            if (current?.bpReadingId != bpReadingId) {
                dao.upsert(
                    BpWorkoutAssociationEntity(
                        id = id,
                        bpReadingId = bpReadingId,
                        sessionId = sessionId,
                        sessionType = sessionType,
                        contextType = contextType,
                        createdAt = current?.createdAt ?: System.currentTimeMillis(),
                        hlcUpdatedAt = localSync.nextHlc(),
                    ),
                )
            }
            result = id
        }
        return result
    }

    suspend fun unlink(id: String) {
        inTransaction {
            val row = dao.findById(id) ?: return@inTransaction
            dao.deleteById(id)
            tombstone(listOf(row))
        }
    }

    /** Clear all legacy duplicates, so removing the visible one cannot revive an older link. */
    suspend fun unlink(sessionId: String, contextType: String, sessionType: String? = null) {
        inTransaction {
            val slot = dao.forSession(sessionId).filter {
                it.contextType == contextType && (sessionType == null || it.sessionType == sessionType)
            }
            dao.deleteForSlot(sessionId, contextType, sessionType)
            tombstone(slot)
        }
    }

    private suspend fun tombstone(rows: List<BpWorkoutAssociationEntity>) {
        if (rows.isEmpty()) return
        val now = System.currentTimeMillis()
        dao.upsertTombstones(
            rows.map {
                TombstoneEntity(
                    entityType = SyncEntityType.BP_WORKOUT_ASSOCIATION.tableName,
                    pk = it.id,
                    hlc = localSync.nextHlc(),
                    deletedAt = now,
                )
            },
        )
    }
}
