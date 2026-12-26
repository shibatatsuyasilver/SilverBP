package com.silverbp.android.care

import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.GuidelineClassifier
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CarePolicy
import com.silverbp.android.sync.care.CareRecord

const val CARE_STALE_DAYS = 7
const val CARE_EXPIRING_SOON_DAYS = 3
private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR
private const val PAGE_SIZE = 20

enum class CareFreshness { Fresh, Stale, NotSynced, NoMeasurements }

/** Full days and total full hours left. The dashboard shows hours only below one day. */
data class CareValidity(val days: Long, val hours: Long, val expiringSoon: Boolean)

fun CareGrant.validity(now: Long): CareValidity {
    val left = if (isActive(now)) expiresAt - now else 0L
    return CareValidity(left / DAY, left / HOUR, left in 1L..(CARE_EXPIRING_SOON_DAYS * DAY))
}

data class CareBpSummary(
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int?,
    val category: BpCategory,
    val latestAt: Long,
    val averageSystolic: Double,
    val averageDiastolic: Double,
    val outOfRangeCount: Int,
    val count: Int,
)

data class CareGlucoseSummary(
    val valueMgdl: Double,
    val context: MeasureContext?,
    val latestAt: Long,
    val averageMgdl: Double,
    val count: Int,
)

data class CareWeightSummary(
    val valueKg: Double,
    val latestAt: Long,
    /** Latest minus oldest in the authorized snapshot. */
    val deltaKg: Double?,
    val count: Int,
)

data class CareTypeSummary(val count: Int, val latestAt: Long)

data class CareSnapshotSummary(
    val latestAt: Long?,
    val count: Int,
    val countsByType: Map<CareDataType, Int>,
    val bloodPressure: CareBpSummary?,
    val glucose: CareGlucoseSummary?,
    val weight: CareWeightSummary?,
    val other: Map<CareDataType, CareTypeSummary>,
) {
    fun freshness(now: Long): CareFreshness = when {
        count == 0 -> CareFreshness.NotSynced
        latestAt == null -> CareFreshness.NoMeasurements
        now - latestAt > CARE_STALE_DAYS * DAY -> CareFreshness.Stale
        else -> CareFreshness.Fresh
    }
}

data class CareRecordPage(
    val records: List<CareRecord>,
    val pageIndex: Int,
    val pageCount: Int,
    val totalCount: Int,
)

/** Prepared once per received snapshot. Only the summary and the visible page go to UI state. */
internal class CareSnapshot private constructor(val grant: CareGrant, private val records: List<CareRecord>) {
    private val byType = records.groupBy { it.type }
    val summary: CareSnapshotSummary

    init {
        val bp = summarizeBp(byType[CareDataType.BloodPressure].orEmpty())
        val glucose = summarizeGlucose(byType[CareDataType.Glucose].orEmpty())
        val weight = summarizeWeight(byType[CareDataType.Weight].orEmpty())
        val other = byType.filterKeys {
            it != CareDataType.BloodPressure && it != CareDataType.Glucose && it != CareDataType.Weight
        }
        // A current prescription is stamped at export time. It cannot make stale measurements fresh.
        val latestOther = other.values.mapNotNull { rows ->
            rows.firstOrNull {
                val current = it.values["current"]
                it.type != CareDataType.Medication || (current != "true" && current != "1")
            }?.timestamp
        }.maxOrNull()
        summary = CareSnapshotSummary(
            latestAt = listOfNotNull(bp?.latestAt, glucose?.latestAt, weight?.latestAt, latestOther).maxOrNull(),
            count = records.size,
            countsByType = CareDataType.entries.filter(grant::includes).associateWith { byType[it].orEmpty().size },
            bloodPressure = bp,
            glucose = glucose,
            weight = weight,
            other = other.mapValues { (_, rows) -> CareTypeSummary(rows.size, rows.first().timestamp) },
        )
    }

    fun page(type: CareDataType?, pageIndex: Int): CareRecordPage {
        val rows = if (type == null) records else byType[type].orEmpty()
        val pages = (rows.size + PAGE_SIZE - 1) / PAGE_SIZE
        val index = pageIndex.coerceIn(0, (pages - 1).coerceAtLeast(0))
        val start = index * PAGE_SIZE
        val visible = rows.subList(start, minOf(start + PAGE_SIZE, rows.size)).toList()
        return CareRecordPage(visible, index, pages, rows.size)
    }

    companion object {
        fun create(grant: CareGrant, records: List<CareRecord>, now: Long): CareSnapshot? {
            if (!grant.isActive(now)) return null
            val allowed = CarePolicy.filter(grant, records, now)
                .map { it.withoutInferredDose() }
                .sortedWith(compareByDescending<CareRecord> { it.timestamp }.thenBy { it.id })
            return CareSnapshot(grant, allowed)
        }
    }
}

// Keep the original authorized rows in the detail list, but never substitute a zero for
// missing or invalid measurements. Use the same input ranges as the reading repositories.
private fun summarizeBp(rows: List<CareRecord>): CareBpSummary? {
    // The sharing protocol carries no per-member guideline. Use the app default.
    val classifier = GuidelineClassifier(HypertensionGuideline.Taiwan2022)
    data class Reading(val row: CareRecord, val sys: Int, val dia: Int, val category: BpCategory)
    val readings = rows.mapNotNull { row ->
        val sys = row.values["systolic"]?.toIntOrNull() ?: return@mapNotNull null
        val dia = row.values["diastolic"]?.toIntOrNull() ?: return@mapNotNull null
        if (sys !in 61..259 || dia !in 31..159 || sys <= dia) return@mapNotNull null
        Reading(row, sys, dia, classifier.classify(sys, dia))
    }
    val latest = readings.firstOrNull() ?: return null
    return CareBpSummary(
        systolic = latest.sys,
        diastolic = latest.dia,
        pulse = latest.row.values["pulse"]?.toIntOrNull()?.takeIf { it in 20..250 },
        category = latest.category,
        latestAt = latest.row.timestamp,
        averageSystolic = readings.map { it.sys }.average(),
        averageDiastolic = readings.map { it.dia }.average(),
        outOfRangeCount = readings.count { it.category != BpCategory.Normal },
        count = readings.size,
    )
}

private fun summarizeGlucose(rows: List<CareRecord>): CareGlucoseSummary? {
    val readings = rows.mapNotNull { row ->
        val value = row.values["valueMgdl"]?.toDoubleOrNull() ?: return@mapNotNull null
        // The snapshot contains only canonical mg/dL, including readings entered in mmol/L.
        if (value !in 20.0..700.0 && GlucoseUnit.mgdlToMmol(value) !in 1.1..38.9) return@mapNotNull null
        row to value
    }
    val (latest, value) = readings.firstOrNull() ?: return null
    return CareGlucoseSummary(
        valueMgdl = value,
        context = MeasureContext.entries.firstOrNull { it.raw == latest.values["measureContext"] },
        latestAt = latest.timestamp,
        averageMgdl = readings.map { it.second }.average(),
        count = readings.size,
    )
}

private fun summarizeWeight(rows: List<CareRecord>): CareWeightSummary? {
    val readings = rows.mapNotNull { row ->
        val kg = row.values["valueKg"]?.toDoubleOrNull()?.takeIf { it in 2.0..500.0 } ?: return@mapNotNull null
        row.timestamp to kg
    }
    val (latestAt, kg) = readings.firstOrNull() ?: return null
    return CareWeightSummary(
        valueKg = kg,
        latestAt = latestAt,
        deltaKg = if (readings.size >= 2) kg - readings.last().second else null,
        count = readings.size,
    )
}
