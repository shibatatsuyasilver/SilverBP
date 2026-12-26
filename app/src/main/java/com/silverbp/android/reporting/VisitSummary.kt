package com.silverbp.android.reporting

import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GuidelineClassifier
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** A local, member-scoped snapshot. Ranges are [from, until), including dose days. */
@ConsistentCopyVisibility
data class VisitSummary private constructor(
    val memberName: String,
    val from: Instant,
    val until: Instant,
    val guideline: HypertensionGuideline,
    val readings: List<BpReading>,
    val medicationReport: MedicationReport,
) {
    val medications get() = medicationReport.medications
    val doses get() = medicationReport.doses
    val medicationChanges get() = medicationReport.changes

    val events: List<BpReading> = readings.filter {
        it.irregularHeartbeat || GuidelineClassifier(guideline).classify(it.systolic, it.diastolic) in
            setOf(BpCategory.Stage1, BpCategory.Stage2, BpCategory.HypertensiveCrisis, BpCategory.Hypotension)
    }

    /** Compare time halves, not halves of an unevenly sampled list. */
    val midpoint: Instant = from.plusMillis((until.toEpochMilli() - from.toEpochMilli()) / 2)
    val earlier: List<BpReading> = readings.filter { it.timestamp < midpoint }
    val later: List<BpReading> = readings.filter { it.timestamp >= midpoint }

    fun text(english: Boolean, zone: ZoneId, strings: ((Int) -> String)? = null): String {
        fun label(en: String, zh: String) = if (english) en else zh
        fun mean(rows: List<BpReading>): String = if (rows.isEmpty()) "—" else
            "${rows.map { it.systolic }.average().roundToInt()}/${rows.map { it.diastolic }.average().roundToInt()}"
        val date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone)
        val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
        return buildString {
            appendLine(label("Visit summary", "看診摘要"))
            appendLine(singleLine(memberName, 48))
            appendLine("${date.format(from)} ~ ${date.format(until.minusNanos(1))}")
            appendLine()
            appendLine(label("Blood pressure", "血壓趨勢") + " · ${guideline.displayName}")
            appendLine(label("Readings: ${readings.size}; mean: ${mean(readings)} mmHg", "${readings.size} 筆；平均 ${mean(readings)} mmHg"))
            if (readings.isNotEmpty()) {
                appendLine(label("Range (SYS/DIA): ", "範圍（收縮壓／舒張壓）：") +
                    "${readings.minOf { it.systolic }}–${readings.maxOf { it.systolic }}/" +
                    "${readings.minOf { it.diastolic }}–${readings.maxOf { it.diastolic }} mmHg")
            }
            appendLine(label("First / second half mean: ", "前／後半期平均：") + "${mean(earlier)} → ${mean(later)} mmHg")
            appendLine()
            appendLine(medicationReport.text(english, zone, strings, includeCurrent = true))
            appendLine()
            appendLine(label("Flagged readings: ${events.size} (latest 3)", "異常讀數：${events.size} 筆（最近 3 筆）"))
            events.sortedByDescending { it.timestamp }.take(3).forEach {
                appendLine("${time.format(it.timestamp)} · ${it.systolic}/${it.diastolic} mmHg" +
                    if (it.irregularHeartbeat) label(" · irregular heartbeat flag", " · 心律不整標記") else "")
            }
            if (events.size > 3) appendLine(label("+${events.size - 3} more flagged readings", "另有 ${events.size - 3} 筆異常讀數"))
            appendLine()
            append(label("Recorded data only; discuss with your clinician. Not a diagnosis.", "僅彙整紀錄，供看診討論，不作診斷。"))
        }
    }

    companion object {
        fun build(
            memberId: String,
            memberName: String,
            from: Instant,
            until: Instant,
            guideline: HypertensionGuideline,
            readings: List<BpReading>,
            medications: List<MedicationEntity>,
            doses: List<MedicationDoseEntity>,
            revisions: List<MedicationRevisionEntity> = emptyList(),
        ): VisitSummary {
            require(memberId.isNotBlank() && from < until)
            return VisitSummary(
                memberName, from, until, guideline,
                readings.filter { it.memberId == memberId && it.timestamp >= from && it.timestamp < until }
                    .sortedBy { it.timestamp },
                MedicationReport.build(memberId, from, until, medications, doses, revisions),
            )
        }
    }
}
