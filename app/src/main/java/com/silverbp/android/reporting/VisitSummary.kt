package com.silverbp.android.reporting

import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GuidelineClassifier
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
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
    val medications: List<MedicationEntity>,
    val doses: List<MedicationDoseEntity>,
) {
    val events: List<BpReading> = readings.filter {
        it.irregularHeartbeat || GuidelineClassifier(guideline).classify(it.systolic, it.diastolic) in
            setOf(BpCategory.Stage1, BpCategory.Stage2, BpCategory.HypertensiveCrisis, BpCategory.Hypotension)
    }

    /** Compare time halves, not halves of an unevenly sampled list. */
    val midpoint: Instant = from.plusMillis((until.toEpochMilli() - from.toEpochMilli()) / 2)
    val earlier: List<BpReading> = readings.filter { it.timestamp < midpoint }
    val later: List<BpReading> = readings.filter { it.timestamp >= midpoint }

    fun text(english: Boolean, zone: ZoneId): String {
        fun label(en: String, zh: String) = if (english) en else zh
        fun mean(rows: List<BpReading>): String = if (rows.isEmpty()) "—" else
            "${rows.map { it.systolic }.average().roundToInt()}/${rows.map { it.diastolic }.average().roundToInt()}"
        fun compact(value: String, limit: Int = 48): String {
            val line = value.replace(Regex("[\\s\\p{Z}\\p{Cc}]+"), " ").trim()
            return if (line.codePointCount(0, line.length) > limit)
                line.substring(0, line.offsetByCodePoints(0, limit - 1)) + "…" else line
        }
        val date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone)
        val time = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
        return buildString {
            appendLine(label("Visit summary", "看診摘要"))
            appendLine(compact(memberName))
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
            appendLine(label("Medications and dose logs (not prescription history)", "用藥與服藥紀錄（非歷史處方）"))
            if (medications.isEmpty()) appendLine(label("No medication records", "無用藥資料"))
            medications.take(6).forEach { medication ->
                val logs = doses.filter { it.medicationId == medication.id }
                val detail = if (medication.discontinuedAt == null) compact(medication.dose, 24)
                    else label("(removed)", "（已移除）")
                appendLine("${compact(medication.name, 24)} $detail · " +
                    label("taken ${logs.count { it.taken }}/${logs.size} logged", "已服 ${logs.count { it.taken }}/${logs.size} 筆紀錄"))
            }
            if (medications.size > 6) appendLine(label("+${medications.size - 6} more medications", "另有 ${medications.size - 6} 項用藥"))
            appendLine(label("Counts cover logged doses only; unlogged doses are unknown.", "僅統計期間內服藥紀錄；未記錄不代表漏服。"))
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
        ): VisitSummary {
            require(memberId.isNotBlank() && from < until)
            val owned = medications.filter { it.memberId == memberId }
            val ids = owned.map { it.id }.toSet()
            val logs = doses.filter {
                it.medicationId in ids && it.dayStart >= from.toEpochMilli() && it.dayStart < until.toEpochMilli()
            }
            val loggedIds = logs.map { it.medicationId }.toSet()
            // Show current medications first. A removed item belongs only in
            // reports covering one of its logs, without implying a past dose.
            val relevant = owned.filter { it.discontinuedAt == null || it.id in loggedIds }
                .sortedWith(compareBy({ it.discontinuedAt != null }, { it.name }))
            return VisitSummary(
                memberName, from, until, guideline,
                readings.filter { it.memberId == memberId && it.timestamp >= from && it.timestamp < until }
                    .sortedBy { it.timestamp },
                relevant,
                logs,
            )
        }
    }
}
