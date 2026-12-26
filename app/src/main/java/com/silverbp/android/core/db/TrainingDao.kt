package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class TrainingPlanWithTasks(
    @Embedded val plan: CoachPlanEntity,
    @Relation(parentColumn = "id", entityColumn = "planId")
    val tasks: List<CoachTaskEntity>,
)

data class TrainingMatchForSync(
    @Embedded val match: TrainingTaskSessionEntity,
    val hasWorkout: Boolean,
)

@Dao
interface TrainingDao {
    // Owner snapshots use separate queries from analytics, including drafts,
    // superseded revisions and history outside the current review window.
    @Query("SELECT * FROM training_week WHERE ownerId = :owner ORDER BY weekStartLocalDate, revision")
    suspend fun allWeeks(owner: String): List<TrainingWeekEntity>

    @Query("""SELECT d.* FROM training_task_detail d JOIN training_week w ON d.trainingWeekId = w.id
              WHERE w.ownerId = :owner ORDER BY w.weekStartLocalDate, w.revision, d.taskId""")
    suspend fun allTasks(owner: String): List<TrainingTaskDetailEntity>

    @Query("""SELECT m.*, (
               (m.sessionType = 'cardio' AND EXISTS (SELECT 1 FROM exercise_session WHERE id = m.sessionId))
            OR (m.sessionType = 'strength' AND EXISTS (SELECT 1 FROM strength_workout_session WHERE id = m.sessionId))
              ) AS hasWorkout FROM training_task_session m JOIN training_task_detail d ON m.taskId = d.taskId
              JOIN training_week w ON w.id = d.trainingWeekId WHERE w.ownerId = :owner ORDER BY m.id""")
    suspend fun allMatches(owner: String): List<TrainingMatchForSync>

    @Query("SELECT * FROM training_checkin WHERE ownerId = :owner ORDER BY localDate")
    suspend fun allCheckins(owner: String): List<TrainingCheckinEntity>

    @Query("""SELECT EXISTS(SELECT 1 FROM exercise_session WHERE id = :id AND :type = 'cardio'
              UNION ALL SELECT 1 FROM strength_workout_session WHERE id = :id AND :type = 'strength')""")
    suspend fun hasWorkout(type: String, id: String): Boolean

    @Query("SELECT * FROM training_week WHERE ownerId = :owner AND id = :weekId")
    suspend fun week(owner: String, weekId: String): TrainingWeekEntity?

    // REPLACE would cascade to the historical task snapshots and their links.
    @Upsert
    suspend fun upsertWeek(week: TrainingWeekEntity)

    @Upsert
    suspend fun upsertTask(task: TrainingTaskDetailEntity)

    @Query("SELECT * FROM training_profile WHERE ownerId = :ownerId")
    suspend fun profile(ownerId: String): TrainingProfileEntity?

    @Query("""SELECT EXISTS(SELECT 1 FROM training_profile p JOIN member m ON m.id = p.ownerId
               WHERE m.isOwner = 1 AND p.assessmentVersion > 0)""")
    fun observePersonalized(): Flow<Boolean>

    @Upsert
    suspend fun saveProfile(profile: TrainingProfileEntity)

    @Query("SELECT * FROM training_checkin WHERE ownerId = :ownerId AND localDate = :date")
    suspend fun checkin(ownerId: String, date: String): TrainingCheckinEntity?

    @Query(
        """SELECT * FROM training_checkin WHERE ownerId = :ownerId
           AND localDate BETWEEN :firstDate AND :lastDate ORDER BY localDate""",
    )
    suspend fun checkins(ownerId: String, firstDate: String, lastDate: String): List<TrainingCheckinEntity>

    @Upsert
    suspend fun saveCheckin(checkin: TrainingCheckinEntity)

    @Query("DELETE FROM training_checkin WHERE ownerId = :ownerId AND localDate = :date")
    suspend fun deleteCheckin(ownerId: String, date: String)

    @Query(
        """SELECT * FROM training_feedback WHERE ownerId = :ownerId AND sessionType = :sessionType
           AND sessionId = :sessionId AND (
              (:sessionType = 'cardio' AND EXISTS (SELECT 1 FROM exercise_session WHERE id = :sessionId))
           OR (:sessionType = 'strength' AND EXISTS (SELECT 1 FROM strength_workout_session WHERE id = :sessionId))
           )""",
    )
    suspend fun feedback(ownerId: String, sessionType: String, sessionId: String): TrainingFeedbackEntity?

    @Upsert
    suspend fun saveFeedback(feedback: TrainingFeedbackEntity)

    @Query("DELETE FROM training_feedback WHERE ownerId = :ownerId AND sessionType = :sessionType AND sessionId = :sessionId")
    suspend fun deleteFeedback(ownerId: String, sessionType: String, sessionId: String)

    // Anchor to the session, even if feedback is entered or edited days later.
    @Query(
        """
        SELECT f.* FROM exercise_session s JOIN training_feedback f ON f.sessionType = 'cardio' AND f.sessionId = s.id
         WHERE f.ownerId = :ownerId AND s.startedAt >= :start AND s.startedAt < :end
        UNION ALL
        SELECT f.* FROM strength_workout_session s JOIN training_feedback f ON f.sessionType = 'strength' AND f.sessionId = s.id
         WHERE f.ownerId = :ownerId AND s.startedAt >= :start AND s.startedAt < :end
        """,
    )
    suspend fun feedbackInRange(ownerId: String, start: Long, end: Long): List<TrainingFeedbackEntity>

    @Query(
        """
        SELECT f.* FROM training_feedback f JOIN exercise_session s ON s.id = f.sessionId
         WHERE f.ownerId = :ownerId AND f.sessionType = 'cardio' AND s.endedAt BETWEEN :start AND :end
        UNION ALL
        SELECT f.* FROM training_feedback f JOIN strength_workout_session s ON s.id = f.sessionId
         WHERE f.ownerId = :ownerId AND f.sessionType = 'strength' AND s.endedAt BETWEEN :start AND :end
        """,
    )
    suspend fun recentFeedback(ownerId: String, start: Long, end: Long): List<TrainingFeedbackEntity>

    @Query(
        """SELECT EXISTS(SELECT 1 FROM bp_reading WHERE memberId = :ownerId AND timestamp >= :start
           AND timestamp < :end AND (systolic >= :systolic OR diastolic >= :diastolic))""",
    )
    suspend fun elevatedDuring(
        ownerId: String, start: Long, end: Long, systolic: Int, diastolic: Int,
    ): Boolean

    @Query("SELECT * FROM exercise_session WHERE startedAt >= :start AND startedAt < :end ORDER BY startedAt DESC, id")
    suspend fun cardioSessions(start: Long, end: Long): List<ExerciseSessionEntity>

    @Query(
        """SELECT MAX(endedAt) FROM exercise_session WHERE startedAt < :start
           AND endedAt > startedAt AND endedAt <= :start AND activeDurationMillis BETWEEN 1 AND endedAt - startedAt""",
    )
    suspend fun previousCardioEnd(start: Long): Long?

    @Query(
        """SELECT MAX(endedAt) FROM strength_workout_session s WHERE s.startedAt < :start
           AND s.endedAt > s.startedAt AND s.endedAt <= :start
           AND EXISTS (SELECT 1 FROM set_log WHERE workoutSessionId = s.id AND isCompleted = 1 AND skipped = 0 AND reps > 0)""",
    )
    suspend fun previousStrengthEnd(start: Long): Long?

    @Transaction
    @Query(
        """SELECT * FROM coach_plan WHERE weekStart >= :start AND weekStart < :end
           ORDER BY weekStart DESC, generatedAt DESC, id DESC""",
    )
    suspend fun plansWithTasks(start: Long, end: Long): List<TrainingPlanWithTasks>

    @Query(
        """SELECT * FROM training_week WHERE ownerId = :ownerId AND weekStartLocalDate = :monday
           ORDER BY revision DESC""",
    )
    suspend fun revisions(ownerId: String, monday: String): List<TrainingWeekEntity>

    @Query(
        """UPDATE training_week SET statusRaw = 'superseded', hlcUpdatedAt = :hlc
           WHERE ownerId = :ownerId AND weekStartLocalDate = :monday AND statusRaw = 'accepted'""",
    )
    suspend fun supersedeActive(ownerId: String, monday: String, hlc: String)

    @Query(
        """SELECT * FROM training_week WHERE ownerId = :ownerId AND statusRaw IN ('accepted', 'completed')
           AND weekStartLocalDate BETWEEN :from AND :through ORDER BY weekStartLocalDate, revision DESC""",
    )
    suspend fun officialWeeks(ownerId: String, from: String, through: String): List<TrainingWeekEntity>

    @Query(
        """UPDATE training_week SET statusRaw = 'superseded', hlcUpdatedAt = :hlc
           WHERE ownerId = :ownerId AND weekStartLocalDate = :monday AND statusRaw = 'draft'""",
    )
    suspend fun supersedeDrafts(ownerId: String, monday: String, hlc: String)

    @Update
    suspend fun updateWeek(week: TrainingWeekEntity)

    @Insert
    suspend fun saveWeek(week: TrainingWeekEntity)

    @Insert
    suspend fun saveTasks(tasks: List<TrainingTaskDetailEntity>)

    @Query(
        """SELECT d.* FROM training_task_detail d JOIN training_week w ON w.id = d.trainingWeekId
           WHERE w.ownerId = :ownerId AND w.id = :weekId ORDER BY d.effectiveDate, d.taskId""",
    )
    suspend fun tasks(ownerId: String, weekId: String): List<TrainingTaskDetailEntity>

    @Query(
        """SELECT d.* FROM training_task_detail d JOIN training_week w ON d.trainingWeekId = w.id
           WHERE w.ownerId = :ownerId AND w.statusRaw IN ('accepted', 'completed')
             AND d.effectiveDate BETWEEN :firstDate AND :lastDate ORDER BY d.effectiveDate, d.taskId""",
    )
    suspend fun taskDetails(ownerId: String, firstDate: String, lastDate: String): List<TrainingTaskDetailEntity>

    @Query(
        """SELECT d.* FROM training_task_detail d JOIN training_week w ON d.trainingWeekId = w.id
           WHERE w.ownerId = :ownerId AND d.taskId = :taskId""",
    )
    suspend fun task(ownerId: String, taskId: String): TrainingTaskDetailEntity?

    @Update
    suspend fun updateTasks(tasks: List<TrainingTaskDetailEntity>)

    // Include orphaned links here so an edited/deleted workout can withdraw stale credit.
    @Query(
        """SELECT m.* FROM training_task_session m JOIN training_task_detail d ON m.taskId = d.taskId
           JOIN training_week w ON w.id = d.trainingWeekId WHERE w.ownerId = :ownerId
           AND w.statusRaw IN ('accepted', 'completed') AND d.effectiveDate BETWEEN :from AND :through
           ORDER BY m.createdAt, m.id""",
    )
    suspend fun allocations(ownerId: String, from: String, through: String): List<TrainingTaskSessionEntity>

    @Delete
    suspend fun removeAllocations(rows: List<TrainingTaskSessionEntity>)

    @Upsert
    suspend fun saveAllocations(rows: List<TrainingTaskSessionEntity>)

    @Query("UPDATE training_task_session SET taskId = :newId, hlcUpdatedAt = :hlc WHERE taskId = :oldId")
    suspend fun transferAllocations(oldId: String, newId: String, hlc: String)

    @Insert
    suspend fun link(match: TrainingTaskSessionEntity)

    @Query("""SELECT m.id FROM training_task_session m JOIN training_task_detail d ON m.taskId = d.taskId
               JOIN training_week w ON w.id = d.trainingWeekId WHERE w.ownerId = :ownerId
               AND m.sessionType = :sessionType AND m.sessionId = :sessionId""")
    suspend fun matchId(ownerId: String, sessionType: String, sessionId: String): String?

    @Query(
        """DELETE FROM training_task_session WHERE sessionType = :sessionType AND sessionId = :sessionId
           AND taskId IN (SELECT d.taskId FROM training_task_detail d JOIN training_week w ON w.id = d.trainingWeekId
                          WHERE w.ownerId = :ownerId)""",
    )
    suspend fun unlink(ownerId: String, sessionType: String, sessionId: String)

    @Query(
        """SELECT * FROM training_task_session m WHERE taskId = :taskId AND (
             (m.sessionType = 'cardio' AND EXISTS (SELECT 1 FROM exercise_session WHERE id = m.sessionId))
          OR (m.sessionType = 'strength' AND EXISTS (SELECT 1 FROM strength_workout_session WHERE id = m.sessionId))
           ) ORDER BY createdAt, id""",
    )
    suspend fun matches(taskId: String): List<TrainingTaskSessionEntity>
}
