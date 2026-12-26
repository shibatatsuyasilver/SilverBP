package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import java.time.LocalDate
import java.time.ZoneId

/**
 * Count scheduled times only inside the prescription interval that defined them.
 * A later edit can remove a slot entirely from the live schedule table. A pause
 * closes the previous interval without changing that interval's weekdays.
 */
internal fun weeklyMedicationTargets(
    weekStart: LocalDate,
    zone: ZoneId,
    liveSchedules: List<MedicationScheduleEntity>,
    revisions: List<MedicationRevisionEntity>,
    until: Long = Long.MAX_VALUE,
): List<MedicationTarget> {
    val weekFrom = weekStart.atStartOfDay(zone).toInstant().toEpochMilli()
    val weekUntil = minOf(until, weekStart.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli())
    val targets = mutableListOf<MedicationTarget>()
    fun add(slot: MedicationScheduleEntity, from: Long, end: Long) {
        if (!slot.enabled && slot.endedAt == null) return
        val stop = minOf(slot.endedAt ?: Long.MAX_VALUE, end)
        for (offset in 0L..6L) {
            val day = weekStart.plusDays(offset)
            if (!DayOfWeekMask.contains(slot.daysOfWeekMask, day.dayOfWeek)) continue
            val time = day.atTime(slot.hour.coerceIn(0, 23), slot.minute.coerceIn(0, 59))
            if (time.atZone(zone).toInstant().toEpochMilli() in from..<stop) {
                targets += MedicationTarget(day.atStartOfDay(zone).toInstant().toEpochMilli(), slot)
            }
        }
    }

    val byMedication = revisions.groupBy { it.medicationId }
    // Retain the v25 schedule-based progress calculation for unversioned rows.
    liveSchedules.filter { it.medicationId !in byMedication }.forEach { add(it, weekFrom, weekUntil) }
    for (history in byMedication.values) {
        val ordered = history.sortedWith(compareBy({ it.effectiveAt }, { it.recordedAt }, { it.hlcUpdatedAt }))
        for ((index, revision) in ordered.withIndex()) {
            // A backdated discontinuation also supersedes edits recorded after its effective date.
            if (revision.status == MedicationStatus.DISCONTINUED || revision.effectiveAt >= weekUntil) break
            if (revision.status != MedicationStatus.ACTIVE) continue
            val end = minOf(weekUntil, ordered.getOrNull(index + 1)?.effectiveAt ?: weekUntil)
            val start = maxOf(weekFrom, revision.effectiveAt, revision.startedAt ?: weekFrom)
            if (start < end) revision.schedules().forEach { add(it, start, end) }
        }
    }
    return targets
}

internal data class MedicationTarget(val dayStart: Long, val slot: MedicationScheduleEntity)

/** Do not credit prior legacy or discontinued doses toward other scheduled slots. */
internal fun List<MedicationTarget>.takenCount(doses: List<MedicationDoseEntity>): Int {
    val remaining = groupByTo(mutableMapOf()) { it.slot.medicationId to it.dayStart }
    return doses.count { log ->
        if (!log.taken) return@count false
        val day = remaining[log.medicationId to log.dayStart] ?: return@count false
        val index = day.indexOfFirst { target ->
            val slot = target.slot
            if (log.scheduleId != null) log.scheduleId == slot.id
            else log.scheduledHour == slot.hour && log.scheduledMinute == slot.minute
        }
        if (index < 0) return@count false
        // A legacy log at a shared time can satisfy at most one scheduled dose.
        day.removeAt(index)
        true
    }
}
