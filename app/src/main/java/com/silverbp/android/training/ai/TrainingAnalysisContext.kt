package com.silverbp.android.training.ai

import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.ScheduleAction
import com.silverbp.android.training.TrainingAlternative
import com.silverbp.android.training.TrainingConfidence
import com.silverbp.android.training.TrainingSnapshot
import com.silverbp.android.training.TrainingSummary
import com.silverbp.android.training.VerifiedInsight
import com.silverbp.android.training.WeeklyPlan
import java.time.LocalDate
import kotlinx.serialization.Serializable

/** The entire data contract for training narration. Never serialize the snapshot, plan or settings. */
@Serializable
internal data class TrainingAnalysisContext(
    val schemaVersion: Int,
    val experience: Experience,
    val trainingState: String,
    val dataConfidence: Confidence,
    val summary: TrainingSummary,
    val verifiedInsights: List<VerifiedInsight>,
    val approvedDecision: ApprovedDecision,
    val alternatives: List<Candidate>,
) {
    @Serializable data class Experience(val cardio: String, val strength: String)
    @Serializable data class Confidence(val cardio: TrainingConfidence, val strength: TrainingConfidence)
    @Serializable data class ApprovedDecision(
        val cardio: AdjustmentKind,
        val strength: AdjustmentKind,
        val cardioMinutes: Int?,
        val strengthSets: Int?,
        val maxRpe: Int?,
        val reasonCodes: List<String>,
    )
    @Serializable data class Candidate(
        val id: String,
        val originalActivity: String,
        val originalWeekday: Int,
        val originalMinutes: Int,
        val weekday: Int,
        val minutes: Int,
    )
}

/**
 * Only the SilverBP exercise/strength ledger, owner-entered ratings and scheduled commitments
 * feed these aggregates. hcRecordId in that ledger is a write receipt, not an imported workout.
 * No step, sleep, vitals, lifestyle report, profile text or note channel is attached, even locally.
 */
internal object TrainingContextBuilder {
    private val knownReasons = setOf("gentle", "progress_limited", "no_routine", "budget", "recovery", "revised")

    fun build(
        snapshot: TrainingSnapshot,
        plan: WeeklyPlan? = snapshot.currentPlan,
        alternatives: List<TrainingAlternative> = emptyList(),
    ): TrainingAnalysisContext {
        val report = snapshot.report
        val c = report.cardio
        val s = report.strength
        val hold = !snapshot.safety.canProgress || report.safetyHold
        val approved = plan?.takeIf { p ->
            !hold && p.week.ownerId == snapshot.profile.ownerId && p.tasks.none { p.needsReduction(snapshot, it) }
        }
        val cardio = if (hold) AdjustmentKind.SAFETY_HOLD else approved?.cardio?.kind ?: c.adjustment.kind
        val strength = if (hold) AdjustmentKind.SAFETY_HOLD else approved?.strength?.kind ?: s.adjustment.kind
        val state = when {
            hold -> "hold"
            cardio == AdjustmentKind.RESTART || strength == AdjustmentKind.RESTART -> "returning"
            cardio == AdjustmentKind.DELOAD || strength == AdjustmentKind.DELOAD -> "deload"
            c.confidence == TrainingConfidence.LOW && s.confidence == TrainingConfidence.LOW -> "assessing"
            else -> "normal"
        }
        val reasons = buildList {
            addAll(approved?.reasons.orEmpty().filter { it in knownReasons })
            add("cardio_${cardio.name.lowercase()}")
            add("strength_${strength.name.lowercase()}")
        }.distinct()
        val candidates = if (approved?.accepted != true) emptyList() else alternatives.mapNotNull { option ->
            if (option.action == ScheduleAction.SKIP || option.taskId != option.preview.taskId) return@mapNotNull null
            val task = approved.tasks.singleOrNull {
                it.taskId == option.taskId && !it.manualLocked && it.statusRaw == "planned"
            } ?: return@mapNotNull null
            val activity = if (task.trainingTypeRaw == "strength") "strength"
                else ActivityKind.entries.firstOrNull { it.raw == task.activityKindRaw }?.raw ?: return@mapNotNull null
            TrainingAnalysisContext.Candidate(
                option.id, activity, LocalDate.parse(task.effectiveDate).dayOfWeek.value,
                task.targetMinutes ?: return@mapNotNull null,
                LocalDate.parse(option.preview.effectiveDate).dayOfWeek.value,
                option.preview.targetMinutes ?: return@mapNotNull null,
            )
        }
        return TrainingAnalysisContext(
            1, TrainingAnalysisContext.Experience(c.level.raw, s.level.raw), state,
            TrainingAnalysisContext.Confidence(c.confidence, s.confidence),
            report.trends.summary, report.trends.insights,
            TrainingAnalysisContext.ApprovedDecision(
                cardio, strength, approved?.week?.cardioTargetMinutes, approved?.week?.strengthTargetSets,
                approved?.tasks?.filter { it.statusRaw == "planned" }?.mapNotNull { it.targetRpeMax }
                    ?.maxOrNull()?.takeIf { it in 1..6 }, reasons,
            ),
            candidates,
        )
    }
}
