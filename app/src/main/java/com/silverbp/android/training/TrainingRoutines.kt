package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.TrainingStyle
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.StrengthWorkoutSession
import com.silverbp.android.strength.WorkoutTemplate
import kotlinx.serialization.json.Json

data class TrainingRoutine(
    val templateId: String?,
    val snapshot: String,
    val sets: Int,
    val minutes: Int,
    val progressPercent: Double = 0.0,
) {
    val progressed: Boolean get() = progressPercent > 0.0
}

/** F11 templates are inputs only. The accepted exercise list is itself a complete F11 plan. */
class TrainingRoutines(
    templates: List<WorkoutTemplate> = emptyList(),
    library: List<ExerciseCatalogItem> = StrengthSeed.items,
    history: List<StrengthWorkoutSession> = emptyList(),
) {
    private val catalog = library.associateBy { it.id }
    private val routines = templates.filter { it.isValid() && it.exercises.size >= 2 }
        .sortedWith(compareByDescending<WorkoutTemplate> { it.lastUsedAt }.thenBy { it.id })
    private val attempts: Map<String, List<List<SetLog>>> = history.filter { it.endedAt > it.startedAt }
        .sortedWith(compareByDescending<StrengthWorkoutSession> { it.endedAt }.thenBy { it.id })
        .distinctBy { it.id }
        .flatMap { workout ->
            workout.items.map { (exercise, sets) ->
                val completed = if (workout.difficulty == DifficultyFeedback.TooHard) emptyList()
                else sets.filter(StrengthVolumeCalculator::effective)
                exercise.id to completed
            }
        }.groupBy({ it.first }, { it.second })

    fun plan(
        profile: TrainingProfileEntity,
        level: ExperienceLevel,
        sets: Int,
        minutes: Int,
        ordinal: Int = 0,
        previous: TrainingTaskDetailEntity? = null,
        progressPercent: Double = 0.0,
        reducing: Boolean = false,
    ): TrainingRoutine? {
        if (minutes < 7 || sets < 2) return null
        val eligible = eligibleExercises(profile, level)
        val prior = PlannedWorkoutSnapshot.decode(previous?.exercisePlanJson)
        val keep = prior.size >= 2 && prior.all { it.exerciseId in eligible } &&
            prior.distinctBy { it.exerciseId }.size == prior.size
        val usable = routines.filter { template ->
            val pair = template.orderedExercises.take(2).map {
                it.copy(plannedSets = 1, restSeconds = it.restSeconds ?: template.defaultRestSeconds)
            }
            template.exercises.all { it.exerciseId in eligible } && seconds(pair) <= minutes * 60L
        }
        val chosen = if (keep || usable.isEmpty()) null else usable[ordinal.mod(usable.size)]
        val templateId = if (keep) previous?.workoutTemplateId else chosen?.id
        // With four exercises a one-rep step from nine stays below the advanced 3% limit.
        val initialReps = if (level == ExperienceLevel.Advanced && !reducing) 9 else 8
        val source = when {
            keep -> prior
            chosen != null -> chosen.orderedExercises
            else -> eligible.sortedWith(
                compareByDescending<String> { catalog[it]?.isFavorite == true }
                    .thenByDescending { attempts[it]?.firstOrNull()?.isNotEmpty() == true },
            ).take(4).map { id ->
                PlannedStrengthExercise(id = "coach:$id", exerciseId = id, plannedSets = 4, plannedReps = initialReps)
            }
        }
        val targets = source.mapIndexed { index, item ->
            val last = attempts[item.exerciseId]?.firstOrNull().orEmpty()
            val cap = when {
                profile.gentleMode -> 1
                last.isEmpty() || level == ExperienceLevel.Beginner -> 2
                level == ExperienceLevel.Intermediate -> 3
                else -> 4
            }
            val provenWeight = last.minOfOrNull { it.weightKg ?: 0.0 }?.takeIf { it in 0.01..1000.0 }
            val weight = when {
                profile.gentleMode || item.exerciseId in BODYWEIGHT || provenWeight == null -> null
                !keep && chosen == null -> provenWeight
                else -> item.plannedWeightKg?.coerceAtMost(provenWeight)
            }
            val reps = minOf(
                item.plannedReps, last.minOfOrNull { it.reps } ?: initialReps,
                if (profile.gentleMode) 6 else if (reducing) 8 else 12,
            )
            item.copy(
                templateId = templateId.orEmpty(), orderIndex = index, plannedSets = minOf(cap, item.plannedSets),
                plannedReps = reps, plannedWeightKg = weight,
                restSeconds = item.restSeconds ?: chosen?.defaultRestSeconds ?: 60,
            )
        }
        val sized = fit(targets, sets, minutes)
        if (sized.size < 2) return null

        // The weekly policy checks adherence, safety and RPE. Require comparable actual
        // sets as well. Never combine a change of exercises/sets with a second increase.
        val (result, increase) = if (profile.autoProgressionEnabled && !reducing && sized == prior &&
            progressPercent in 2.5..8.0
        ) progress(sized, progressPercent) else sized to 0.0
        return TrainingRoutine(
            templateId, PlannedWorkoutSnapshot.encode(result), result.sumOf { it.plannedSets },
            (seconds(result) + 59) / 60, increase,
        )
    }

    /** Reserve time for warming up and cooling down. Never cut rest to squeeze in extra sets. */
    private fun seconds(items: List<PlannedStrengthExercise>) = 180 + items.sumOf {
        it.plannedSets * (60 + maxOf(60, it.restSeconds ?: 60))
    }

    private fun fit(
        source: List<PlannedStrengthExercise>,
        sets: Int,
        minutes: Int,
    ): List<PlannedStrengthExercise> {
        val items = source.take(minOf(sets, (minutes - 3) / 2)).toMutableList()
        while (items.size >= 2 && (items.sumOf { it.plannedSets } > sets || seconds(items) > minutes * 60L)) {
            val index = items.indices.reversed().maxBy { items[it].plannedSets }
            val item = items[index]
            if (item.plannedSets == 1) items.removeAt(index)
            else items[index] = item.copy(plannedSets = item.plannedSets - 1)
        }
        return items
    }

    private fun progress(
        plan: List<PlannedStrengthExercise>,
        limit: Double,
    ): Pair<List<PlannedStrengthExercise>, Double> {
        fun proven(item: PlannedStrengthExercise, count: Int): Boolean {
            val recent = attempts[item.exerciseId].orEmpty().take(count)
            return recent.size == count && recent.all { sets ->
                sets.count {
                    it.reps >= item.plannedReps && (it.weightKg ?: 0.0) == (item.plannedWeightKg ?: 0.0)
                } >= item.plannedSets
            }
        }

        if (!plan.all { proven(it, 1) }) return plan to 0.0
        val total = plan.sumOf { it.plannedSets * it.plannedReps }
        for (item in plan.sortedBy { it.plannedReps }) {
            // F11 applies the same target to all sets of one exercise. Round down or hold.
            val increase = item.plannedSets * 100.0 / total
            if (item.plannedReps < 12 && increase in 2.5..limit) {
                return plan.map { if (it == item) it.copy(plannedReps = it.plannedReps + 1) else it } to increase
            }
        }
        if (plan.any { it.plannedReps < 12 }) return plan to 0.0
        val weighted = plan.map { item ->
            val kg = item.plannedWeightKg ?: return@map item
            // Only suggest a small load step after two full attempts at the rep ceiling.
            if (kg + 0.5 <= 1000 && 50.0 / kg in 2.5..limit && proven(item, 2)) {
                item.copy(plannedWeightKg = kg + 0.5)
            } else item
        }
        fun volume(moves: List<PlannedStrengthExercise>) = moves.sumOf {
            (it.plannedWeightKg ?: 0.0) * it.plannedReps * it.plannedSets
        }
        val baseline = volume(plan)
        if (baseline == 0.0) return plan to 0.0
        val increase = (volume(weighted) - baseline) * 100 / baseline
        return if (increase in 2.5..limit) weighted to increase else plan to 0.0
    }

    /** F11's catalog has no equipment column. Use known IDs and exclude unknown requirements. */
    internal fun eligibleExercises(profile: TrainingProfileEntity, level: ExperienceLevel): List<String> {
        val excluded = try {
            Json.decodeFromString<Set<String>>(profile.excludedExerciseIdsJson)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val equipment = runCatching { Json.decodeFromString<Set<String>>(profile.equipmentJson) }
            .getOrDefault(emptySet())
        val allowed = buildList {
            addAll(GENTLE)
            if (!profile.gentleMode) {
                add("st_crunch")
                if (level != ExperienceLevel.Beginner) add("st_push_up")
                if (profile.trainingStyleRaw != TrainingStyle.BodyWeight.raw) {
                    if ("dumbbell" in equipment || "gym" in equipment) addAll(DUMBBELL)
                    if ("gym" in equipment) {
                        addAll(GYM)
                        if (level != ExperienceLevel.Beginner) {
                            addAll(FAMILIAR_GYM.filter { attempts[it]?.firstOrNull()?.isNotEmpty() == true })
                        }
                    }
                }
            }
        }
        return allowed.filter { it in catalog && it !in excluded }
    }

    private companion object {
        val GENTLE = listOf("st_glute_bridge", "st_dead_bug", "st_calf_raise")
        val BODYWEIGHT = GENTLE + listOf("st_crunch", "st_push_up")
        val DUMBBELL = listOf("st_biceps_curl", "st_hammer_curl", "st_lateral_raise", "st_goblet_squat")
        val GYM = listOf(
            "st_seated_row", "st_leg_curl", "st_leg_extension", "st_lat_pulldown", "st_triceps_pushdown",
            "st_leg_press", "st_dumbbell_bench_press", "st_dumbbell_shoulder_press",
        )
        val FAMILIAR_GYM = listOf(
            "st_barbell_bench_press", "st_barbell_squat", "st_bent_over_row", "st_incline_dumbbell_press",
            "st_romanian_deadlift", "st_hip_thrust", "st_chest_fly", "st_face_pull",
        )
    }
}
