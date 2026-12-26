package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BpDao {
    @Query("SELECT * FROM bp_reading ORDER BY timestamp DESC LIMIT 1")
    fun observeLatest(): Flow<BpReadingEntity?>

    @Query("SELECT * FROM bp_reading ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<BpReadingEntity>>

    @Query("SELECT * FROM bp_reading WHERE timestamp BETWEEN :from AND :to ORDER BY timestamp ASC")
    fun observeRange(from: Long, to: Long): Flow<List<BpReadingEntity>>

    // --- Member-scoped variants (v18). Use the (memberId, timestamp) index. ---

    @Query("SELECT * FROM bp_reading WHERE memberId = :memberId ORDER BY timestamp DESC LIMIT 1")
    fun observeLatest(memberId: String): Flow<BpReadingEntity?>

    @Query("SELECT * FROM bp_reading WHERE memberId = :memberId ORDER BY timestamp DESC")
    fun observeAll(memberId: String): Flow<List<BpReadingEntity>>

    @Query(
        "SELECT * FROM bp_reading WHERE memberId = :memberId AND measurementSessionId = :sessionId " +
            "ORDER BY measurementSequence",
    )
    fun observeSession(memberId: String, sessionId: String): Flow<List<BpReadingEntity>>

    // Evaluate the end marker across the whole group. A partial sync may have
    // delivered the marker on just one reading. Never resume a closed group.
    @Query(
        """
        SELECT * FROM bp_reading WHERE memberId = :memberId AND measurementSessionId = (
            SELECT measurementSessionId FROM bp_reading
            WHERE memberId = :memberId AND measurementSessionId IS NOT NULL
            GROUP BY measurementSessionId
            HAVING COUNT(sessionEndedAt) = 0 AND MAX(measurementSequence) < MIN(sessionTargetCount)
            ORDER BY MAX(createdAt) DESC, measurementSessionId LIMIT 1
        ) ORDER BY measurementSequence
        """,
    )
    fun observeOpenSession(memberId: String): Flow<List<BpReadingEntity>>

    /** Write-side only. Check ownership across members before appending to a session. */
    @Query("SELECT * FROM bp_reading WHERE measurementSessionId = :sessionId ORDER BY measurementSequence")
    suspend fun sessionReadings(sessionId: String): List<BpReadingEntity>

    // instr treats %, _ and backslashes literally. The member/time predicates
    // stay directly indexable even when every other condition is disabled.
    @Query(
        """
        SELECT * FROM bp_reading
        WHERE memberId = :memberId AND timestamp >= :startInclusive AND timestamp < :endExclusive
          AND (:keyword = '' OR instr(lower(note), lower(:keyword)) > 0)
          AND (:anyArm OR arm IN (:arms))
          AND (:anyPosture OR posture IN (:postures))
          AND (:beforeMedication IS NULL OR beforeMedication = :beforeMedication)
          AND (:irregularHeartbeat IS NULL OR irregularHeartbeat = :irregularHeartbeat)
          AND (:minSystolic IS NULL OR systolic >= :minSystolic)
          AND (:maxSystolic IS NULL OR systolic <= :maxSystolic)
          AND (:minDiastolic IS NULL OR diastolic >= :minDiastolic)
          AND (:maxDiastolic IS NULL OR diastolic <= :maxDiastolic)
          AND (:minPulse IS NULL OR pulse >= :minPulse)
          AND (:maxPulse IS NULL OR pulse <= :maxPulse)
        ORDER BY timestamp DESC
        """,
    )
    fun observeFiltered(
        memberId: String,
        startInclusive: Long,
        endExclusive: Long,
        keyword: String,
        anyArm: Boolean,
        arms: List<String>,
        anyPosture: Boolean,
        postures: List<String>,
        beforeMedication: Boolean?,
        irregularHeartbeat: Boolean?,
        minSystolic: Double?,
        maxSystolic: Double?,
        minDiastolic: Double?,
        maxDiastolic: Double?,
        minPulse: Double?,
        maxPulse: Double?,
    ): Flow<List<BpReadingEntity>>

    @Query(
        "SELECT * FROM bp_reading WHERE memberId = :memberId AND timestamp BETWEEN :from AND :to " +
            "ORDER BY timestamp ASC",
    )
    fun observeRange(memberId: String, from: Long, to: Long): Flow<List<BpReadingEntity>>

    @Query("SELECT COUNT(*) FROM bp_reading WHERE memberId = :memberId")
    suspend fun count(memberId: String): Int

    @Query("SELECT * FROM bp_reading WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): BpReadingEntity?

    // Keep reading_tag links on a sync/backup update to the same reading.
    @Upsert
    suspend fun insert(r: BpReadingEntity)

    @Update
    suspend fun update(r: BpReadingEntity)

    // An asynchronous mirror can finish after the session was closed or edited.
    // Never write its stale snapshot back over a newer reading.
    @Query("UPDATE bp_reading SET hcRecordId = :recordId WHERE id = :id AND memberId = :ownerId")
    suspend fun markMirrored(id: String, ownerId: String, recordId: String)

    @Query("DELETE FROM bp_reading WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM bp_reading")
    suspend fun count(): Int

    /**
     * Readings not yet mirrored to Health Connect — the retry/backfill set.
     * Scoped to the owner: only the owner's BP is ever mirrored, so non-owner
     * rows (which stay `hcRecordId == null` by design) must not be retried.
     */
    @Query(
        "SELECT * FROM bp_reading WHERE hcRecordId IS NULL AND memberId = :ownerId " +
            "ORDER BY timestamp ASC",
    )
    suspend fun findUnmirrored(ownerId: String): List<BpReadingEntity>
}

@Dao
interface UserProfileDao {
    @Query("SELECT * FROM user_profile LIMIT 1")
    fun observe(): Flow<UserProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: UserProfileEntity)
}

@Dao
interface MedicationDao {
    /** Sync and backup must include the parents of historical doses. */
    @Query("SELECT * FROM medication ORDER BY name ASC")
    fun observeAll(): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medication WHERE kind = :kind AND discontinuedAt IS NULL AND pausedAt IS NULL ORDER BY name ASC")
    fun observeByKind(kind: String): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medication WHERE memberId = :memberId AND discontinuedAt IS NULL AND pausedAt IS NULL ORDER BY name ASC")
    fun observeForMember(memberId: String): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medication WHERE memberId = :memberId ORDER BY name ASC")
    fun observeHistoryForMember(memberId: String): Flow<List<MedicationEntity>>

    @Query("SELECT * FROM medication WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MedicationEntity?

    @Query("SELECT COUNT(*) FROM medication WHERE memberId = ''")
    suspend fun countBlankMemberIds(): Int

    @Query(
        "UPDATE medication SET memberId = :ownerId, " +
            "hlcUpdatedAt = CASE WHEN :hlc IS NULL THEN hlcUpdatedAt ELSE :hlc END " +
            "WHERE memberId = ''"
    )
    suspend fun backfillBlankMemberIds(ownerId: String, hlc: String?): Int

    /**
     * Medications whose [MedicationEntity.memberId] points at no existing member
     * row — orphans stranded by a cross-device import (e.g. a backup Merge where
     * owner-remap didn't fire, so the row kept the source device's owner id and no
     * matching member was imported). Blank memberIds are handled separately by
     * [backfillBlankMemberIds]; they're excluded here.
     */
    @Query("SELECT COUNT(*) FROM medication WHERE memberId != '' AND memberId NOT IN (SELECT id FROM member)")
    suspend fun countOrphanedMemberIds(): Int

    /**
     * Re-home orphaned medications (see [countOrphanedMemberIds]) to the local
     * [ownerId] so they become visible and deletable in the member-scoped manage
     * screen instead of being silently stranded. A genuine family member's
     * medication (its member row exists) is left untouched.
     */
    @Query(
        "UPDATE medication SET memberId = :ownerId, " +
            "hlcUpdatedAt = CASE WHEN :hlc IS NULL THEN hlcUpdatedAt ELSE :hlc END " +
            "WHERE memberId != '' AND memberId NOT IN (SELECT id FROM member)"
    )
    suspend fun rehomeOrphanedMedications(ownerId: String, hlc: String?): Int

    // REPLACE deletes the parent and cascades to dose history and schedules.
    @Upsert
    suspend fun upsert(m: MedicationEntity)
}

@Dao
interface MedicationScheduleDao {
    @Query(
        "SELECT s.* FROM medication_schedule s JOIN medication m ON m.id = s.medicationId " +
            "WHERE m.discontinuedAt IS NULL ORDER BY s.medicationId, s.hour, s.minute"
    )
    fun observeAll(): Flow<List<MedicationScheduleEntity>>

    @Query(
        "SELECT s.* FROM medication_schedule s JOIN medication m ON m.id = s.medicationId " +
            "WHERE s.medicationId = :medicationId AND m.discontinuedAt IS NULL ORDER BY s.hour, s.minute"
    )
    fun observeForMedication(medicationId: String): Flow<List<MedicationScheduleEntity>>

    @Query(
        "SELECT s.* FROM medication_schedule s " +
            "INNER JOIN medication m ON m.id = s.medicationId " +
            "WHERE m.memberId = :memberId AND m.discontinuedAt IS NULL " +
            "ORDER BY s.medicationId, s.hour, s.minute"
    )
    fun observeForMember(memberId: String): Flow<List<MedicationScheduleEntity>>

    @Query("SELECT * FROM medication_schedule ORDER BY medicationId, hour, minute")
    suspend fun all(): List<MedicationScheduleEntity>

    @Query(
        "SELECT s.* FROM medication_schedule s JOIN medication m ON m.id = s.medicationId " +
            "WHERE s.enabled = 1 AND s.endedAt IS NULL AND m.discontinuedAt IS NULL AND m.pausedAt IS NULL " +
            "ORDER BY s.medicationId, s.hour, s.minute"
    )
    suspend fun allEnabled(): List<MedicationScheduleEntity>

    /** Include schedules that were still in effect during the reporting period. */
    @Query(
        "SELECT s.* FROM medication_schedule s JOIN medication m ON m.id = s.medicationId " +
            "WHERE m.memberId = :memberId AND ((m.discontinuedAt IS NULL AND m.pausedAt IS NULL AND s.enabled = 1) " +
            "OR (m.discontinuedAt IS NOT NULL AND s.endedAt > :from))"
    )
    suspend fun forAdherence(memberId: String, from: Long): List<MedicationScheduleEntity>

    @Query("SELECT * FROM medication_schedule WHERE medicationId = :medicationId ORDER BY hour, minute")
    suspend fun forMedication(medicationId: String): List<MedicationScheduleEntity>

    @Query("SELECT * FROM medication_schedule WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MedicationScheduleEntity?

    @Upsert
    suspend fun upsert(s: MedicationScheduleEntity)

    @Upsert
    suspend fun upsertAll(list: List<MedicationScheduleEntity>)

    @Query("DELETE FROM medication_schedule WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM medication_schedule WHERE medicationId = :medicationId")
    suspend fun deleteForMedication(medicationId: String)
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tag ORDER BY name ASC")
    fun observeAll(): Flow<List<TagEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(t: TagEntity)

    @Query("DELETE FROM tag WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun link(crossRef: ReadingTagCrossRef)

    @Query("DELETE FROM reading_tag WHERE readingId = :readingId AND tagId = :tagId")
    suspend fun unlink(readingId: String, tagId: String)

    @Query("SELECT t.* FROM tag t INNER JOIN reading_tag rt ON rt.tagId = t.id WHERE rt.readingId = :readingId")
    suspend fun tagsFor(readingId: String): List<TagEntity>
}
