package com.silverbp.android.core.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Owner-only. Levels use ExperienceLevel.raw. Version zero is an unconfirmed questionnaire. */
@Entity(tableName = "training_profile", indices = [Index(value = ["ownerId"], unique = true)])
data class TrainingProfileEntity(
    val ownerId: String,
    @PrimaryKey val id: String = ownerId,
    val cardioLevel: String = "beginner",
    val strengthLevel: String = "beginner",
    val cardioExperienceMonths: Int = 0,
    val strengthExperienceMonths: Int = 0,
    val cardioSelfLevel: String = "beginner",
    val strengthSelfLevel: String = "beginner",
    val cardioEstimatedLevel: String? = null,
    val strengthEstimatedLevel: String? = null,
    val cardioOverrideLevel: String? = null,
    val strengthOverrideLevel: String? = null,
    val pendingCardioLevel: String? = null,
    val pendingStrengthLevel: String? = null,
    val dismissedCardioLevel: String? = null,
    val dismissedStrengthLevel: String? = null,
    val levelChangedAt: Long? = null,
    val recentDaysPerWeek: Int = 0,
    val breakDays: Int = 0,
    val breakReportedAt: Long? = null,
    val goalRaw: String = "general_fitness",
    val trainingStyleRaw: String = "full_body",
    /** Bit zero represents Monday. */
    val availableDaysMask: Int = 21,
    val availableMinutes: Int = 15,
    val dailyTimeLimitsJson: String = "{}",
    val preferredActivitiesJson: String = "[]",
    val equipmentJson: String = "[]",
    val excludedExerciseIdsJson: String = "[]",
    val gentleMode: Boolean = false,
    val autoProgressionEnabled: Boolean = false,
    val restrictionsRaw: String? = null,
    val assessmentVersion: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val hlcUpdatedAt: String = "0",
)

/**
 * Polymorphic reference to an owner-only workout. Use the pair for every lookup, and
 * join to live sessions when analysing so deleted workouts never contribute feedback.
 */
@Entity(
    tableName = "training_feedback",
    indices = [Index(value = ["sessionType", "sessionId"], unique = true)],
)
data class TrainingFeedbackEntity(
    val sessionType: String,
    val sessionId: String,
    @PrimaryKey val id: String = "$sessionType:$sessionId",
    val sessionRpe: Int? = null,
    val difficultyRaw: String? = null,
    val fatigueLevel: Int? = null,
    val sorenessLevel: Int? = null,
    val discomfortReported: Boolean = false,
    val painNotes: String? = null,
    val durationUsedMillis: Long? = null,
    val durationSourceRaw: String = if (sessionType == "cardio") "active" else "workout",
    /** Assigned on save. An owner change must not expose old pain notes on a reused session id. */
    val ownerId: String = "",
    val feedbackAt: Long = 0,
    val updatedAt: Long = 0,
    val hlcUpdatedAt: String = "0",
)

/**
 * Coach references are historical identifiers. A coach sync/replace or template deletion
 * must never cascade through an accepted week or its snapshots and session matches.
 */
@Entity(
    tableName = "training_week",
    indices = [
        Index(value = ["ownerId", "weekStartLocalDate", "revision"], unique = true),
        Index("coachPlanId"),
    ],
)
data class TrainingWeekEntity(
    @PrimaryKey val id: String,
    val ownerId: String,
    val coachPlanId: String,
    val weekStartLocalDate: String,
    val zoneId: String,
    val revision: Int,
    val statusRaw: String = "draft",
    val trainingStateRaw: String = "assessing",
    val adjustmentRaw: String = "maintain",
    /** Planning context only. Never grants permission to start or resume a workout. */
    val safetyStateRaw: String = "measure_first",
    val cardioTargetMinutes: Int = 0,
    val strengthTargetSets: Int = 0,
    val targetLoadAu: Double? = null,
    val baselineSummaryJson: String = "{}",
    val reasonCodesJson: String = "[]",
    val ruleVersion: Int = 1,
    val acceptedAt: Long? = null,
    val createdAt: Long,
    val hlcUpdatedAt: String = "0",
)

@Entity(
    tableName = "training_task_detail",
    foreignKeys = [
        ForeignKey(
            entity = TrainingWeekEntity::class,
            parentColumns = ["id"],
            childColumns = ["trainingWeekId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trainingWeekId", "effectiveDate"), Index("workoutTemplateId")],
)
data class TrainingTaskDetailEntity(
    @PrimaryKey val taskId: String,
    val trainingWeekId: String,
    val trainingTypeRaw: String,
    val effectiveDate: String,
    val statusRaw: String = "planned",
    val activityKindRaw: String? = null,
    val workoutTemplateId: String? = null,
    val exercisePlanJson: String? = null,
    val targetMinutes: Int? = null,
    val targetSets: Int? = null,
    val targetRpeMin: Int? = null,
    val targetRpeMax: Int? = null,
    val targetLoadAu: Double? = null,
    val intensityRaw: String = "light",
    val completionPolicyRaw: String = "volume",
    val manualLocked: Boolean = false,
    val safetyReasonRaw: String? = null,
    val adjustmentReasonJson: String = "[]",
    val updatedAt: Long,
    val hlcUpdatedAt: String = "0",
)

/** One workout may fulfil only one task. Multiple short workouts may fulfil the same task. */
@Entity(
    tableName = "training_task_session",
    foreignKeys = [
        ForeignKey(
            entity = TrainingTaskDetailEntity::class,
            parentColumns = ["taskId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("taskId"), Index(value = ["sessionType", "sessionId"], unique = true)],
)
data class TrainingTaskSessionEntity(
    val taskId: String,
    val sessionType: String,
    val sessionId: String,
    @PrimaryKey val id: String = "$sessionType:$sessionId",
    val matchedMinutes: Double? = null,
    val matchedSets: Int? = null,
    val matchSourceRaw: String,
    val createdAt: Long,
    val hlcUpdatedAt: String = "0",
)

@Entity(
    tableName = "training_checkin",
    indices = [Index(value = ["ownerId", "localDate"], unique = true)],
)
data class TrainingCheckinEntity(
    val ownerId: String,
    val localDate: String,
    val zoneId: String,
    val readinessRaw: String,
    @PrimaryKey val id: String = "$ownerId:$localDate",
    val fatigueLevel: Int? = null,
    val sorenessLevel: Int? = null,
    val sleepQualityRaw: String? = null,
    val updatedAt: Long = 0,
    val hlcUpdatedAt: String = "0",
)
