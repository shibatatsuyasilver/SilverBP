package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.ExperienceLevel.Advanced
import com.silverbp.android.settings.ExperienceLevel.Beginner
import com.silverbp.android.settings.ExperienceLevel.Intermediate

/** A break affects starting volume independently of the user's experience. */
object TrainingProfileResolver {
    fun initialLevel(experienceMonths: Int, recentDaysPerWeek: Int): ExperienceLevel = when {
        recentDaysPerWeek !in 0..7 || experienceMonths < 3 -> Beginner
        experienceMonths < 12 -> Intermediate
        else -> Advanced
    }

    internal fun confidence(days: Long, activeWeeks: Int, coverage: Double): TrainingConfidence = when {
        days >= 84 && activeWeeks >= 10 && coverage >= MIN_COVERAGE -> TrainingConfidence.LONG_TERM
        days >= 28 && activeWeeks >= 4 && coverage >= MIN_COVERAGE -> TrainingConfidence.HIGH
        days >= 14 && activeWeeks >= 2 -> TrainingConfidence.MEDIUM
        else -> TrainingConfidence.LOW
    }

    /** Frequency includes inactive weeks so a brief surge does not look like a stable habit. */
    internal fun estimate(months: Int, weeks: List<TrainingEvidence>, target: IntRange): ExperienceLevel {
        val active = weeks.count { it.sessions > 0 }
        val total = weeks.sumOf { it.sessions }
        // A beginner's original "no experience" answer need not be edited after eight stable weeks.
        if (months < 3 || active < 6 || total < 24) {
            return if (stableHabit(weeks, target)) Intermediate else Beginner
        }
        val coverage = weeks.sumOf { it.ratings.size }.toDouble() / total
        val adherence = weeks.mapNotNull { it.adherence }
        // Repeated 0.85s can average a fraction of an ulp below the exact boundary.
        val average = adherence.average() + 1e-12
        return when {
            months >= 12 && active >= 10 && total >= 36 && coverage >= MIN_COVERAGE &&
                adherence.size >= 10 && average >= 0.85 -> Advanced
            coverage >= 0.50 && adherence.size >= 6 && average >= 0.70 -> Intermediate
            else -> Beginner
        }
    }

    private fun stableHabit(weeks: List<TrainingEvidence>, target: IntRange) =
        weeks.size >= 8 && weeks.takeLast(8).all { it.sessions >= 2 } &&
            weeks.takeLast(6).count { (it.adherence ?: 0.0) >= 0.80 && it.stable(target) } >= 5

    internal fun suggest(
        level: ExperienceLevel,
        estimate: ExperienceLevel,
        weeks: List<TrainingEvidence>,
        target: IntRange,
        adjustment: AdjustmentKind,
        dismissed: String?,
    ): ExperienceLevel? {
        if (adjustment == AdjustmentKind.SAFETY_HOLD || adjustment == AdjustmentKind.RESTART) return null
        // Three difficult weeks trigger a deload. Reassess only if the next valid week is also difficult.
        val suggestion = when {
            weeks.size >= 4 && weeks.takeLast(4).all { it.struggling(target) } ->
                if (level == Advanced) Intermediate else Beginner
            adjustment == AdjustmentKind.DELOAD -> null
            level == Beginner && estimate != Beginner && stableHabit(weeks, target) ->
                Intermediate
            level == Intermediate && estimate == Advanced && weeks.takeLast(2).all { it.stable(target) } ->
                Advanced
            else -> null
        }
        return suggestion?.takeUnless { it == level || it.raw == dismissed }
    }

    fun withSuggestions(profile: TrainingProfileEntity, report: TrainingReport): TrainingProfileEntity =
        profile.copy(
            cardioEstimatedLevel = report.cardio.estimatedLevel.raw,
            strengthEstimatedLevel = report.strength.estimatedLevel.raw,
            pendingCardioLevel = report.cardio.suggestedLevel?.raw,
            pendingStrengthLevel = report.strength.suggestedLevel?.raw,
        )

    /** Accept only the pending value, or remember the declined suggestion for this level. */
    fun respond(
        profile: TrainingProfileEntity,
        cardio: Boolean,
        accept: Boolean,
        nowMillis: Long,
    ): TrainingProfileEntity {
        val raw = if (cardio) profile.pendingCardioLevel else profile.pendingStrengthLevel
        val level = raw?.let(ExperienceLevel::fromRaw) ?: return profile
        return when {
            accept -> adjust(profile, cardio, level, nowMillis)
            cardio -> profile.copy(pendingCardioLevel = null, dismissedCardioLevel = raw, updatedAt = nowMillis)
            else -> profile.copy(pendingStrengthLevel = null, dismissedStrengthLevel = raw, updatedAt = nowMillis)
        }
    }

    fun adjust(
        profile: TrainingProfileEntity,
        cardio: Boolean,
        level: ExperienceLevel,
        nowMillis: Long,
    ): TrainingProfileEntity = if (cardio) {
        profile.copy(
            cardioLevel = level.raw, cardioOverrideLevel = level.raw,
            pendingCardioLevel = null, dismissedCardioLevel = null,
            levelChangedAt = nowMillis, updatedAt = nowMillis,
        )
    } else {
        profile.copy(
            strengthLevel = level.raw, strengthOverrideLevel = level.raw,
            pendingStrengthLevel = null, dismissedStrengthLevel = null,
            levelChangedAt = nowMillis, updatedAt = nowMillis,
        )
    }
}
