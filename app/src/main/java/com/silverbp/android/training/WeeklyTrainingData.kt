package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/** A light-only BP verdict permits a restricted proposal, never a progression. */
internal val TrainingSnapshot.canSchedule: Boolean
    get() = profile.assessmentVersion > 0 && profile.restrictionsRaw.isNullOrBlank() && safety.canSchedule &&
        (!report.safetyHold || safety == TrainingSafety.Caution)

interface WeeklyTrainingData {
    fun changes(): Flow<Unit>
    suspend fun load(): WeeklyOverview
    suspend fun generate(nextWeek: Boolean, preference: AdjustmentKind? = null): Boolean
    suspend fun accept(weekId: String): Boolean
    suspend fun revise(
        taskId: String,
        action: ScheduleAction,
        expected: TrainingTaskDetailEntity? = null,
    ): Boolean
    suspend fun preview(intent: TrainingIntent, expected: WeeklyOverview): TrainingPreview?
    suspend fun applyPreview(preview: TrainingPreview): Boolean
    suspend fun applyAlternative(alternative: TrainingAlternative, expected: WeeklyOverview): Boolean
    suspend fun respond(cardio: Boolean, accept: Boolean, expected: String?): Boolean
}

data class WeeklyOverview(
    val snapshot: TrainingSnapshot,
    val active: WeeklyPlan? = null,
    val draft: WeeklyPlan? = null,
    val next: WeeklyPlan? = null,
    val previous: WeeklyPlan? = null,
    val alternatives: Map<String, Map<ScheduleAction, TrainingTaskDetailEntity>> = emptyMap(),
    val rankedAlternatives: List<TrainingAlternative> = emptyList(),
)

/** The choice ID is an action code. The corresponding revision and task ID stay on this device. */
data class TrainingAlternative(
    val action: ScheduleAction,
    val taskId: String,
    val preview: TrainingTaskDetailEntity,
) {
    val id: String get() = action.name.lowercase()
}

/** Transient until explicitly accepted. No request text or model output is saved. */
class TrainingPreview internal constructor(
    val plan: WeeklyPlan,
    val intent: TrainingIntent,
    val before: WeeklyPlan,
    internal val expected: WeeklyOverview,
)

data class WeeklyPlan(
    val week: TrainingWeekEntity,
    val tasks: List<TrainingTaskDetailEntity>,
    val reasons: List<String> = emptyList(),
    val cardio: LoadAdjustment = LoadAdjustment(AdjustmentKind.MAINTAIN),
    val strength: LoadAdjustment = LoadAdjustment(AdjustmentKind.MAINTAIN),
) {
    val accepted get() = week.statusRaw == "accepted"
    val completed get() = tasks.count { it.statusRaw == "completed" }
    val total get() = tasks.count { it.countsForAdherence }
    val adherence get() = tasks.adherence()
    /** Recheck an early acceptance when fatigue or a long break changes the required dose. */
    internal fun needsReduction(snapshot: TrainingSnapshot, task: TrainingTaskDetailEntity): Boolean {
        if (task.statusRaw !in setOf("planned", "partial") || task.effectiveDate < snapshot.today.toString()) return false
        val aerobic = task.trainingTypeRaw == "cardio"
        val planned = if (aerobic) cardio else strength
        val latest = if (aerobic) snapshot.report.cardio else snapshot.report.strength
        // An advance confirmation may predate the final adherence and RPE of the previous week.
        if (planned.kind == AdjustmentKind.PROGRESS &&
            (!snapshot.profile.autoProgressionEnabled || latest.adjustment.kind != AdjustmentKind.PROGRESS)
        ) return true
        if (task.permittedBy(TrainingSafety.Caution) && (task.targetMinutes ?: 0) <= 10) return false
        return when (latest.adjustment.kind) {
            AdjustmentKind.RESTART -> planned.kind != AdjustmentKind.RESTART || planned.percent > latest.adjustment.percent
            AdjustmentKind.DELOAD -> planned.kind !in setOf(AdjustmentKind.RESTART, AdjustmentKind.DELOAD) ||
                planned.percent > latest.adjustment.percent
            else -> false
        }
    }

    fun due(today: LocalDate) = tasks.count { it.countsForAdherence && it.effectiveDate <= today.toString() }
    fun adherenceToDate(today: LocalDate) = tasks.filter { it.effectiveDate <= today.toString() }.adherence()
}

// Voluntary skips remain part of the commitment. Excused rest and superseded rows do not.
internal val TrainingTaskDetailEntity.countsForAdherence: Boolean
    get() = trainingTypeRaw in setOf("cardio", "strength") &&
        statusRaw in setOf("planned", "partial", "completed", "skipped") &&
        (statusRaw == "completed" || safetyReasonRaw?.startsWith("hold:") != true)

internal fun TrainingTaskDetailEntity.permittedBy(safety: TrainingSafety): Boolean =
    safety == TrainingSafety.Allow || (safety.canSchedule && trainingTypeRaw == "cardio" &&
        activityKindRaw == "walking" && intensityRaw == "light" && (targetRpeMax ?: 10) <= 3)

internal fun List<TrainingTaskDetailEntity>.adherence(): Double? {
    val eligible = filter { it.countsForAdherence }
    if (eligible.isEmpty()) return null
    return eligible.count { it.statusRaw == "completed" }.toDouble() / eligible.size
}
