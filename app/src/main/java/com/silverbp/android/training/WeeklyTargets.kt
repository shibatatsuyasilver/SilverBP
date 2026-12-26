package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.settings.ExperienceLevel.Advanced
import com.silverbp.android.settings.ExperienceLevel.Beginner
import com.silverbp.android.settings.ExperienceLevel.Intermediate
import com.silverbp.android.training.AdjustmentKind.DELOAD
import com.silverbp.android.training.AdjustmentKind.MAINTAIN
import com.silverbp.android.training.AdjustmentKind.PROGRESS
import com.silverbp.android.training.AdjustmentKind.RESTART
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Volume is active minutes for cardio, effective sets for strength. */
internal data class WeeklyTarget(
    val days: Int,
    val volume: Int,
    val sessionCap: Int,
    val baseline: Int,
    val previousDays: Int,
    val rpe: IntRange,
    val adjustment: LoadAdjustment,
) {
    fun remaining(usedDays: Int, usedVolume: Int) =
        copy(days = (days - usedDays).coerceAtLeast(0), volume = (volume - usedVolume).coerceAtLeast(0))
}

/** Translate F12.1's evidence-based decision into whole minutes or sets, never rounding a rise up. */
internal fun TrainingSnapshot.target(
    cardio: Boolean,
    prior: List<TrainingTaskDetailEntity>,
    allowRise: Boolean,
    returning: Boolean,
): WeeklyTarget {
    val modality = if (cardio) report.cardio else report.strength
    val light = !safety.canProgress
    val gentle = profile.gentleMode
    val level = modality.level
    fun tier(beginner: Int, intermediate: Int, advanced: Int): Int = when (level) {
        Beginner -> beginner
        Intermediate -> intermediate
        Advanced -> advanced
    }
    val suggestion = modality.adjustment
    val restart = suggestion.kind == RESTART
    val reduction = restart || suggestion.kind == DELOAD
    val weeks = report.weeks.dropLast(1)
    // The progression policy already checks RPE coverage, stability, adherence and load
    // spikes separately for each modality. Never use an improvement in one to offset fatigue.
    val canRise = allowRise && !light && suggestion.kind == PROGRESS &&
        suggestion.percent in 2.5..8.0 && profile.autoProgressionEnabled && !report.recoveryFlag &&
        listOf(report.cardio, report.strength).none { it.adjustment.kind in setOf(DELOAD, RESTART) } &&
        weeks.size >= 2 && weeks.takeLast(2).all {
            ((if (cardio) it.cardioAdherence else it.strengthAdherence) ?: 0.0) >= 0.85
        }

    val frequency = when {
        light -> if (cardio) 3 else 0
        gentle || restart -> if (cardio) 3 else 2
        cardio -> tier(3, 4, 5)
        else -> tier(2, 2, 3)
    }
    val initial = when {
        light || gentle -> if (cardio) 10 else 2
        restart -> if (cardio) 12 else 3
        cardio -> tier(12, 20, 25)
        else -> tier(3, 6, 8)
    }
    val ceiling = when {
        light -> 10
        gentle -> if (cardio) 15 else 3
        restart -> if (cardio) 15 else 4
        cardio -> tier(20, 40, 60)
        else -> tier(4, 8, 12)
    }
    val previous = prior.sumOf { (if (cardio) it.targetMinutes else it.targetSets) ?: 0 }
    val actual = weeks.map { if (cardio) it.cardioMinutes else it.effectiveSets.toDouble() }
        .filter { it > 0 }.takeLast(4)
    val baseline = when {
        previous > 0 -> previous
        actual.isNotEmpty() -> floor(actual.average()).toInt()
        else -> frequency * initial
    }
    val priorDays = when {
        previous > 0 -> prior.size
        actual.isNotEmpty() -> weeks.map { if (cardio) it.cardioSessions else it.strengthSessions }
            .filter { it > 0 }.takeLast(4).average().roundToInt()
        else -> frequency
    }.coerceIn(0, frequency)

    // First distribute the weekly work more consistently. Once that cadence is established,
    // extend duration. An intensity step is considered only at both ceilings (see generator).
    val days = if (cardio && canRise) minOf(priorDays + 1, frequency) else priorDays
    val target = when {
        // F12.1 holds restart for two weeks. Continue the introductory dose instead of
        // multiplying a second reduction into the first week's already-reduced target.
        restart && returning && previous > 0 -> previous
        // Whole sets matter at low volume. Rounding a six-set week to five would
        // only remove 17%. When no integer fits, err on the side of less work.
        suggestion.kind == DELOAD -> (baseline * (1.0 + suggestion.percent / 100)).roundToInt()
            .coerceAtLeast(ceil(baseline * 0.60).toInt())
            .coerceAtMost(floor(baseline * 0.80).toInt())
        reduction -> (baseline * (1.0 + suggestion.percent / 100)).roundToInt()
        cardio && canRise -> floor(baseline * (1.0 + suggestion.percent / 100)).toInt()
        else -> baseline
    }.coerceIn(0, days * ceiling)
    val rpe = when {
        gentle || restart || light -> 2..3
        reduction -> 2..4
        else -> modality.targetRpe.first..minOf(6, modality.targetRpe.last)
    }
    val change = if (canRise || reduction) suggestion else LoadAdjustment(MAINTAIN)
    // No catch-up. A week with fewer available days cannot concentrate missed sessions on one day.
    val minimum = if (cardio) 5 else 2
    val feasibleDays = minOf(days, target / minimum)
    val cap = minOf(ceiling, ceil(target.toDouble() / feasibleDays.coerceAtLeast(1)).toInt())
    return WeeklyTarget(feasibleDays, target, cap, baseline, priorDays, rpe, change)
}
