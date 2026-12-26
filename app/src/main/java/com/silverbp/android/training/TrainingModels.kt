package com.silverbp.android.training

import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.settings.ExperienceLevel
import java.time.LocalDate

/** All ratios (including adherence and coverage) use 0..1. Changes are signed percentages. */
data class TrainingReport(
    /** Twelve complete Monday–Sunday weeks, oldest first, followed by this partial week. */
    val weeks: List<TrainingWeekMetrics>,
    val cardio: ModalityReport,
    val strength: ModalityReport,
    /** Rolling seven days divided by the preceding four non-overlapping weeks. */
    val loadAcwr: Double?,
    val recoveryFlag: Boolean,
    val safetyHold: Boolean,
    val trends: TrainingTrends = TrainingTrends(),
)

data class TrainingWeekMetrics(
    val weekStart: LocalDate,
    val trainingDays: Int,
    val cardioMinutes: Double,
    val distanceMeters: Double,
    val distanceByKind: Map<ActivityKind, Double>,
    val cardioSessions: Int,
    val strengthSessions: Int,
    val effectiveSets: Int,
    val tonnageKg: Double?,
    val exercises: List<ExerciseVolume>,
    val muscleGroups: Map<String, Int>,
    val averageRpe: Double?,
    val rpeSessions: Int,
    /** Sum for sessions with known RPE only. Null if none were rated. */
    val loadAu: Double?,
    val cardioAdherence: Double?,
    val strengthAdherence: Double?,
    val strengthAdherenceFromTemplates: Boolean,
) {
    val sessions: Int get() = cardioSessions + strengthSessions
    val rpeCoverage: Double get() = if (sessions == 0) 0.0 else rpeSessions.toDouble() / sessions
}

data class ExerciseVolume(
    val exerciseId: String,
    val name: String,
    val effectiveSets: Int,
    val reps: Int,
    val tonnageKg: Double?,
    val skippedSets: Int,
)

enum class TrainingConfidence { LOW, MEDIUM, HIGH, LONG_TERM }
enum class AdjustmentKind { PROGRESS, MAINTAIN, DELOAD, RESTART, SAFETY_HOLD }

@kotlinx.serialization.Serializable
data class LoadAdjustment(val kind: AdjustmentKind, val percent: Double = 0.0)

data class ModalityReport(
    /** The confirmed level remains independent of estimates and safety restrictions. */
    val level: ExperienceLevel,
    val estimatedLevel: ExperienceLevel,
    val confidence: TrainingConfidence,
    val suggestedLevel: ExperienceLevel?,
    val adjustment: LoadAdjustment,
    /** Rolling active minutes for cardio, effective sets for strength. */
    val volumeAcwr: Double?,
    val weeklyChangePercent: Double?,
    val gapDays: Int?,
    val targetRpe: IntRange,
    /** Null on hold and for strength. Gentle mode shortens continuous cardio segments. */
    val segmentMinutes: Int?,
)
