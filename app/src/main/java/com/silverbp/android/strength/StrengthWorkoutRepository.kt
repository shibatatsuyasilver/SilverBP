package com.silverbp.android.strength

import com.silverbp.android.core.db.ExerciseLibraryDao
import com.silverbp.android.core.db.StrengthSessionWithSets
import com.silverbp.android.core.db.StrengthWorkoutDao
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Persistence coordinator for strength workout sessions + their set logs.
 * Mirrors [com.silverbp.android.exercise.ExerciseRepository]: Flow reads,
 * suspend writes, mapping inside the repo.
 *
 * [upsert] is the canonical save path: it writes the session + all set logs in
 * one Room transaction via [StrengthWorkoutDao.insertSessionWithSets].
 *
 * (v1.0) Owner-only by design per roadmap section 3-2 — these operate on the
 * device owner's own sensor / Health Connect / coaching data and are
 * intentionally NOT member-scoped (no memberId). Do not member-scope without a
 * product decision.
 */
class StrengthWorkoutRepository(
    private val dao: StrengthWorkoutDao,
    private val libraryDao: ExerciseLibraryDao,
    private val localSync: LocalSyncWriter? = null,
    private val localize: (ExerciseCatalogItem) -> ExerciseCatalogItem = { it.localized() },
    private val onSessionPersisted: () -> Unit = {},
) {

    private val syncWriter: LocalSyncWriter?
        get() = localSync ?: runCatching { ServiceLocator.localSyncWriter }.getOrNull()

    fun observeAllSessions(): Flow<List<StrengthWorkoutSession>> =
        dao.observeAllSessions().map { list -> list.map { it.toDomain(emptyList(), emptyMap()) } }

    /** Full session graph (exercises + their sets), or null if not found. */
    suspend fun sessionWithSets(id: String): StrengthWorkoutSession? {
        val session = dao.sessionById(id) ?: return null
        val sets = dao.setsForSession(id)
        return session.toDomain(sets, catalog())
    }

    /** Sessions starting on or after [startInclusive] and before [endExclusive], newest first. */
    suspend fun sessionsWithSets(startInclusive: Long, endExclusive: Long): List<StrengthWorkoutSession> =
        dao.sessionsWithSets(startInclusive, endExclusive).toSessions()

    fun observeTemplateHistory(templateId: String? = null): Flow<List<StrengthWorkoutSession>> =
        dao.observeTemplateHistory(templateId).map { it.toSessions() }

    internal suspend fun latestCompleted(): StrengthWorkoutSession? =
        dao.latestCompleted()?.let { it.session.toDomain(it.sets, catalog()) }

    internal suspend fun lastCompletedSets(templateId: String, exerciseIds: List<String>): Map<String, SetLog> =
        dao.lastCompletedSets(templateId, exerciseIds).associate { it.exerciseId to it.toDomain() }

    private suspend fun List<StrengthSessionWithSets>.toSessions(): List<StrengthWorkoutSession> {
        if (isEmpty()) return emptyList()
        val catalog = catalog()
        return map { it.session.toDomain(it.sets, catalog) }
    }

    private suspend fun catalog(): Map<String, ExerciseCatalogItem> =
        libraryDao.allOnce().associate { it.id to localize(it.toDomain()) }

    suspend fun delete(id: String) {
        val writer = syncWriter
        if (writer != null) {
            dao.deleteSessionWithTombstones(
                id = id,
                sessionEntityType = SyncEntityType.STRENGTH_WORKOUT_SESSION.tableName,
                setEntityType = SyncEntityType.SET_LOG.tableName,
                hlc = writer.nextHlc(),
                deletedAt = System.currentTimeMillis(),
            )
        } else {
            dao.delete(id)
        }
        onSessionPersisted()
    }

    suspend fun count(): Int = dao.count()

    suspend fun upsert(session: StrengthWorkoutSession) {
        val now = System.currentTimeMillis()
        val writer = syncWriter
        val sessionHlc = writer?.nextHlc()
        // Preserve the original creation time when editing an existing session;
        // only stamp createdAt = now for a brand-new row. updatedAt is always now.
        val createdAt = dao.sessionById(session.id)?.createdAt ?: now
        val sessionEntity = session.toEntity(createdAt = createdAt, updatedAt = now).copy(
            hlcUpdatedAt = sessionHlc ?: "0",
        )
        val setEntities = session.items.flatMap { (_, sets) ->
            sets.map {
                it.toEntity(workoutSessionId = session.id, createdAt = now).copy(
                    hlcUpdatedAt = writer?.nextHlc() ?: "0",
                )
            }
        }
        if (writer != null) {
            dao.insertSessionWithSetsAndTombstonesForRemovedSets(
                session = sessionEntity,
                sets = setEntities,
                setEntityType = SyncEntityType.SET_LOG.tableName,
                deletedSetHlc = requireNotNull(sessionHlc),
                deletedAt = now,
            )
        } else {
            dao.insertSessionWithSets(sessionEntity, setEntities)
        }
        onSessionPersisted()
    }
}
