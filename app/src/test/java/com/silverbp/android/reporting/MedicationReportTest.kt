package com.silverbp.android.reporting

import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.ui.report.ReportUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class MedicationReportTest {
    private val from = Instant.parse("2026-02-01T00:00:00Z")
    private val until = Instant.parse("2026-03-01T00:00:00Z")
    private val med = MedicationEntity("m", "Current name", "Current dose", memberId = "owner")
    private val schedule = MedicationScheduleEntity("s", "m", 127, 8, 30, enabled = true)
    private val start = MedicationRevisionEntity(
        id = "start", medicationId = "m", name = "Tablet", dose = "1 tablet", kind = med.kind,
        schedulesJson = MedicationRevisionEntity.encodeSchedules(listOf(schedule)),
        startedAt = from.toEpochMilli(), discontinuedAt = null, status = MedicationStatus.ACTIVE,
        changeType = MedicationChange.START, reason = "Private note",
        effectiveAt = from.toEpochMilli(), recordedAt = from.plusSeconds(100).toEpochMilli(),
    )
    private val log = MedicationDoseEntity(
        id = "log", dayStart = from.toEpochMilli(), medicationId = "m", scheduledHour = 8,
        scheduledMinute = 30, scheduleId = "s", taken = true, updatedAt = from.toEpochMilli(),
    )

    private fun visit(
        revisions: List<MedicationRevisionEntity>,
        logs: List<MedicationDoseEntity> = emptyList(),
        medications: List<MedicationEntity> = listOf(med),
    ) = VisitSummary.build(
        "owner", "Member", from, until, HypertensionGuideline.Taiwan2022,
        emptyList(), medications, logs, revisions,
    )

    @Test fun changesAreMemberScopedChronologicalAndEffectiveInRangeEvenWithoutLogs() {
        val changed = start.copy(id = "dose", changeType = MedicationChange.DOSE, dose = "2 tablets",
            effectiveAt = from.plusSeconds(86400).toEpochMilli())
        val timed = changed.copy(id = "time", changeType = MedicationChange.SCHEDULE,
            effectiveAt = from.plusSeconds(2 * 86400L).toEpochMilli(),
            schedulesJson = MedicationRevisionEntity.encodeSchedules(listOf(
                schedule.copy(hour = 18), schedule.copy(id = "disabled", enabled = false),
            )))
        val both = timed.copy(id = "both", changeType = MedicationChange.DOSE_AND_SCHEDULE,
            effectiveAt = from.plusSeconds(3 * 86400L).toEpochMilli(), dose = "3 tablets", schedulesJson = "[]")
        val pause = both.copy(id = "pause", changeType = MedicationChange.PAUSE,
            status = MedicationStatus.PAUSED, effectiveAt = from.plusSeconds(4 * 86400L).toEpochMilli())
        val resume = both.copy(id = "resume", changeType = MedicationChange.RESUME,
            effectiveAt = from.plusSeconds(5 * 86400L).toEpochMilli())
        val stop = resume.copy(id = "stop", changeType = MedicationChange.DISCONTINUE,
            status = MedicationStatus.DISCONTINUED, effectiveAt = until.toEpochMilli() - 1,
            discontinuedAt = until.toEpochMilli() - 1, recordedAt = until.plusSeconds(1).toEpochMilli())
        val expected = listOf(start, changed, timed, both, pause, resume, stop)
        val ignored = listOf(
            start.copy(id = "prior", effectiveAt = from.toEpochMilli() - 1, name = "Prior"),
            start.copy(id = "later", effectiveAt = until.toEpochMilli(), name = "Later"),
            start.copy(id = "other", medicationId = "someone-else", name = "Other"),
            start.copy(id = "baseline", changeType = MedicationChange.BASELINE, name = "Baseline"),
        )
        val report = visit(expected.reversed() + ignored, medications = listOf(
            med.copy(discontinuedAt = stop.effectiveAt), med.copy(id = "someone-else", memberId = "other"),
        ))
        assertEquals(expected, report.medicationChanges)
        assertEquals(7, report.medicationReport.changeCount)
        val doctorText = report.medicationReport.text(true, ZoneOffset.UTC).trimEnd()
        assertTrue(report.text(true, ZoneOffset.UTC).contains(doctorText))
        for (term in listOf("2026-02-01", "Started", "Dose changed", "2 tablets", "Schedule changed",
            "18:30", "08:30 (off)", "Dose and schedule changed", "No reminders", "Paused",
            "Resumed", "2026-02-28", "Discontinued")) {
            assertTrue(term, doctorText.contains(term))
        }
        for (term in listOf("Current dose", "Private note", "Other", "Prior", "Later", "Baseline")) {
            assertFalse(term, doctorText.contains(term))
        }
        val chinese = report.text(false, ZoneOffset.UTC)
        for (term in listOf("開始用藥", "劑量異動", "排程異動", "暫停", "恢復用藥", "停用")) {
            assertTrue(term, chinese.contains(term))
        }
    }

    @Test fun knownDosesUseSnapshotEvenFromEarlierRangeAndLegacyGroupsNeverUseCurrentDose() {
        val prior = start.copy(effectiveAt = from.minusSeconds(3600).toEpochMilli())
        val changed = prior.copy(id = "edit", changeType = MedicationChange.DOSE, dose = "2 tablets",
            effectiveAt = from.plusSeconds(3600).toEpochMilli())
        val logs = listOf(
            log.copy(id = "first", revisionId = prior.id),
            log.copy(id = "second", revisionId = changed.id, taken = false),
            log,
            log.copy(id = "missing", revisionId = "missing"),
            log.copy(id = "mismatch", revisionId = "foreign"),
            log.copy(id = "inactive", revisionId = "inactive"),
        )
        val summary = visit(listOf(
            prior, changed,
            prior.copy(id = "foreign", medicationId = "other", dose = "foreign dose"),
            prior.copy(id = "inactive", status = MedicationStatus.PAUSED, dose = "inactive dose"),
        ), logs, listOf(med, med.copy(id = "other")))
        assertEquals(listOf(changed), summary.medicationChanges)
        val english = summary.text(true, ZoneOffset.UTC)
        assertTrue(english.contains("Tablet 1 tablet · taken 1/1 logged"))
        assertTrue(english.contains("Tablet 2 tablets · taken 0/1 logged"))
        assertTrue(english.contains("taken 4/4 logged · Legacy data · historical dose unknown"))
        assertTrue(summary.text(false, ZoneOffset.UTC).contains("舊版資料 · 歷史劑量不明"))
        assertFalse(english.contains("Current dose"))
        assertFalse(english.contains("foreign dose"))
        assertFalse(english.contains("inactive dose"))
    }

    @Test fun aKnownLegacyStopIsReportedWithoutInventingAStartOrHistoricalDose() {
        val summary = visit(emptyList(), medications = listOf(med.copy(discontinuedAt = from.toEpochMilli())))
        val report = summary.medicationReport
        assertTrue(report.hasRecords)
        assertEquals(1, report.changeCount)
        val text = report.text(true, ZoneOffset.UTC)
        assertTrue(text.contains("2026-02-01 · Discontinued"))
        assertTrue(text.contains("Legacy data"))
        assertFalse(text.contains("Started"))
        assertFalse(text.contains("Current dose"))
    }

    @Test fun doctorReportCanBeGeneratedForMedicationRecordsAlone() {
        assertTrue(ReportUiState(prescriptionChanges = 1).canGenerate)
        assertTrue(ReportUiState(doseLogs = 1).canGenerate)
        assertFalse(ReportUiState().canGenerate)
        assertFalse(ReportUiState(isGenerating = true, doseLogs = 1).canGenerate)
    }
}
