package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.time.HealthDateRange
import java.time.DayOfWeek
import java.time.LocalDate

/** Half-open local wall-clock interval. 1440 means midnight at the end of the day. */
data class CoverageSlot(
    val startMinute: Int = 0,
    val endMinute: Int = 1440,
    val requiredCount: Int = 1,
    val context: MeasureContext? = null,
) {
    init {
        require(startMinute in 0 until endMinute && endMinute <= 1440)
        require(requiredCount > 0)
    }

    fun overlaps(other: CoverageSlot): Boolean =
        (context == null || other.context == null || context == other.context) &&
            startMinute < other.endMinute && other.startMinute < endMinute

    companion object {
        val MorningEvening = listOf(CoverageSlot(5 * 60, 12 * 60), CoverageSlot(17 * 60, 22 * 60))
    }
}

/** Editable for the current calendar session. One reading can satisfy at most one slot. */
data class CoveragePlan(
    val slots: List<CoverageSlot> = listOf(CoverageSlot()),
    val weekdays: Set<DayOfWeek> = DayOfWeek.values().toSet(),
    val excludedDates: Set<LocalDate> = emptySet(),
) {
    init {
        require(weekdays.isNotEmpty() && slots.isNotEmpty())
        slots.forEachIndexed { index, slot ->
            require((0 until index).none { slot.overlaps(slots[it]) })
        }
    }
}

data class MeasurementCoverageRule(
    val memberId: String,
    val measurementType: ReadingType,
    val range: HealthDateRange.Custom,
    val plan: CoveragePlan = CoveragePlan(),
) {
    init {
        require(memberId.isNotBlank())
        require(measurementType == ReadingType.Glucose || plan.slots.none { it.context != null })
    }
}

/** Detail rows are independent of the type, time and context filters used for scoring. */
data class MeasurementReadings(
    val bp: List<BpReading> = emptyList(),
    val glucose: List<GlucoseReading> = emptyList(),
    val weight: List<WeightReading> = emptyList(),
)

enum class CoverageStatus { Complete, Partial, NoRecord, NotDue, Excluded }

data class SlotCoverage(val slot: CoverageSlot, val count: Int, val due: Boolean) {
    val completed: Boolean get() = count >= slot.requiredCount
}

data class MeasurementDayCoverage(
    val date: LocalDate,
    val readings: MeasurementReadings,
    val slots: List<SlotCoverage>,
    val status: CoverageStatus,
) {
    val readingCount: Int = slots.sumOf { it.count }
    val expectedSlots = slots.filter { it.due }
    val completedSlots = expectedSlots.filter { it.completed }
    val missingSlots = expectedSlots.filterNot { it.completed }
}

/** Day counts include today. Slot counts only include intervals which have ended. */
data class CoverageSummary(
    val checkedDays: Int,
    val recordedDays: Int,
    val completeDays: Int,
    val dueSlots: Int,
    val completedSlots: Int,
) {
    val missingSlots: Int get() = dueSlots - completedSlots
    val recordRate: Double? get() = if (checkedDays == 0) null else recordedDays.toDouble() / checkedDays
    val completionRate: Double? get() = if (dueSlots == 0) null else completedSlots.toDouble() / dueSlots
}

data class MeasurementCoverage(
    val days: List<MeasurementDayCoverage>,
    val summary: CoverageSummary,
)
