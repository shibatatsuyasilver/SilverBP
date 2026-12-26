package com.silverbp.android.core.search

import com.silverbp.android.core.Arm
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.time.HealthDateRange

enum class ReadingType { Bp, Glucose, Weight }

/** Inclusive bounds in storage units. Either end can be left open. */
data class ValueRange(val min: Double? = null, val max: Double? = null) {
    init {
        require(min == null || (min.isFinite() && min >= 0))
        require(max == null || (max.isFinite() && max >= 0))
        require(min == null || max == null || min <= max)
    }

    val isActive: Boolean get() = min != null || max != null
}

/** The editable, history-only conditions. An empty option set means any option. */
data class ReadingCriteria(
    val types: Set<ReadingType> = ReadingType.entries.toSet(),
    val arms: Set<Arm> = emptySet(),
    val postures: Set<Posture> = emptySet(),
    val beforeMedication: Boolean? = null,
    val irregularHeartbeat: Boolean? = null,
    val glucoseContexts: Set<MeasureContext> = emptySet(),
    val systolic: ValueRange = ValueRange(),
    val diastolic: ValueRange = ValueRange(),
    val pulse: ValueRange = ValueRange(),
    val glucoseMgdl: ValueRange = ValueRange(),
    val weightKg: ValueRange = ValueRange(),
) {
    /** Discard hidden fields when applying the sheet or changing the type selection. */
    fun normalized(): ReadingCriteria {
        val bp = ReadingType.Bp in types
        val glucose = ReadingType.Glucose in types
        return copy(
            arms = if (bp) arms else emptySet(),
            postures = if (bp) postures else emptySet(),
            beforeMedication = beforeMedication.takeIf { bp },
            irregularHeartbeat = irregularHeartbeat.takeIf { bp },
            glucoseContexts = if (glucose) glucoseContexts else emptySet(),
            systolic = if (bp) systolic else ValueRange(),
            diastolic = if (bp) diastolic else ValueRange(),
            pulse = if (bp) pulse else ValueRange(),
            glucoseMgdl = if (glucose) glucoseMgdl else ValueRange(),
            weightKg = if (ReadingType.Weight in types) weightKg else ValueRange(),
        )
    }

    /**
     * A row must match its type's conditions. For example, "after meal" alone
     * cannot match a weight log. Conditions for several types form a union of
     * those matching readings, with member, date and keyword common to all.
     */
    val matchingTypes: Set<ReadingType>
        get() = types.filterTo(mutableSetOf()) {
            when (it) {
                ReadingType.Bp -> arms.isNotEmpty() || postures.isNotEmpty() ||
                    beforeMedication != null || irregularHeartbeat != null ||
                    systolic.isActive || diastolic.isActive || pulse.isActive
                ReadingType.Glucose -> glucoseContexts.isNotEmpty() || glucoseMgdl.isActive
                ReadingType.Weight -> weightKg.isActive
            }
        }.ifEmpty { types }
}

/** A query is always scoped to the resolved, active member from CurrentMemberStore. */
data class ReadingSearchFilter(
    val memberId: String,
    val dateRange: HealthDateRange = HealthDateRange.All,
    val keyword: String = "",
    val criteria: ReadingCriteria = ReadingCriteria(),
) {
    init {
        require(memberId.isNotBlank())
        require(criteria.types.isNotEmpty())
    }
}
