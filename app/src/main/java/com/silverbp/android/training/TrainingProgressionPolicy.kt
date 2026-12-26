package com.silverbp.android.training

import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.ExperienceLevel.Advanced
import com.silverbp.android.settings.ExperienceLevel.Beginner
import com.silverbp.android.settings.ExperienceLevel.Intermediate

/** One completed Monday–Sunday week, scoped to one training modality. */
internal data class TrainingEvidence(
    val sessions: Int,
    val adherence: Double?,
    val ratings: List<Int>,
    val tooHard: Int,
    val fatigue: Boolean,
) {
    val coverage: Double get() = if (sessions == 0) 0.0 else ratings.size.toDouble() / sessions

    fun stable(target: IntRange) = coverage >= MIN_COVERAGE && ratings.all { it in target } &&
        !fatigue && tooHard == 0

    fun struggling(target: IntRange) = sessions > 0 &&
        ((adherence != null && adherence < 0.60) || tooHard >= 2 || fatigue ||
            ratings.count { it > target.last } >= 2)
}

internal const val MIN_COVERAGE = 0.70

/** The caller supplies the current safety decision. No level, override or history can grant clearance. */
internal object TrainingProgressionPolicy {
    fun target(level: ExperienceLevel, cardio: Boolean, gentle: Boolean): IntRange = when {
        gentle -> 2..3
        level == Beginner -> 2..4
        level == Intermediate -> 3..5
        cardio -> 3..6
        else -> 4..6
    }

    fun decide(
        level: ExperienceLevel,
        gentle: Boolean,
        safetyClear: Boolean,
        autoProgression: Boolean,
        recovery: Boolean,
        gapDays: Int?,
        completeWeeks: List<TrainingEvidence>,
        target: IntRange,
        recentEffortInRange: Boolean,
        volumeAcwr: Double?,
        loadAcwr: Double?,
        weeklyChangePercent: Double?,
    ): LoadAdjustment {
        if (!safetyClear) return LoadAdjustment(AdjustmentKind.SAFETY_HOLD)
        val restart = when {
            gapDays == null || gapDays <= 7 -> 0.0
            gapDays <= 14 -> if (gentle) 20.0 else 15.0
            gapDays <= 28 -> if (gentle) 40.0 else 35.0
            gapDays <= 56 -> if (gentle) 50.0 else 45.0
            else -> if (gentle) 60.0 else 50.0
        }
        val deload = when (level) {
            Beginner -> 25.0
            Intermediate -> 30.0
            Advanced -> 35.0
        }
        val strained = completeWeeks.takeLast(3).let { weeks ->
            weeks.size == 3 && weeks.all { it.struggling(target) }
        }
        if ((recovery || strained) && deload >= restart) return LoadAdjustment(AdjustmentKind.DELOAD, -deload)
        if (restart > 0.0) return LoadAdjustment(AdjustmentKind.RESTART, -restart)

        // A low ratio never invites catch-up. Missing or non-comparable baselines also rule out a rise.
        val stableWeeks = if (gentle) 3 else 2
        val canIncrease = autoProgression && recentEffortInRange &&
            volumeAcwr != null && volumeAcwr >= 0.70 && volumeAcwr < 1.25 &&
            loadAcwr != null && loadAcwr >= 0.70 && loadAcwr < 1.25 &&
            weeklyChangePercent != null && weeklyChangePercent < 25.0 &&
            completeWeeks.size >= stableWeeks && completeWeeks.takeLast(stableWeeks).all {
                it.adherence != null && it.adherence >= 0.85 && it.stable(target)
            }
        if (!canIncrease) return LoadAdjustment(AdjustmentKind.MAINTAIN)
        val increase = when {
            gentle -> 2.5
            level == Advanced -> 3.0
            else -> 5.0
        }
        return LoadAdjustment(AdjustmentKind.PROGRESS, increase)
    }
}
