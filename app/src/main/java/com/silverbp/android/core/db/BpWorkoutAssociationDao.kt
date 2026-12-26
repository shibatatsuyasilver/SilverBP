package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// A peer can send a link before its workout. Keep the row for sync, but neither
// a pending nor a deleted workout should reserve the BP in the pairing picker.
private const val WITH_WORKOUT = """
    SELECT a.* FROM bp_workout_association AS a
    WHERE (
        (a.sessionType = 'cardio' AND EXISTS (SELECT 1 FROM exercise_session WHERE id = a.sessionId))
        OR (a.sessionType = 'strength' AND EXISTS (SELECT 1 FROM strength_workout_session WHERE id = a.sessionId))
    )
"""

/**
 * Read+write API for [BpWorkoutAssociationEntity]. Mirrors the other Coach DAOs:
 * Flow reads, suspend writes, entity types only. Bulk reads ([listAll]) feed the
 * cross-device sync source.
 */
@Dao
interface BpWorkoutAssociationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(association: BpWorkoutAssociationEntity)

    @Query("SELECT * FROM bp_workout_association ORDER BY createdAt, id")
    fun observeAll(): Flow<List<BpWorkoutAssociationEntity>>

    @Query(WITH_WORKOUT + " ORDER BY createdAt, id")
    fun observeForExistingWorkouts(): Flow<List<BpWorkoutAssociationEntity>>

    @Query("SELECT * FROM bp_workout_association WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    fun observeForSession(sessionId: String): Flow<List<BpWorkoutAssociationEntity>>

    @Query("SELECT * FROM bp_workout_association WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    suspend fun forSession(sessionId: String): List<BpWorkoutAssociationEntity>

    @Query("SELECT * FROM bp_workout_association WHERE id = :id")
    suspend fun findById(id: String): BpWorkoutAssociationEntity?

    @Query("SELECT * FROM bp_workout_association WHERE bpReadingId = :bpReadingId ORDER BY createdAt, id")
    suspend fun forBpReadingId(bpReadingId: String): List<BpWorkoutAssociationEntity>

    @Query(WITH_WORKOUT + " AND a.bpReadingId IN (:ids)")
    suspend fun forReadingsWithWorkout(ids: List<String>): List<BpWorkoutAssociationEntity>

    /** Use the PK for standalone rows and the F03 index for whole groups, even outside the window. */
    @Query(
        """
        SELECT * FROM bp_reading WHERE memberId = :ownerId AND id IN (:ids) AND measurementSessionId IS NULL
        UNION ALL
        SELECT * FROM bp_reading WHERE memberId = :ownerId AND measurementSessionId IN (
            SELECT measurementSessionId FROM bp_reading WHERE memberId = :ownerId AND id IN (:ids)
        )
        """,
    )
    suspend fun ownerReadingsForPairing(ownerId: String, ids: List<String>): List<BpReadingEntity>

    @Query("DELETE FROM bp_workout_association WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query(
        "DELETE FROM bp_workout_association WHERE sessionId = :sessionId AND contextType = :contextType " +
            "AND (:sessionType IS NULL OR sessionType = :sessionType)",
    )
    suspend fun deleteForSlot(sessionId: String, contextType: String, sessionType: String? = null)

    @Upsert
    suspend fun upsertTombstones(rows: List<TombstoneEntity>)

    /** Bulk read used by the cross-device sync source. */
    @Query("SELECT * FROM bp_workout_association ORDER BY createdAt ASC")
    suspend fun listAll(): List<BpWorkoutAssociationEntity>
}
