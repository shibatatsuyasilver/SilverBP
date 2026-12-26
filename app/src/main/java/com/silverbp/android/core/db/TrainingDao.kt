package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert

data class TrainingPlanWithTasks(
    @Embedded val plan: CoachPlanEntity,
    @Relation(parentColumn = "id", entityColumn = "planId")
    val tasks: List<CoachTaskEntity>,
)

@Dao
interface TrainingDao {
    @Query("SELECT * FROM training_profile WHERE ownerId = :ownerId")
    suspend fun profile(ownerId: String): TrainingProfileEntity?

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
        """UPDATE training_week SET statusRaw = 'superseded'
           WHERE ownerId = :ownerId AND weekStartLocalDate = :monday AND statusRaw = 'accepted'""",
    )
    suspend fun supersedeActive(ownerId: String, monday: String)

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

    @Insert
    suspend fun link(match: TrainingTaskSessionEntity)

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
