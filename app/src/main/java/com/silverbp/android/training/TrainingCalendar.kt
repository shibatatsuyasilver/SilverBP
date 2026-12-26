package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.ceil

/** Partial and completed tasks reserve at least their planned dose. Extra work consumes spare time. */
private data class DayUsage(val minutes: Int = 0, val cardio: Int = 0, val sets: Int = 0)

internal data class WeeklySlots(
    val cardio: Map<LocalDate, Int> = emptyMap(),
    val strength: Map<LocalDate, Int> = emptyMap(),
)

/** Time limits in the v28 JSON map use ISO weekdays 1..7 and an optional "weekly" cap. */
internal class TrainingCalendar(
    private val snapshot: TrainingSnapshot,
    private val monday: LocalDate,
    history: TrainingHistory,
) {
    private val days = (0L..6L).map(monday::plusDays)
    private val profile = snapshot.profile
    private val limits = try {
        Json.decodeFromString<Map<String, Int>>(profile.dailyTimeLimitsJson)
    } catch (_: IllegalArgumentException) {
        mapOf("weekly" to 0) // A damaged setting is not an unlimited budget.
    }
    private val weekly = (limits["weekly"] ?: 7 * 1440).coerceIn(0, 7 * 1440)
    private val daily = days.associateWith { date ->
        val day = date.dayOfWeek.value
        val available = profile.availableDaysMask and (1 shl (day - 1)) != 0
        if (available && date >= snapshot.today) {
            minOf(profile.availableMinutes, limits[day.toString()] ?: 1440).coerceIn(0, 1440)
        } else 0
    }

    private val cardio = history.cardio.uniqueTrainingSessions().filter { it.trainingMillis > 0 }
        .groupBy { it.startedAt.atZone(snapshot.zone).toLocalDate() }
    private val strength = history.strength.distinctBy { it.id }.filter { session ->
        session.endedAt > session.startedAt && session.items.any { it.second.any(StrengthVolumeCalculator::effective) }
    }.groupBy { Instant.ofEpochMilli(it.startedAt).atZone(snapshot.zone).toLocalDate() }

    private val previousWeekdays = (cardio.keys + strength.keys)
        .filter { it < monday }.groupingBy { it.dayOfWeek }.eachCount()

    // F11 routines may be full-body. Reserve recovery for all major muscle groups, including
    // across a week boundary. Use elapsed hours so a 23-hour DST day cannot shorten recovery.
    private val outsideStrength = history.taskDetails.filter {
        it.trainingTypeRaw == "strength" && it.statusRaw !in inactive
    }.map { LocalDate.parse(it.effectiveDate) }.filterNot { it in days }

    private val adjacentStrength = (outsideStrength + strength.keys).filter {
        it in monday.minusDays(2)..monday.plusDays(8)
    }

    private fun recovered(first: LocalDate, second: LocalDate): Boolean =
        abs(Duration.between(first.atStartOfDay(snapshot.zone), second.atStartOfDay(snapshot.zone)).toHours()) >= 48

    private val observed = days.associateWith { date ->
        val active = ceil(cardio[date].orEmpty().sumOf { it.trainingMillis } / 60_000.0).toInt()
        val workouts = strength[date].orEmpty()
        val minutes = ceil(workouts.sumOf { it.endedAt - it.startedAt } / 60_000.0).toInt()
        val sets = workouts.sumOf { workout -> workout.items.sumOf { it.second.count(StrengthVolumeCalculator::effective) } }
        DayUsage(active + minutes, active, sets)
    }

    inner class Remaining(private val fixed: List<TrainingTaskDetailEntity>) {
        private val active = fixed.filterNot { it.statusRaw in inactive }
        private val reserved = active.groupBy { LocalDate.parse(it.effectiveDate) }
        private val usage = days.associateWith { date ->
            val tasks = reserved[date].orEmpty()
            val observedToday = observed.getValue(date)
            val (credited, pending) = tasks.partition { it.statusRaw == "completed" || it.statusRaw == "partial" }
            fun consumed(value: (TrainingTaskDetailEntity) -> Int, actual: Int) =
                maxOf(actual, credited.sumOf(value)) + pending.sumOf(value)
            DayUsage(
                consumed({ it.targetMinutes ?: 0 }, observedToday.minutes),
                consumed({ if (it.trainingTypeRaw == "cardio") it.targetMinutes ?: 0 else 0 }, observedToday.cardio),
                consumed({ it.targetSets ?: 0 }, observedToday.sets),
            )
        }
        private val occupied = usage.filterValues { it.minutes > 0 }.keys
        private val strengthDates = adjacentStrength + reserved.filterValues { tasks ->
            tasks.any { it.trainingTypeRaw == "strength" }
        }.keys
        val minutes = (weekly - usage.values.sumOf { it.minutes }).coerceAtLeast(0)
        val free = days.associateWith { (daily.getValue(it) - usage.getValue(it).minutes).coerceIn(0, minutes) }

        // Count skipped sessions against the original quota. Regeneration must not move them
        // to another day or quietly redistribute their volume onto the remaining sessions.
        private val skipped = fixed.filter { it.statusRaw == "skipped" }
        val cardioMinutes = usage.values.sumOf { it.cardio } +
            skipped.filter { it.trainingTypeRaw == "cardio" }.sumOf { it.targetMinutes ?: 0 }
        val sets = usage.values.sumOf { it.sets } + skipped.sumOf { it.targetSets ?: 0 }
        val cardioDays = usage.values.count { it.cardio > 0 } + skipped.count { it.trainingTypeRaw == "cardio" }
        val strengthDays = usage.values.count { it.sets > 0 } + skipped.count { it.trainingTypeRaw == "strength" }

        private fun freeDates(type: String) = days.filter { day ->
            fixed.none { it.effectiveDate == day.toString() && it.trainingTypeRaw == type } &&
                if (type == "strength") {
                    free.getValue(day) >= 7 && strengthDates.all { recovered(it, day) }
                } else {
                    free.getValue(day) >= 5 && day !in cardio
                }
        }

        private val walks by lazy { freeDates("cardio") }
        private val lifts by lazy { freeDates("strength") }

        fun fits(task: TrainingTaskDetailEntity, date: LocalDate, maxDays: Int = 6): Boolean {
            val dates = if (task.trainingTypeRaw == "strength") lifts else walks
            return date in dates && (occupied + date).size <= minOf(6, maxDays) &&
                (task.targetMinutes ?: 0) in 1..free.getValue(date)
        }

        /**
         * A week has only 128 day subsets. Compare feasible placements explicitly, so an
         * early greedy placement cannot strand the only pair of nonconsecutive strength days.
         */
        fun allocate(walk: WeeklyTarget, lift: WeeklyTarget, maxDays: Int): WeeklySlots {
            val walkDays = walks.subsets(walk.days)
            val liftDays = lifts.subsets(lift.days).filter { dates ->
                dates.zipWithNext().all { (a, b) -> recovered(a, b) }
            }
            val liftFirst = profile.goalRaw in setOf("strength", "hypertrophy") ||
                profile.trainingStyleRaw == "strength_focus"
            var best = WeeklySlots()
            var bestScore = 0.0
            for (s in liftDays) for (c in walkDays) {
                val dates = (occupied + s + c).sorted()
                if (dates.size > maxDays || minutes < 7 * s.size + 5 * c.size) continue
                // Each set costs two minutes including rest. Reserve warm-up and cool-down,
                // plus at least one short walk on any shared day, before allocating extra sets.
                val setCaps = s.associateWith { day ->
                    minOf(lift.sessionCap, (free.getValue(day) - 3 - if (day in c) 5 else 0) / 2)
                }
                if (setCaps.values.any { it < 2 }) continue
                val maxSets = minOf(lift.volume, setCaps.values.sum(), (minutes - 3 * s.size - 5 * c.size) / 2)
                val spacing = dates.zipWithNext().count { (a, b) -> b > a.plusDays(1) }
                val familiarity = dates.sumOf { previousWeekdays[it.dayOfWeek] ?: 0 }
                val regularity = 0.01 * (s.size + c.size) + 0.001 * dates.size +
                    0.0001 * spacing + 0.000001 * familiarity
                for (count in 2 * s.size..maxSets) {
                    val sets = distribute(count, setCaps)
                    val walkCaps = c.associateWith { day ->
                        val cost = sets[day]?.let { 3 + 2 * it } ?: 0
                        minOf(walk.sessionCap, free.getValue(day) - cost)
                    }
                    val duration = minOf(walk.volume, minutes - 3 * s.size - 2 * count, walkCaps.values.sum())
                    if (duration < 5 * c.size) continue
                    val walkShare = duration.toDouble() / walk.volume.coerceAtLeast(1)
                    val liftShare = count.toDouble() / lift.volume.coerceAtLeast(1)
                    // Favour a balanced share of both budgets. Break ties by regularity and
                    // spacing, then the earlier weekday mask (stable enumeration order).
                    val balance = minOf(walkShare, liftShare)
                    val emphasis = if (liftFirst) liftShare else walkShare
                    val score = walkShare + liftShare + balance + 0.1 * emphasis + regularity
                    if (score > bestScore) {
                        bestScore = score
                        best = WeeklySlots(distribute(duration, walkCaps), sets)
                    }
                }
            }
            return best
        }
    }

    private companion object {
        val inactive = setOf("skipped", "cancelled", "safety_hold")

        fun List<LocalDate>.subsets(limit: Int): List<List<LocalDate>> =
            (0 until (1 shl size)).filter { Integer.bitCount(it) <= limit }.map { mask ->
                filterIndexed { index, _ -> mask and (1 shl index) != 0 }
            }

        /** Equal shares with surplus passed from short days to longer days. */
        fun distribute(total: Int, caps: Map<LocalDate, Int>): Map<LocalDate, Int> {
            var left = total
            var days = caps.size
            return caps.keys.sortedBy { caps[it] }.associateWith { day ->
                val share = minOf(caps.getValue(day), (left + days - 1) / days)
                days--
                left -= share
                share
            }
        }
    }
}
