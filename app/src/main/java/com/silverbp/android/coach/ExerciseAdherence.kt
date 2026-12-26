package com.silverbp.android.coach

import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

val CoachTask.effectiveDayOffset get() = movedDayOffset ?: dayOffset

fun CoachPlan.startDate(zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(weekStartMillis).atZone(zone).toLocalDate()

fun CoachPlan.tasksOn(date: LocalDate, zone: ZoneId): List<CoachTask> {
    val offset = date.toEpochDay() - startDate(zone).toEpochDay()
    return tasks.distinctBy { it.id }.filter {
        !it.skipped && it.effectiveDayOffset in 0..6 && it.effectiveDayOffset.toLong() == offset
    }
}

/** Resolve same-day collisions identically on Coach, the exercise hub and reminders. */
fun CoachPlan.exerciseForDay(date: LocalDate, zone: ZoneId, credits: List<ExerciseCredit>): CoachTask? {
    val scheduled = tasksOn(date, zone).filter { it.module == LifestyleModule.Exercise }
    val todaysCredits = credits.filter { it.task in scheduled }
    return scheduled.firstOrNull { it.safetyHold }
        ?: todaysCredits.firstOrNull { !it.completed }?.task
        ?: todaysCredits.lastOrNull()?.task
        ?: scheduled.firstOrNull()
}

data class ExerciseCredit(val task: CoachTask, val activeMillis: Long) {
    val achievedMinutes get() = (activeMillis / 60_000).toInt()
    val completed get() = activeMillis >= checkNotNull(task.targetValue) * 60_000 * 0.8
}

/**
 * Reconstruct adherence from actual sessions even if Coach was never opened that day.
 * A moved task can share a day with another. Assign each whole session once, in order,
 * until a task reaches 80%. Never split surplus minutes across two completions.
 */
fun CoachPlan.cardioCredits(
    sessions: List<ExerciseSession>,
    through: LocalDate,
    zone: ZoneId,
): List<ExerciseCredit> {
    val start = startDate(zone)
    val byDay = sessions.uniqueTrainingSessions().filter { it.trainingMillis > 0 }
        .groupBy { it.startedAt.atZone(zone).toLocalDate() }
    return (0L..6L).flatMap { offset ->
        val date = start.plusDays(offset)
        if (date > through) return@flatMap emptyList()
        val available = byDay[date].orEmpty()
            .sortedWith(compareBy({ it.startedAt }, { it.id })).iterator()
        tasksOn(date, zone)
            .filter {
                it.module == LifestyleModule.Exercise && !it.safetyHold &&
                    it.intensity != TaskIntensity.Rest && it.targetUnit == "min" &&
                    it.targetValue?.let { value -> value.isFinite() && value > 0 } == true
            }
            .sortedWith(compareBy({ it.dayOffset }, { it.id }))
            .map { task ->
                var credit = ExerciseCredit(task, 0L)
                while (!credit.completed && available.hasNext()) {
                    credit = credit.copy(activeMillis = credit.activeMillis + available.next().trainingMillis)
                }
                credit
            }
    }
}
