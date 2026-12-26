package com.silverbp.android.core.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Existing sessions and qualitative feedback remain untouched. Never infer historical RPE. */
internal object Migration27To28 : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE training_profile (
                ownerId TEXT NOT NULL,
                id TEXT NOT NULL,
                cardioLevel TEXT NOT NULL,
                strengthLevel TEXT NOT NULL,
                cardioExperienceMonths INTEGER NOT NULL,
                strengthExperienceMonths INTEGER NOT NULL,
                cardioSelfLevel TEXT NOT NULL,
                strengthSelfLevel TEXT NOT NULL,
                cardioEstimatedLevel TEXT,
                strengthEstimatedLevel TEXT,
                cardioOverrideLevel TEXT,
                strengthOverrideLevel TEXT,
                pendingCardioLevel TEXT,
                pendingStrengthLevel TEXT,
                dismissedCardioLevel TEXT,
                dismissedStrengthLevel TEXT,
                levelChangedAt INTEGER,
                recentDaysPerWeek INTEGER NOT NULL,
                breakDays INTEGER NOT NULL,
                breakReportedAt INTEGER,
                goalRaw TEXT NOT NULL,
                trainingStyleRaw TEXT NOT NULL,
                availableDaysMask INTEGER NOT NULL,
                availableMinutes INTEGER NOT NULL,
                dailyTimeLimitsJson TEXT NOT NULL,
                preferredActivitiesJson TEXT NOT NULL,
                equipmentJson TEXT NOT NULL,
                excludedExerciseIdsJson TEXT NOT NULL,
                gentleMode INTEGER NOT NULL,
                autoProgressionEnabled INTEGER NOT NULL,
                restrictionsRaw TEXT,
                assessmentVersion INTEGER NOT NULL,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX index_training_profile_ownerId ON training_profile (ownerId)")
        db.execSQL(
            """
            CREATE TABLE training_feedback (
                sessionType TEXT NOT NULL,
                sessionId TEXT NOT NULL,
                id TEXT NOT NULL,
                sessionRpe INTEGER,
                difficultyRaw TEXT,
                fatigueLevel INTEGER,
                sorenessLevel INTEGER,
                discomfortReported INTEGER NOT NULL,
                painNotes TEXT,
                durationUsedMillis INTEGER,
                durationSourceRaw TEXT NOT NULL,
                ownerId TEXT NOT NULL,
                feedbackAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE UNIQUE INDEX index_training_feedback_sessionType_sessionId " +
                "ON training_feedback (sessionType, sessionId)",
        )
        db.execSQL(
            """
            CREATE TABLE training_week (
                id TEXT NOT NULL,
                ownerId TEXT NOT NULL,
                coachPlanId TEXT NOT NULL,
                weekStartLocalDate TEXT NOT NULL,
                zoneId TEXT NOT NULL,
                revision INTEGER NOT NULL,
                statusRaw TEXT NOT NULL,
                trainingStateRaw TEXT NOT NULL,
                adjustmentRaw TEXT NOT NULL,
                safetyStateRaw TEXT NOT NULL,
                cardioTargetMinutes INTEGER NOT NULL,
                strengthTargetSets INTEGER NOT NULL,
                targetLoadAu REAL,
                baselineSummaryJson TEXT NOT NULL,
                reasonCodesJson TEXT NOT NULL,
                ruleVersion INTEGER NOT NULL,
                acceptedAt INTEGER,
                createdAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE UNIQUE INDEX index_training_week_ownerId_weekStartLocalDate_revision " +
                "ON training_week (ownerId, weekStartLocalDate, revision)",
        )
        db.execSQL("CREATE INDEX index_training_week_coachPlanId ON training_week (coachPlanId)")
        db.execSQL(
            """
            CREATE TABLE training_task_detail (
                taskId TEXT NOT NULL,
                trainingWeekId TEXT NOT NULL,
                trainingTypeRaw TEXT NOT NULL,
                effectiveDate TEXT NOT NULL,
                statusRaw TEXT NOT NULL,
                activityKindRaw TEXT,
                workoutTemplateId TEXT,
                exercisePlanJson TEXT,
                targetMinutes INTEGER,
                targetSets INTEGER,
                targetRpeMin INTEGER,
                targetRpeMax INTEGER,
                targetLoadAu REAL,
                intensityRaw TEXT NOT NULL,
                completionPolicyRaw TEXT NOT NULL,
                manualLocked INTEGER NOT NULL,
                safetyReasonRaw TEXT,
                adjustmentReasonJson TEXT NOT NULL,
                updatedAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(taskId),
                FOREIGN KEY(trainingWeekId) REFERENCES training_week(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX index_training_task_detail_trainingWeekId_effectiveDate " +
                "ON training_task_detail (trainingWeekId, effectiveDate)",
        )
        db.execSQL(
            "CREATE INDEX index_training_task_detail_workoutTemplateId " +
                "ON training_task_detail (workoutTemplateId)",
        )
        db.execSQL(
            """
            CREATE TABLE training_task_session (
                taskId TEXT NOT NULL,
                sessionType TEXT NOT NULL,
                sessionId TEXT NOT NULL,
                id TEXT NOT NULL,
                matchedMinutes REAL,
                matchedSets INTEGER,
                matchSourceRaw TEXT NOT NULL,
                createdAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(id),
                FOREIGN KEY(taskId) REFERENCES training_task_detail(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX index_training_task_session_taskId ON training_task_session (taskId)")
        db.execSQL(
            "CREATE UNIQUE INDEX index_training_task_session_sessionType_sessionId " +
                "ON training_task_session (sessionType, sessionId)",
        )
        db.execSQL(
            """
            CREATE TABLE training_checkin (
                ownerId TEXT NOT NULL,
                localDate TEXT NOT NULL,
                zoneId TEXT NOT NULL,
                readinessRaw TEXT NOT NULL,
                id TEXT NOT NULL,
                fatigueLevel INTEGER,
                sorenessLevel INTEGER,
                sleepQualityRaw TEXT,
                updatedAt INTEGER NOT NULL,
                hlcUpdatedAt TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE UNIQUE INDEX index_training_checkin_ownerId_localDate " +
                "ON training_checkin (ownerId, localDate)",
        )

        // Only the device owner trains. Hydrate this unconfirmed draft from DataStore
        // on first use. An unconfirmed draft cannot authorize progression.
        db.execSQL(
            """
            INSERT INTO training_profile (
                id, ownerId, cardioLevel, strengthLevel, cardioExperienceMonths, strengthExperienceMonths,
                cardioSelfLevel, strengthSelfLevel, recentDaysPerWeek, breakDays, goalRaw, trainingStyleRaw,
                availableDaysMask, availableMinutes, dailyTimeLimitsJson, preferredActivitiesJson,
                equipmentJson, excludedExerciseIdsJson, gentleMode, autoProgressionEnabled,
                assessmentVersion, createdAt, updatedAt, hlcUpdatedAt
            )
            SELECT id, id, 'beginner', 'beginner', 0, 0, 'beginner', 'beginner', 0, 0,
                   'general_fitness', 'full_body', 21, 15, '{}', '[]', '[]', '[]', 0, 0, 0,
                   createdAt, updatedAt, '0'
              FROM member WHERE isOwner = 1 ORDER BY createdAt, id LIMIT 1
            """.trimIndent(),
        )
    }
}

internal val MIGRATION_27_28: Migration = Migration27To28
