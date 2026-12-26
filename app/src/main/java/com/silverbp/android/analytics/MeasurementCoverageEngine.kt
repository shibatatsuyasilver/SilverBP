package com.silverbp.android.analytics

import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.search.ReadingType
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

/** Pure, date-driven coverage over one snapshot. Empty days are first-class results. */
object MeasurementCoverageEngine {
    fun evaluate(
        rule: MeasurementCoverageRule,
        readings: MeasurementReadings,
        clock: Clock,
    ): MeasurementCoverage {
        val now = ZonedDateTime.now(clock)
        return summarize(scoreDays(rule, readings, now), now.toLocalDate())
    }

    /** Score the union of the displayed month and review period once per snapshot. */
    internal fun scoreDays(
        rule: MeasurementCoverageRule,
        readings: MeasurementReadings,
        now: ZonedDateTime,
    ): List<MeasurementDayCoverage> {
        fun Instant.day() = atZone(now.zone).toLocalDate()
        val bp = readings.bp.asSequence().filter { it.memberId == rule.memberId }.groupBy { it.timestamp.day() }
        val glucose = readings.glucose.asSequence().filter { it.memberId == rule.memberId }.groupBy { it.timestamp.day() }
        val weight = readings.weight.asSequence().filter { it.memberId == rule.memberId }.groupBy { it.timestamp.day() }
        return (rule.range.start.toEpochDay()..rule.range.endInclusive.toEpochDay()).map { epochDay ->
            val date = LocalDate.ofEpochDay(epochDay)
            val rows = MeasurementReadings(bp[date].orEmpty(), glucose[date].orEmpty(), weight[date].orEmpty())
            if (date.dayOfWeek !in rule.plan.weekdays || date in rule.plan.excludedDates) {
                MeasurementDayCoverage(date, rows, emptyList(), CoverageStatus.Excluded)
            } else {
                val slots = scoreSlots(rule, date, rows, now)
                val status = when {
                    slots.all { it.completed } -> CoverageStatus.Complete
                    slots.any { it.count > 0 } -> CoverageStatus.Partial
                    slots.any { it.due } -> CoverageStatus.NoRecord
                    else -> CoverageStatus.NotDue
                }
                MeasurementDayCoverage(date, rows, slots, status)
            }
        }
    }

    internal fun summarize(days: List<MeasurementDayCoverage>, today: LocalDate): MeasurementCoverage {
        val checked = days.filter { it.date <= today && it.status != CoverageStatus.Excluded }
        val summary = CoverageSummary(
            checkedDays = checked.size,
            recordedDays = checked.count { it.readingCount > 0 },
            completeDays = checked.count { it.status == CoverageStatus.Complete },
            dueSlots = checked.sumOf { it.expectedSlots.size },
            completedSlots = checked.sumOf { it.completedSlots.size },
        )
        return MeasurementCoverage(days, summary)
    }

    private fun scoreSlots(
        rule: MeasurementCoverageRule,
        date: LocalDate,
        rows: MeasurementReadings,
        now: ZonedDateTime,
    ): List<SlotCoverage> {
        val slots = rule.plan.slots
        val counts = IntArray(slots.size)
        fun count(timestamp: Instant, context: MeasureContext? = null) {
            if (timestamp > now.toInstant()) return
            val minute = timestamp.atZone(now.zone).toLocalTime().toSecondOfDay() / 60
            val index = slots.indexOfFirst {
                minute in it.startMinute until it.endMinute && (it.context == null || it.context == context)
            }
            if (index >= 0) counts[index]++
        }
        when (rule.measurementType) {
            ReadingType.Bp -> rows.bp.forEach { count(it.timestamp) }
            ReadingType.Glucose -> rows.glucose.forEach { count(it.timestamp, it.measureContext) }
            ReadingType.Weight -> rows.weight.forEach { count(it.timestamp) }
        }
        return slots.mapIndexed { index, slot ->
            SlotCoverage(slot, counts[index], slot.isDue(date, now))
        }
    }

    private fun CoverageSlot.isDue(date: LocalDate, now: ZonedDateTime): Boolean {
        if (date != now.toLocalDate()) return date < now.toLocalDate()
        if (endMinute == 1440) return false
        val end = date.atStartOfDay().plusMinutes(endMinute.toLong())
        // Finish a skipped time at the spring jump, and a repeated time only after its second pass.
        val transition = now.zone.rules.getTransition(end)
        val deadline = if (transition?.isGap == true) transition.instant
        else end.atZone(now.zone).withLaterOffsetAtOverlap().toInstant()
        return now.toInstant() >= deadline
    }
}
