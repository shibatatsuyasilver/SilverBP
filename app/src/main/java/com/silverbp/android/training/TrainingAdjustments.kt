package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import java.time.LocalDate

/** A week can narrow the saved questionnaire. It cannot enable a day, extend a budget or lift a hold. */
internal fun TrainingSnapshot.constrained(limits: TrainingIntent?): TrainingSnapshot {
    if (limits == null) return this
    // Accepted week decisions may also arrive from another device.
    if (limits.action != "plan" || TrainingIntentParser.validate(limits) == null) {
        return copy(profile = profile.copy(availableDaysMask = 0))
    }
    val mask = limits.availableDays.fold(0) { bits, day -> bits or (1 shl (day - 1)) }
    return copy(profile = profile.copy(
        availableDaysMask = if (limits.availableDays.isEmpty()) profile.availableDaysMask else profile.availableDaysMask and mask,
        availableMinutes = minOf(profile.availableMinutes, limits.maxSessionMinutes ?: profile.availableMinutes),
        gentleMode = profile.gentleMode || limits.gentle,
    ))
}

/** Background suggestion writes can advance the profile timestamps without changing the assessment. */
internal fun WeekRevisions.matches(expected: WeeklyOverview, snapshot: TrainingSnapshot): Boolean {
    val old = expected.snapshot.profile
    return active == expected.active && draft == expected.draft && snapshot.canSchedule &&
        snapshot.copy(profile = snapshot.profile.copy(updatedAt = old.updatedAt, hlcUpdatedAt = old.hlcUpdatedAt)) ==
        expected.snapshot
}

/** Called twice, first for display and again from fresh history immediately before confirmation. */
internal fun WeekRevisions.preview(
    request: TrainingIntent,
    expected: WeeklyOverview,
    snapshot: TrainingSnapshot,
    history: TrainingHistory,
    routines: TrainingRoutines,
    now: Long,
): TrainingPreview? {
    if (!matches(expected, snapshot)) return null
    val intent = TrainingIntentParser.validate(request) ?: return null
    val base = active ?: draft ?: return null
    val decision = base.week.decision()
    val prior = decision?.limits
    val limits = if (intent.action == "plan") {
        intent.copy(
            availableDays = intent.availableDays.ifEmpty { prior?.availableDays.orEmpty() },
            maxSessionMinutes = intent.maxSessionMinutes ?: prior?.maxSessionMinutes,
            gentle = intent.gentle || prior?.gentle == true,
        )
    } else prior
    val preference = if (limits?.gentle == true) AdjustmentKind.DELOAD else decision?.preference
    val constrained = snapshot.constrained(limits).withPreference(preference)
    val generator = WeeklyScheduleGenerator(constrained, monday, history, routines)
    val schedule = if (intent.action == "plan") {
        val fresh = generator.generate(fixed(snapshot.today))
        if (fresh.tasks.none { it.statusRaw == "planned" && it.effectiveDate >= snapshot.today.toString() }) return null
        fresh
    } else {
        // An unaccepted draft must still be obtainable from the current evidence.
        if (active == null && !base.sameProposal(generator.generate())) return null
        val revised = generator.changeDay(base.tasks, intent, monday, snapshot.today) ?: return null
        WeeklySchedule(revised, (base.reasons + "revised").distinct(), base.cardio, base.strength)
    }
    if (schedule.adjustment == AdjustmentKind.SAFETY_HOLD) return null
    val plan = create(snapshot, schedule, preference, base.week.coachPlanId, now, accepted = false, limits = limits)
    if (!generator.canRevise(plan, plan.tasks)) return null
    return TrainingPreview(plan, intent, base, expected)
}

/** A named day covers its planned sessions. Without a date the request concerns the next session. */
private fun WeeklyScheduleGenerator.changeDay(
    tasks: List<TrainingTaskDetailEntity>,
    intent: TrainingIntent,
    monday: LocalDate,
    today: LocalDate,
): List<TrainingTaskDetailEntity>? {
    fun date(day: Int) = monday.plusDays(day - 1L).toString()
    val pending = tasks.filter { it.statusRaw == "planned" && it.effectiveDate >= today.toString() }
        .sortedWith(compareBy({ it.effectiveDate }, { it.trainingTypeRaw }))
    val source = if (intent.fromDay != null) {
        pending.filter { it.effectiveDate == date(intent.fromDay) }
    } else pending.take(1)
    if (source.isEmpty() || source.any { it.manualLocked }) return null
    if (intent.action == "skip") {
        var revised = tasks
        for (task in source) revised = revise(revised, task.taskId, ScheduleAction.SKIP) ?: return null
        return revised
    }

    val from = source.first().effectiveDate
    val target = intent.toDay?.let(::date)
        ?: alternatives(tasks, source.first().taskId)[ScheduleAction.MOVE]?.effectiveDate
        ?: return null
    if (target < today.toString() || target == from) return null
    val other = pending.filter { it.effectiveDate == target && intent.toDay != null }
    if (other.any { it.manualLocked }) return null
    val revised = tasks.map { task ->
        val destination = when (task) {
            in source -> target
            in other -> from
            else -> return@map task
        }
        task.copy(effectiveDate = destination, manualLocked = true, adjustmentReasonJson = """["move"]""")
    }
    return revised.sortedWith(compareBy({ it.effectiveDate }, { it.trainingTypeRaw }))
}

internal fun TrainingPreview.sameChangeAs(fresh: TrainingPreview): Boolean {
    val next = fresh.plan
    // A regenerated preview has a new local identity. Its limits and all visible decisions must match.
    return plan.week.copy(id = next.week.id, createdAt = next.week.createdAt) == next.week &&
        plan.sameProposal(WeeklySchedule(next.tasks, next.reasons, next.cardio, next.strength))
}
