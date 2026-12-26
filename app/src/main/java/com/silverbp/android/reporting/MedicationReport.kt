package com.silverbp.android.reporting

import com.silverbp.android.R
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.resolveRevision
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** One member, one half-open interval. Shared by visit text, visit PDF and the doctor report. */
class MedicationReport private constructor(
    val medications: List<MedicationEntity>,
    val doses: List<MedicationDoseEntity>,
    val changes: List<MedicationRevisionEntity>,
    private val snapshots: Map<String, MedicationRevisionEntity>,
    private val legacyStops: List<MedicationEntity>,
) {
    val changeCount: Int get() = changes.size + legacyStops.size
    val hasRecords: Boolean get() = changeCount > 0 || doses.isNotEmpty()

    /** A matching parent alone is never evidence of the prescribed dose. */
    fun revisionFor(log: MedicationDoseEntity): MedicationRevisionEntity? =
        log.resolveRevision(snapshots)

    fun text(
        english: Boolean,
        zone: ZoneId,
        strings: ((Int) -> String)? = null,
        includeCurrent: Boolean = false,
    ): String = buildString {
        // Android consumers use localized resources. The standalone visit text API
        // also supports explicit language selection without Android resources.
        fun label(id: Int, en: String, zh: String) = strings?.invoke(id) ?: if (english) en else zh
        fun changeName(type: String) = when (type) {
            MedicationChange.START -> label(R.string.visit_med_start, "Started", "開始用藥")
            MedicationChange.DOSE -> label(R.string.visit_med_dose, "Dose changed", "劑量異動")
            MedicationChange.SCHEDULE -> label(R.string.visit_med_schedule, "Schedule changed", "排程異動")
            MedicationChange.DOSE_AND_SCHEDULE ->
                label(R.string.visit_med_both, "Dose and schedule changed", "劑量與排程異動")
            MedicationChange.PAUSE -> label(R.string.visit_med_pause, "Paused", "暫停")
            MedicationChange.RESUME -> label(R.string.visit_med_resume, "Resumed", "恢復用藥")
            MedicationChange.DISCONTINUE -> label(R.string.visit_med_stop, "Discontinued", "停用")
            else -> label(R.string.visit_med_edit, "Prescription edited", "處方異動")
        }
        val locale = if (english) Locale.ENGLISH else Locale.TAIWAN
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", locale).withZone(zone)
        val date = DateTimeFormatter.ISO_LOCAL_DATE.withZone(zone)
        val legacy = label(R.string.visit_med_legacy, "Legacy data · historical dose unknown", "舊版資料 · 歷史劑量不明")
        fun scheduleText(revision: MedicationRevisionEntity): String =
            revision.schedules().filterNot { DayOfWeekMask.isEmpty(it.daysOfWeekMask) }.joinToString(" / ") { slot ->
                val days = if (slot.daysOfWeekMask == DayOfWeekMask.ALL)
                    label(R.string.visit_med_daily, "Daily", "每天")
                else DayOfWeekMask.toSet(slot.daysOfWeekMask).joinToString(", ") {
                    it.getDisplayName(TextStyle.SHORT, locale)
                }
                val clock = "%02d:%02d".format(Locale.ROOT, slot.hour, slot.minute)
                val off = if (slot.enabled) "" else " " + label(R.string.visit_med_off, "(off)", "（關閉）")
                "$days $clock$off"
            }.ifEmpty { label(R.string.visit_med_no_schedule, "No reminders", "無提醒") }

        if (changeCount > 0) {
            appendLine(label(R.string.visit_med_changes, "Prescription changes", "處方異動歷程"))
            val stopsById = medications.associate { it.id to it.discontinuedAt }
            val lines = changes.map { revision ->
                val at = Instant.ofEpochMilli(revision.effectiveAt)
                val type = revision.changeType
                val whenText = if (revision.recordedAt != revision.effectiveAt &&
                    (type == MedicationChange.START || type == MedicationChange.DISCONTINUE)
                ) date.format(at) else time.format(at)
                revision.effectiveAt to buildString {
                    append("$whenText · ${changeName(type)} · ${singleLine(revision.name)}")
                    if (type != MedicationChange.DISCONTINUE && type != MedicationChange.PAUSE) {
                        if (revision.dose.isNotBlank()) append(" · ${singleLine(revision.dose)}")
                        if (type != MedicationChange.DOSE && type != MedicationChange.EDIT) {
                            append(" · ${scheduleText(revision)}")
                        }
                        if (revision.status == MedicationStatus.PAUSED) append(" · ${changeName(MedicationChange.PAUSE)}")
                    }
                    val stoppedAt = stopsById[revision.medicationId]
                    if (stoppedAt != null && revision.effectiveAt > stoppedAt) {
                        append(" · ").append(label(R.string.visit_med_after_stop, "After reported stop date", "晚於填報的停用日期"))
                    }
                }
            }
            // A v24–25 removal has a reliable date but no prescription snapshot.
            val stops = legacyStops.map { med ->
                val at = requireNotNull(med.discontinuedAt)
                at to "${date.format(Instant.ofEpochMilli(at))} · ${changeName(MedicationChange.DISCONTINUE)} · ${singleLine(med.name)} · $legacy"
            }
            (lines + stops).sortedBy { it.first }.forEach { appendLine(it.second) }
            appendLine()
        }

        val byMedication = doses.groupBy { it.medicationId }
        val current = medications.filter { it.discontinuedAt == null && it.id !in byMedication }
        if (doses.isEmpty() && (!includeCurrent || (current.isEmpty() && changeCount > 0))) return@buildString
        appendLine(label(R.string.visit_med_logs, "Medications and dose logs", "用藥與服藥紀錄"))
        if (medications.isEmpty()) appendLine(if (english) "No medication records" else "無用藥資料")
        for (med in medications) {
            val logs = byMedication[med.id].orEmpty()
            if (logs.isEmpty()) continue
            // Keep each known prescription separate even if the time slot stayed
            // the same. Unlinked or unresolved rows form an explicitly legacy group.
            logs.groupBy(::revisionFor).forEach { (snapshot, group) ->
                val name = singleLine(snapshot?.name ?: med.name)
                val detail = when {
                    snapshot != null -> singleLine(snapshot.dose)
                    med.discontinuedAt != null -> if (english) "(removed)" else "（已移除）"
                    else -> ""
                }
                val taken = group.count { it.taken }
                val count = if (english) "taken $taken/${group.size} logged" else "已服 $taken/${group.size} 筆紀錄"
                append("$name $detail".trimEnd()).append(" · $count")
                if (snapshot == null) append(" · $legacy")
                appendLine()
            }
        }
        if (includeCurrent) {
            // Limit the supplementary unlogged list, never changes or logged doses.
            current.take(6).forEach { med ->
                val count = if (english) "taken 0/0 logged" else "已服 0/0 筆紀錄"
                append(singleLine(med.name, 24))
                val currentSnapshot = med.currentRevisionId?.let(snapshots::get)
                if (med.pausedAt != null) {
                    append(" · ${changeName(MedicationChange.PAUSE)}")
                } else if (currentSnapshot != null && currentSnapshot.medicationId == med.id &&
                    currentSnapshot.status == MedicationStatus.ACTIVE &&
                    currentSnapshot.dose == med.dose && currentSnapshot.dose.isNotBlank()
                ) {
                    append(" · ").append(label(R.string.visit_med_current, "Current dose", "目前劑量"))
                    append(" ${singleLine(currentSnapshot.dose)}")
                }
                appendLine(" · $count")
            }
            if (current.size > 6) appendLine(if (english) "+${current.size - 6} more medications" else "另有 ${current.size - 6} 項用藥")
        }
        append(if (english) "Counts cover logged doses only; unlogged doses are unknown." else "僅統計期間內服藥紀錄；未記錄不代表漏服。")
    }

    companion object {
        fun build(
            memberId: String,
            from: Instant,
            until: Instant,
            medications: List<MedicationEntity>,
            doses: List<MedicationDoseEntity>,
            revisions: List<MedicationRevisionEntity>,
        ): MedicationReport {
            require(memberId.isNotBlank() && from < until)
            val owned = medications.filter { it.memberId == memberId }
            val ids = owned.mapTo(mutableSetOf()) { it.id }
            val range = from.toEpochMilli()..<until.toEpochMilli()
            val logs = doses.filter { it.medicationId in ids && it.dayStart in range }.sortedBy { it.dayStart }
            // A dose can refer to a prescription effective before the report began.
            val history = revisions.filter { it.medicationId in ids && it.effectiveAt < until.toEpochMilli() }
            val changes = history.filter { it.effectiveAt in range && it.changeType != MedicationChange.BASELINE }
                .sortedWith(compareBy({ it.effectiveAt }, { it.recordedAt }, { it.hlcUpdatedAt }))
            val stopped = changes.filter { it.changeType == MedicationChange.DISCONTINUE }.map { it.medicationId }.toSet()
            val legacyStops = owned.filter { it.discontinuedAt != null && it.discontinuedAt in range && it.id !in stopped }
            val relevantIds = logs.mapTo(mutableSetOf()) { it.medicationId }
            changes.mapTo(relevantIds) { it.medicationId }
            legacyStops.mapTo(relevantIds) { it.id }
            val relevant = owned.filter { it.discontinuedAt == null || it.id in relevantIds }
                .sortedWith(compareBy({ it.discontinuedAt != null }, { it.name }))
            return MedicationReport(relevant, logs, changes, history.associateBy { it.id }, legacyStops)
        }
    }
}

private val lineSeparators = Regex("[\\s\\p{Z}\\p{Cc}]+")

internal fun singleLine(value: String, limit: Int = Int.MAX_VALUE): String {
    val line = value.replace(lineSeparators, " ").trim()
    return if (line.codePointCount(0, line.length) > limit)
        line.substring(0, line.offsetByCodePoints(0, limit - 1)) + "…" else line
}
