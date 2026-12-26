package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.ActivityKind
import java.time.LocalDate
import kotlin.math.round
import kotlinx.serialization.Serializable

/** Already deduplicated, effective SilverBP sessions. Zero sets denotes cardio. */
internal data class TrainingObservation(val date: LocalDate, val duration: Long, val sets: Int, val rpe: Int?)

@Serializable
data class TrainingSummary(
    val cardioMinutesLast7Days: Double = 0.0,
    val cardioWeeklyBaseline: Double? = null,
    val strengthSetsLast7Days: Int = 0,
    val strengthWeeklyBaseline: Double? = null,
    val completed: Int = 0,
    val due: Int = 0,
    val averageSessionRpe: Double? = null,
    val rpeCoverage: Double? = null,
)

@Serializable
enum class InsightType { WeekdayCompletion, ActivityCompletion, HigherRpeOver45Min, FatigueAfterStrength }

/** Counts retain the denominator. For effort comparisons, count and total are the two sample sizes. */
@Serializable
@ConsistentCopyVisibility
data class VerifiedInsight internal constructor(
    val id: String,
    val type: InsightType,
    val count: Int,
    val total: Int,
    val weekday: Int? = null,
    val activity: String? = null,
    val longAverageRpe: Double? = null,
    val shortAverageRpe: Double? = null,
)

data class TrainingTrends(
    val summary: TrainingSummary = TrainingSummary(),
    val insights: List<VerifiedInsight> = emptyList(),
) {
    internal companion object {
        private fun Double.rounded() = round(this * 100) / 100

        fun calculate(
            today: LocalDate,
            sessions: List<TrainingObservation>,
            tasks: List<TrainingTaskDetailEntity>,
            checkins: List<TrainingCheckinEntity>,
        ): TrainingTrends {
            val recent = sessions.filter { it.date in today.minusDays(6)..today }
            val eligible = tasks.distinctBy { it.taskId }.filter { it.countsForAdherence }
            val due = eligible.filter { it.effectiveDate in today.minusDays(6).toString()..today.toString() }
            val ratings = recent.mapNotNull { it.rpe }
            // Same 35-day minimum and four non-overlapping weeks as the volume ratios.
            fun baseline(cardio: Boolean): Double? {
                val mode = sessions.filter { (it.sets == 0) == cardio }
                if (mode.none { it.date <= today.minusDays(34) }) return null
                return (1L..4L).map { week ->
                    val end = today.minusWeeks(week)
                    val group = mode.filter { it.date in end.minusDays(6)..end }
                    if (group.isEmpty()) return null
                    if (cardio) group.sumOf { it.duration } / 60_000.0 else group.sumOf { it.sets }.toDouble()
                }.average().rounded()
            }
            val summary = TrainingSummary(
                cardioMinutesLast7Days = (recent.filter { it.sets == 0 }.sumOf { it.duration } / 60_000.0).rounded(),
                cardioWeeklyBaseline = baseline(true),
                strengthSetsLast7Days = recent.sumOf { it.sets },
                strengthWeeklyBaseline = baseline(false),
                completed = due.count { it.statusRaw == "completed" },
                due = due.size,
                averageSessionRpe = ratings.takeIf { it.isNotEmpty() }?.average()?.rounded(),
                rpeCoverage = recent.takeIf { it.isNotEmpty() }?.let { (ratings.size.toDouble() / it.size).rounded() },
            )

            // Use eight finished weeks' worth of dates for patterns. Today's open tasks aren't misses.
            val start = today.minusWeeks(8)
            val past = eligible.filter { it.effectiveDate >= start.toString() && it.effectiveDate < today.toString() }
            val facts = mutableListOf<VerifiedInsight>()
            fun completion(group: List<TrainingTaskDetailEntity>, weekday: Int? = null, activity: String? = null) =
                VerifiedInsight(
                    if (weekday != null) "weekday_$weekday" else "activity_$activity",
                    if (weekday != null) InsightType.WeekdayCompletion else InsightType.ActivityCompletion,
                    group.count { it.statusRaw == "completed" }, group.size, weekday, activity,
                )
            fun extremes(groups: List<VerifiedInsight>) {
                val sorted = groups.filter { it.total >= 3 }.sortedWith(
                    compareByDescending<VerifiedInsight> { it.count.toDouble() / it.total }
                        .thenByDescending { it.total }.thenBy { it.id },
                )
                val best = sorted.firstOrNull() ?: return
                facts += best
                val last = sorted.last()
                if (best.count.toDouble() / best.total - last.count.toDouble() / last.total >= 0.25) facts += last
            }
            extremes(past.groupBy { LocalDate.parse(it.effectiveDate).dayOfWeek.value }
                .map { (day, group) -> completion(group, weekday = day) })
            extremes(past.groupBy { task ->
                if (task.trainingTypeRaw == "strength") "strength"
                else ActivityKind.entries.firstOrNull { it.raw == task.activityKindRaw }?.raw
            }.mapNotNull { (kind, group) -> kind?.let { completion(group, activity = it) } })

            val window = sessions.filter { it.date >= start && it.date < today }
            val (long, short) = window.filter { it.rpe != null }.partition { it.duration > 45 * 60_000L }
            if (long.size >= 3 && short.size >= 3) {
                val high = long.mapNotNull { it.rpe }.average()
                val low = short.mapNotNull { it.rpe }.average()
                if (high - low >= 1) facts += VerifiedInsight(
                    "effort", InsightType.HigherRpeOver45Min, long.size, short.size,
                    longAverageRpe = high.rounded(), shortAverageRpe = low.rounded(),
                )
            }
            val afterStrength = window.filter { it.sets > 0 }.mapTo(mutableSetOf()) { it.date.plusDays(1).toString() }
            val fatigue = checkins.distinctBy { it.localDate }.filter { it.localDate in afterStrength }
                .mapNotNull { it.fatigueLevel?.takeIf { value -> value in 0..10 } }
            val tired = fatigue.count { it >= 6 }
            if (fatigue.size >= 3 && tired * 2 >= fatigue.size) {
                facts += VerifiedInsight("recovery", InsightType.FatigueAfterStrength, tired, fatigue.size)
            }
            return TrainingTrends(summary, facts)
        }
    }
}
