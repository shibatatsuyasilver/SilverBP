package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.training.AdjustmentKind.DELOAD
import com.silverbp.android.training.AdjustmentKind.MAINTAIN
import com.silverbp.android.training.AdjustmentKind.PROGRESS
import com.silverbp.android.training.AdjustmentKind.RESTART
import com.silverbp.android.training.AdjustmentKind.SAFETY_HOLD
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class ScheduleAction { MOVE, SHORTEN, WALK, SKIP }

data class WeeklySchedule(
    val tasks: List<TrainingTaskDetailEntity>,
    val reasons: List<String>,
    val cardio: LoadAdjustment,
    val strength: LoadAdjustment,
) {
    val adjustment: AdjustmentKind
        get() = listOf(SAFETY_HOLD, RESTART, DELOAD, PROGRESS, MAINTAIN)
            .first { it == cardio.kind || it == strength.kind }
}

/**
 * Deterministic proposal only. Storage assigns revision-specific ids and timestamps.
 * The safety snapshot constrains the proposal but never authorizes a workout.
 */
class WeeklyScheduleGenerator(
    private val snapshot: TrainingSnapshot,
    private val monday: LocalDate,
    history: TrainingHistory,
    private val routines: TrainingRoutines = TrainingRoutines(history = history.strength),
) {
    init { require(monday.dayOfWeek == DayOfWeek.MONDAY) }

    private val calendar = TrainingCalendar(snapshot, monday, history)
    private val profile = snapshot.profile
    private val safety = snapshot.safety
    private val light = !safety.canProgress
    private val allowed = snapshot.canSchedule
    private val recent = history.officialWeeks.filter {
        it.weekStartLocalDate in monday.minusWeeks(2).toString()..monday.minusDays(1).toString()
    }
    private val returning = recent.any {
        it.weekStartLocalDate == monday.minusWeeks(1).toString() && it.adjustmentRaw == "restart"
    }
    private val previous = history.taskDetails.filter {
        it.effectiveDate in monday.minusWeeks(1).toString()..monday.minusDays(1).toString() &&
            it.statusRaw in setOf("planned", "completed", "partial", "skipped")
    }.sortedWith(compareBy({ it.effectiveDate }, { it.taskId }))
    private val priorCardio = previous.filter { it.trainingTypeRaw == "cardio" }
    private val priorStrength = previous.filter { it.trainingTypeRaw == "strength" }
    private val maxDays = when {
        light || profile.gentleMode -> 3
        else -> when (maxOf(snapshot.report.cardio.level, snapshot.report.strength.level)) {
            ExperienceLevel.Beginner -> 3
            ExperienceLevel.Intermediate -> 5
            ExperienceLevel.Advanced -> 6
        }
    }

    private val availableExercises by lazy { routines.eligibleExercises(profile, snapshot.report.strength.level) }
    private val weekdayCompletion by lazy {
        snapshot.report.trends.insights.filter { it.weekday != null && it.total > 0 }
            .associate { it.weekday to it.count.toDouble() / it.total }
    }

    internal fun compatible(task: TrainingTaskDetailEntity): Boolean {
        val level = if (task.trainingTypeRaw == "cardio") snapshot.report.cardio else snapshot.report.strength
        if ((task.targetRpeMax ?: 10) > level.targetRpe.last) return false
        if (profile.gentleMode && (task.targetRpeMax ?: 10) > 3) return false
        return when (task.trainingTypeRaw) {
            "cardio" -> activities.any { it.raw == task.activityKindRaw }
            "strength" -> {
                val moves = PlannedWorkoutSnapshot.decode(task.exercisePlanJson)
                moves.size >= 2 && moves.all { it.exerciseId in availableExercises } &&
                    moves.sumOf { it.plannedSets } == task.targetSets
            }
            else -> false
        }
    }

    /** Check again just before acceptance, including locked tasks and intervening workouts. */
    fun feasible(tasks: List<TrainingTaskDetailEntity>): Boolean = allowed && tasks.all { task ->
        val date = LocalDate.parse(task.effectiveDate)
        date in monday..monday.plusDays(6) && (date < snapshot.today || task.statusRaw != "planned" ||
            (task.permittedBy(safety) && compatible(task) && calendar.Remaining(tasks - task).fits(task, date, maxDays)))
    }

    fun generate(fixed: List<TrainingTaskDetailEntity> = emptyList()): WeeklySchedule =
        propose(fixed, allowCardioRise = true)

    private fun propose(fixed: List<TrainingTaskDetailEntity>, allowCardioRise: Boolean): WeeklySchedule {
        if (!allowed) {
            val hold = LoadAdjustment(SAFETY_HOLD)
            return WeeklySchedule(fixed, listOf("safety"), hold, hold)
        }
        val reasons = linkedSetOf<String>()
        if (profile.gentleMode) reasons += "gentle"
        if (light) reasons += "light"
        if (!allowCardioRise) reasons += "progress_limited"
        if (!feasible(fixed)) {
            val pending = fixed.filter { it.statusRaw == "planned" && it.effectiveDate >= snapshot.today.toString() }
            reasons += when {
                pending.any { !it.permittedBy(safety) } -> "safety"
                pending.any { !compatible(it) } -> "no_routine"
                else -> "budget"
            }
        }
        val remaining = calendar.Remaining(fixed)
        val canRise = fixed.isEmpty() && remaining.cardioMinutes == 0 && remaining.sets == 0 &&
            recent.none { it.adjustmentRaw in setOf("deload", "restart", "safety_hold") || it.trainingStateRaw == "recovery" }
        val walk = snapshot.target(true, priorCardio, canRise && allowCardioRise, returning)
        val lift = snapshot.target(false, priorStrength, canRise, returning)
        val cardio = walk.remaining(remaining.cardioDays, remaining.cardioMinutes)
        val strength = if (lift.volume > remaining.sets && availableExercises.size < 2) {
            // Don't reserve the last usable day for an impossible routine.
            reasons += "no_routine"
            lift.copy(days = 0, volume = 0)
        } else lift.remaining(remaining.strengthDays, remaining.sets)
        val slots = remaining.allocate(cardio, strength, maxDays)
        if (slots.cardio.values.sum() < cardio.volume || slots.strength.values.sum() < strength.volume) {
            reasons += "budget"
        }
        if (slots.strength.size < strength.days) reasons += "recovery"

        val walks = slots.cardio.toSortedMap().entries.mapIndexed { index, (date, minutes) ->
            val prior = priorCardio.getOrNull(index)
            val kind = activity(walk, prior)
            val upper = when {
                light || profile.gentleMode || walk.adjustment.kind in setOf(DELOAD, RESTART) -> walk.rpe.last
                else -> (prior?.targetRpeMax ?: (walk.rpe.last - 1)).coerceIn(walk.rpe)
            }
            task(date, "cardio", minutes, walk.rpe.first..upper, kind)
        }
        val (cardioTasks, cardioChange) = progressCardio(walks, walk)
            ?: return propose(fixed, allowCardioRise = false)

        fun strengthPlans(progress: Double): List<Pair<LocalDate, TrainingRoutine>> {
            // A template can specify longer rests. Use spare time without touching the
            // allocation for later days, and never shorten rest to fit a time limit.
            var spare = remaining.minutes - slots.cardio.values.sum() - slots.strength.values.sumOf { 3 + 2 * it }
            return slots.strength.toSortedMap().entries.mapIndexedNotNull { index, (date, sets) ->
                val reserved = 3 + sets * 2
                val available = remaining.free.getValue(date) - (slots.cardio[date] ?: 0)
                val routine = routines.plan(
                    profile, snapshot.report.strength.level, sets, minOf(available, reserved + spare), index,
                    priorStrength.getOrNull(index), progress,
                    reducing = lift.adjustment.kind in setOf(DELOAD, RESTART),
                )
                spare += reserved - (routine?.minutes ?: 0)
                if (routine == null || routine.sets < sets) reasons += "no_routine"
                routine?.let { date to it }
            }
        }
        var strengthChange = lift.adjustment
        var plans = strengthPlans(strengthChange.percent)
        if (strengthChange.kind == PROGRESS && (plans.isEmpty() || plans.size != priorStrength.size ||
                plans.sumOf { it.second.sets } != lift.baseline || plans.any { !it.second.progressed })
        ) {
            // Partial increments could fall below the weekly minimum. Keep technique work
            // unchanged until every session has comparable evidence and room to progress.
            plans = strengthPlans(0.0)
            strengthChange = LoadAdjustment(MAINTAIN)
            reasons += "progress_limited"
        }
        if (strengthChange.kind == PROGRESS) {
            strengthChange = LoadAdjustment(PROGRESS, plans.map { it.second.progressPercent }.average())
        }
        val lifts = plans.map { (date, routine) ->
            task(date, "strength", routine.minutes, lift.rpe).copy(
                targetSets = routine.sets,
                workoutTemplateId = routine.templateId,
                exercisePlanJson = routine.snapshot,
            )
        }
        return WeeklySchedule(
            (fixed + cardioTasks + lifts).sortedWith(compareBy({ it.effectiveDate }, { it.trainingTypeRaw })),
            reasons.toList(), cardioChange, strengthChange,
        )
    }

    private val preferences = runCatching { Json.decodeFromString<List<String>>(profile.preferredActivitiesJson) }
        .getOrDefault(emptyList())
    private val activities = ActivityKind.entries.filter { kind ->
        kind.isGpsTrackable && (kind != ActivityKind.Running ||
            (snapshot.report.cardio.level == ExperienceLevel.Advanced &&
                snapshot.report.weeks.any { kind in it.distanceByKind }))
    }

    private fun activity(target: WeeklyTarget, prior: TrainingTaskDetailEntity?): ActivityKind {
        if (light || profile.gentleMode || target.adjustment.kind in setOf(DELOAD, RESTART)) return ActivityKind.Walking
        return activities.find { it.raw == prior?.activityKindRaw } ?: activities.find { it.raw in preferences }
            ?: ActivityKind.Walking
    }

    private fun task(
        date: LocalDate,
        type: String,
        minutes: Int,
        rpe: IntRange,
        kind: ActivityKind? = null,
    ) = TrainingTaskDetailEntity(
        taskId = "$type:$date", trainingWeekId = "", effectiveDate = date.toString(), trainingTypeRaw = type,
        activityKindRaw = kind?.raw, targetMinutes = minutes, targetRpeMin = rpe.first, targetRpeMax = rpe.last,
        intensityRaw = if (rpe.last <= 3 && (kind == ActivityKind.Walking || kind == null)) "light" else "moderate",
        targetLoadAu = minutes.toDouble() * rpe.last, safetyReasonRaw = if (light) safety.name else null, updatedAt = 0,
    )

    private fun progressCardio(
        walks: List<TrainingTaskDetailEntity>,
        target: WeeklyTarget,
    ): Pair<List<TrainingTaskDetailEntity>, LoadAdjustment>? {
        if (target.adjustment.kind != PROGRESS) return walks to target.adjustment
        val minutes = walks.sumOf { it.targetMinutes ?: 0 }
        val increase = (minutes - target.baseline) * 100.0 / target.baseline
        if (walks.size == target.days && increase in 2.5..target.adjustment.percent) {
            return walks to LoadAdjustment(PROGRESS, increase)
        }
        // Only at stable frequency and duration, change one session's RPE ceiling.
        // Bound the weekly change in RPE-minutes and never prescribe above the level cap.
        if (minutes == target.baseline && walks.size == target.days && walks.size == target.previousDays &&
            walks.size == priorCardio.size && !profile.gentleMode &&
            snapshot.report.cardio.level != ExperienceLevel.Beginner
        ) {
            val load = walks.sumOf { it.targetLoadAu ?: 0.0 }
            val previousLoad = priorCardio.sumOf { (it.targetMinutes ?: 0) * (it.targetRpeMax ?: 0) }
            if (load != previousLoad.toDouble() || load <= 0) return null
            val ceiling = if (snapshot.report.cardio.level == ExperienceLevel.Advanced) 5.0 else 8.0
            for ((index, walk) in walks.withIndex()) {
                val upper = (walk.targetRpeMax ?: continue) + 1
                val duration = walk.targetMinutes ?: continue
                val percent = duration * 100.0 / load
                if (upper <= target.rpe.last && percent in 2.5..ceiling) {
                    val changed = walk.copy(targetRpeMax = upper, intensityRaw = "moderate", targetLoadAu = duration.toDouble() * upper)
                    return walks.toMutableList().apply { set(index, changed) } to LoadAdjustment(PROGRESS, percent)
                }
            }
        }
        // Re-run without a rise. Even sub-minimum increments and a change in cadence
        // require a feasible proposal, not just a changed label on a scaled-back plan.
        return null
    }

    fun alternatives(
        tasks: List<TrainingTaskDetailEntity>,
        taskId: String,
    ): Map<ScheduleAction, TrainingTaskDetailEntity> {
        val old = tasks.singleOrNull { it.taskId == taskId && it.statusRaw == "planned" } ?: return emptyMap()
        val date = LocalDate.parse(old.effectiveDate)
        val remaining = calendar.Remaining(tasks - old)
        val minutes = old.targetMinutes ?: return emptyMap()
        return buildMap {
            fun offer(action: ScheduleAction, task: TrainingTaskDetailEntity) {
                val day = LocalDate.parse(task.effectiveDate)
                if (action != ScheduleAction.SKIP && !remaining.fits(task, day, maxDays)) return
                put(action, task.copy(
                    manualLocked = true,
                    safetyReasonRaw = task.safetyReasonRaw?.takeUnless { it.startsWith("hold:") && action != ScheduleAction.SKIP },
                    adjustmentReasonJson = Json.encodeToString(listOf(action.name.lowercase())),
                ))
            }
            offer(ScheduleAction.SKIP, old.copy(statusRaw = "skipped"))
            if (!allowed) return@buildMap
            val easyWalk = old.permittedBy(TrainingSafety.Caution)
            if (old.permittedBy(safety) && compatible(old)) {
                (0L..6L).map(monday::plusDays).filter { it > date && remaining.fits(old, it, maxDays) }
                    .maxByOrNull { weekdayCompletion[it.dayOfWeek.value] ?: 0.5 }?.let {
                        offer(ScheduleAction.MOVE, old.copy(effectiveDate = it.toString()))
                    }
                if (date >= snapshot.today && minutes > 5) {
                    if (old.trainingTypeRaw == "strength") {
                        val sets = old.targetSets ?: 0
                        if (sets > 2) routines.plan(
                            profile, snapshot.report.strength.level, maxOf(2, sets * 2 / 3),
                            minutes - 1, previous = old, reducing = true,
                        )?.let { routine ->
                            offer(ScheduleAction.SHORTEN, old.withMinutes(routine.minutes).copy(
                                exercisePlanJson = routine.snapshot, workoutTemplateId = routine.templateId,
                                targetSets = routine.sets,
                            ))
                        }
                    } else {
                        offer(ScheduleAction.SHORTEN, old.withMinutes(maxOf(5, minOf(15, minutes * 2 / 3))))
                    }
                }
            }
            if (date >= snapshot.today && (!easyWalk || minutes > 10)) {
                offer(ScheduleAction.WALK, task(date, "cardio", minOf(10, minutes), 2..3, ActivityKind.Walking).copy(
                    taskId = old.taskId, trainingWeekId = old.trainingWeekId, updatedAt = old.updatedAt,
                ))
            }
        }
    }

    fun revise(
        tasks: List<TrainingTaskDetailEntity>,
        taskId: String,
        action: ScheduleAction,
    ): List<TrainingTaskDetailEntity>? {
        val changed = alternatives(tasks, taskId)[action] ?: return null
        return tasks.map { if (it.taskId == taskId) changed else it }
    }

    /** Consider the resulting week, including all other tasks, before offering an AI-ranked edit. */
    internal fun rankedAlternatives(
        plan: WeeklyPlan,
        options: Map<String, Map<ScheduleAction, TrainingTaskDetailEntity>>,
    ): List<TrainingAlternative> {
        if (!allowed || !plan.accepted) return emptyList()
        val upcoming = plan.tasks.filter {
            !it.manualLocked && it.statusRaw == "planned" && it.effectiveDate >= snapshot.today.toString()
        }.sortedWith(compareBy({ it.effectiveDate }, { it.trainingTypeRaw }))
        return listOf(ScheduleAction.MOVE, ScheduleAction.SHORTEN, ScheduleAction.WALK).mapNotNull { action ->
            upcoming.firstNotNullOfOrNull { task ->
                val change = options[task.taskId]?.get(action) ?: return@firstNotNullOfOrNull null
                val revised = (plan.tasks - task) + change
                if (!canRevise(plan, revised)) null else TrainingAlternative(action, task.taskId, change)
            }
        }
    }

    internal fun canRevise(plan: WeeklyPlan, revised: List<TrainingTaskDetailEntity>): Boolean =
        feasible(revised) && revised.none { plan.needsReduction(snapshot, it) } &&
            (!light || (plan.cardio.kind != PROGRESS && plan.strength.kind != PROGRESS &&
                revised.none { it.statusRaw == "planned" && it.effectiveDate >= snapshot.today.toString() &&
                    (it.targetMinutes ?: 0) > 10 }))

    private fun TrainingTaskDetailEntity.withMinutes(minutes: Int) =
        copy(targetMinutes = minutes, targetLoadAu = targetRpeMax?.let { it.toDouble() * minutes })
}
