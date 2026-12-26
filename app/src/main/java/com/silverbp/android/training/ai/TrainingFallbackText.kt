package com.silverbp.android.training.ai

import com.silverbp.android.R
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.InsightType
import com.silverbp.android.training.TrainingSafety
import kotlinx.serialization.Serializable

/**
 * Ground the vocabulary in this particular review. A model may compose and prioritize
 * supported observations, but an invented dose or medical claim cannot pass by evading
 * a keyword filter. Numeric details and day labels are always rendered by the UI.
 */
@Serializable
internal data class TrainingPhrases(
    val headlines: List<String>,
    val summaries: List<String>,
    val explanations: List<String>,
    val alternativeReasons: Map<String, String>,
)

internal object TrainingFallbackText {
    fun phrases(context: TrainingAnalysisContext, text: (Int) -> String): TrainingPhrases {
        val summary = context.summary
        val approved = context.approvedDecision
        val types = context.verifiedInsights.map { it.type }
        val headlines = buildList {
            add(when (context.trainingState) {
                "hold" -> R.string.training_gate_hold
                "deload" -> R.string.training_ai_reduce
                "returning" -> R.string.training_ai_return
                "assessing" -> R.string.training_ai_learning
                else -> if (AdjustmentKind.PROGRESS in listOf(approved.cardio, approved.strength))
                    R.string.training_ai_progress else R.string.training_ai_steady
            })
            add(R.string.training_ai_patterns)
        }
        val summaries = buildList {
            if (summary.due > 0 && summary.completed == summary.due) add(R.string.training_ai_met)
            summary.cardioWeeklyBaseline?.let {
                add(when {
                    summary.cardioMinutesLast7Days > it -> R.string.training_ai_above
                    summary.cardioMinutesLast7Days < it -> R.string.training_ai_below
                    else -> R.string.training_ai_same
                })
            }
            summary.strengthWeeklyBaseline?.let {
                add(when {
                    summary.strengthSetsLast7Days > it -> R.string.training_ai_sets_above
                    summary.strengthSetsLast7Days < it -> R.string.training_ai_sets_below
                    else -> R.string.training_ai_sets_same
                })
            }
            if (InsightType.HigherRpeOver45Min in types) add(R.string.training_ai_effort)
            if (InsightType.FatigueAfterStrength in types) add(R.string.training_ai_after)
            if (summary.rpeCoverage == null) add(R.string.training_ai_empty)
            else if (summary.rpeCoverage < 0.7) add(R.string.training_ai_partial)
            else add(R.string.training_ai_rated)
        }
        val explanations = buildList {
            for (reason in approved.reasonCodes) when (reason) {
                "budget" -> add(R.string.schedule_budget)
                "recovery" -> add(R.string.schedule_recovery)
                "no_routine" -> add(R.string.schedule_no_routine)
                "gentle" -> add(R.string.training_ai_gentle_reason)
            }
            if (context.trainingState == "returning") add(R.string.training_ai_return_reason)
            if (context.trainingState == "deload") add(R.string.training_ai_reduce_reason)
            if (InsightType.WeekdayCompletion in types) add(R.string.training_ai_day_tip)
            if (InsightType.ActivityCompletion in types) add(R.string.training_ai_activity_tip)
            if ((summary.rpeCoverage ?: 0.0) < 0.7) add(R.string.training_ai_rate_tip)
            add(R.string.training_ai_review_tip)
        }
        return TrainingPhrases(
            headlines.map(text), summaries.map(text), explanations.map(text),
            context.alternatives.associate { candidate ->
                candidate.id to text(when (candidate.id) {
                    "move" -> R.string.training_ai_move_reason
                    "shorten" -> R.string.training_ai_short_reason
                    else -> R.string.training_ai_walk_reason
                })
            },
        )
    }

    fun render(
        context: TrainingAnalysisContext,
        safety: TrainingSafety,
        text: (Int) -> String,
    ): TrainingResponse {
        val warning = safety.reasonRes ?: R.string.training_recovery_rest.takeIf { context.trainingState == "hold" }
        if (warning != null) return TrainingResponse(
            text(R.string.training_safety), text(warning), text(R.string.training_disclaimer), emptyList(), null,
        )
        val phrases = phrases(context, text)
        val choice = context.alternatives.firstOrNull()?.id
        val explanation = listOfNotNull(
            phrases.explanations.first(), choice?.let(phrases.alternativeReasons::get),
        ).joinToString(" ")
        return TrainingResponse(
            phrases.headlines.first(), phrases.summaries.first(), explanation,
            context.verifiedInsights.take(3).map { it.id }, choice,
        )
    }
}
