package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class StrengthSessionWithSets(
    @Embedded val session: StrengthWorkoutSessionEntity,
    @Relation(parentColumn = "id", entityColumn = "workoutSessionId")
    val sets: List<SetLogEntity>,
)

/**
 * Read+write API for [StrengthWorkoutSessionEntity] + [SetLogEntity]. Mirrors
 * [ExerciseDao]: Flow reads, suspend writes, entity types only. The
 * [insertSessionWithSets] transaction reuses the cardio
 * [ExerciseDao.upsertWithPoints] pattern — one atomic multi-table write.
 *
 * Cascade delete on the FK clears [set_log] rows automatically when a session
 * is deleted — see [SetLogEntity]'s ForeignKey definition.
 */
@Dao
interface StrengthWorkoutDao : TrainingWorkoutCleanup {

    // Room batches the @Relation lookups by parent id within this transaction.
    @Transaction
    @Query(
        """
        SELECT * FROM strength_workout_session
        WHERE startedAt >= :startInclusive AND startedAt < :endExclusive
        ORDER BY startedAt DESC, id
        """,
    )
    suspend fun sessionsWithSets(startInclusive: Long, endExclusive: Long): List<StrengthSessionWithSets>

    @Transaction
    @Query(
        """
        SELECT * FROM strength_workout_session
        WHERE templateId IS NOT NULL AND (:templateId IS NULL OR templateId = :templateId)
        ORDER BY endedAt DESC, id
        """,
    )
    fun observeTemplateHistory(templateId: String?): Flow<List<StrengthSessionWithSets>>

    @Transaction
    @Query(
        """
        SELECT * FROM strength_workout_session AS w
        WHERE EXISTS (SELECT 1 FROM set_log WHERE workoutSessionId = w.id AND isCompleted = 1 AND skipped = 0)
        ORDER BY endedAt DESC, id LIMIT 1
        """,
    )
    suspend fun latestCompleted(): StrengthSessionWithSets?

    // Prefer the last completed set of the latest session on this template.
    // For newly added exercises, fall back to the latest set across all workouts.
    @Query(
        """
        SELECT * FROM set_log WHERE id IN (
            SELECT (
                SELECT s.id FROM set_log AS s
                JOIN strength_workout_session AS w ON w.id = s.workoutSessionId
                WHERE s.exerciseId = e.id AND s.isCompleted = 1 AND s.skipped = 0
                ORDER BY CASE WHEN w.id = (
                    SELECT recent.id FROM strength_workout_session AS recent
                    WHERE recent.templateId = :templateId AND EXISTS (
                        SELECT 1 FROM set_log WHERE workoutSessionId = recent.id AND isCompleted = 1 AND skipped = 0
                    )
                    ORDER BY recent.endedAt DESC, recent.id LIMIT 1
                ) THEN 0 ELSE 1 END, w.endedAt DESC, w.id, s.setNumber DESC LIMIT 1
            ) FROM exercise_catalog_item AS e WHERE e.id IN (:exerciseIds)
        )
        """,
    )
    suspend fun lastCompletedSets(templateId: String, exerciseIds: List<String>): List<SetLogEntity>

    @Query(
        """
        UPDATE strength_workout_template SET lastUsedAt = :endedAt
        WHERE id = :templateId AND (lastUsedAt IS NULL OR lastUsedAt < :endedAt)
        """,
    )
    suspend fun markTemplateUsed(templateId: String, endedAt: Long)

    @Query("SELECT * FROM strength_workout_session ORDER BY startedAt DESC")
    fun observeAllSessions(): Flow<List<StrengthWorkoutSessionEntity>>

    @Query("SELECT * FROM strength_workout_session WHERE id = :id LIMIT 1")
    fun observeSessionById(id: String): Flow<StrengthWorkoutSessionEntity?>

    @Query("SELECT * FROM strength_workout_session WHERE id = :id LIMIT 1")
    suspend fun sessionById(id: String): StrengthWorkoutSessionEntity?

    @Query("SELECT * FROM set_log WHERE workoutSessionId = :id ORDER BY setNumber ASC")
    fun observeSetsForSession(id: String): Flow<List<SetLogEntity>>

    @Query("SELECT * FROM set_log WHERE workoutSessionId = :id ORDER BY setNumber ASC")
    suspend fun setsForSession(id: String): List<SetLogEntity>

    @Query("SELECT id FROM set_log WHERE workoutSessionId = :id")
    suspend fun setIdsForSession(id: String): List<String>

    // Merge must preserve local sets until each set passes its own version check.
    @Upsert
    suspend fun insertSession(session: StrengthWorkoutSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSets(sets: List<SetLogEntity>)

    @Query("DELETE FROM set_log WHERE workoutSessionId = :id")
    suspend fun clearSets(id: String)

    @Query("DELETE FROM strength_workout_session WHERE id = :id")
    suspend fun delete(id: String)

    @Upsert
    suspend fun upsertTombstones(tombstones: List<TombstoneEntity>)

    @Query("SELECT COUNT(*) FROM strength_workout_session")
    suspend fun count(): Int

    /**
     * Replace a session and its full set list in one transaction. Existing
     * sets are cleared first so re-saving the same session id (e.g. user
     * re-edits the note) does not duplicate set rows.
     */
    @Transaction
    suspend fun insertSessionWithSets(
        session: StrengthWorkoutSessionEntity,
        sets: List<SetLogEntity>,
    ) {
        insertSession(session)
        clearSets(session.id)
        if (sets.isNotEmpty()) insertSets(sets)
        session.templateId?.let { markTemplateUsed(it, session.endedAt) }
    }

    @Transaction
    suspend fun insertSessionWithSetsAndTombstonesForRemovedSets(
        session: StrengthWorkoutSessionEntity,
        sets: List<SetLogEntity>,
        setEntityType: String,
        deletedSetHlc: String,
        deletedAt: Long,
    ) {
        val removedSetIds = setIdsForSession(session.id).toSet() - sets.map { it.id }.toSet()
        insertSessionWithSets(session, sets)
        if (removedSetIds.isNotEmpty()) {
            upsertTombstones(
                removedSetIds.map { id ->
                    TombstoneEntity(
                        entityType = setEntityType,
                        pk = id,
                        hlc = deletedSetHlc,
                        deletedAt = deletedAt,
                    )
                },
            )
        }
    }

    @Transaction
    suspend fun deleteSessionWithTombstones(
        id: String,
        sessionEntityType: String,
        setEntityType: String,
        hlc: String,
        deletedAt: Long,
    ) {
        val setIds = setIdsForSession(id)
        val training = removeWorkoutTraining("strength:$id", hlc, deletedAt)
        delete(id)
        upsertTombstones(
            buildList {
                add(TombstoneEntity(entityType = sessionEntityType, pk = id, hlc = hlc, deletedAt = deletedAt))
                addAll(training)
                setIds.forEach { setId ->
                    add(TombstoneEntity(entityType = setEntityType, pk = setId, hlc = hlc, deletedAt = deletedAt))
                }
            },
        )
    }
}
