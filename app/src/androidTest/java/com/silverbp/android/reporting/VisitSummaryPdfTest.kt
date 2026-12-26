package com.silverbp.android.reporting

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class VisitSummaryPdfTest {
    @Test fun longBilingualSummariesProduceOneA4PageAndShareableContentUri() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val from = Instant.parse("2026-10-01T00:00:00Z")
        val summary = VisitSummary.build("a", "姓名 Name 😀".repeat(50), from, from.plusSeconds(86_400),
            HypertensionGuideline.Taiwan2022,
            (1..20).map { BpReading(systolic = 180, diastolic = 100, timestamp = from.plusSeconds(it.toLong()), memberId = "a", irregularHeartbeat = true) },
            (1..20).map { MedicationEntity(it.toString(), "藥物 medication ".repeat(50), "一顆 tablet ".repeat(50), memberId = "a") }, emptyList())
        for (english in listOf(true, false)) {
            val file = VisitSummaryPdf.render(context, summary, english, ZoneOffset.UTC)
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { pdf ->
                        assertEquals(1, pdf.pageCount)
                        pdf.openPage(0).use { page -> assertEquals(595, page.width); assertEquals(842, page.height) }
                    }
                }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                assertEquals("content", uri.scheme)
                context.contentResolver.openInputStream(uri).use { assertNotNull(it); assertEquals('%'.code, it!!.read()) }
            } finally { file.delete() }
        }
    }

    @Test fun lengthyPrescriptionHistoryPaginatesInBothVisitAndDoctorPdfs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val from = Instant.parse("2026-01-01T00:00:00Z")
        val until = from.plusSeconds(86_400)
        val med = MedicationEntity("med", "Medication 藥品", "", memberId = "a")
        val revisions = (1..100).map { index ->
            val at = from.plusSeconds(index.toLong() * 60).toEpochMilli()
            MedicationRevisionEntity(
                "rev-$index", med.id, med.name, "Dose $index", med.kind, "[]",
                from.toEpochMilli(), null, MedicationStatus.ACTIVE, MedicationChange.DOSE, null, at, at,
            )
        }
        val summary = VisitSummary.build(
            "a", "Member", from, until, HypertensionGuideline.Taiwan2022,
            emptyList(), listOf(med), emptyList(), revisions,
        )
        val visit = VisitSummaryPdf.render(context, summary, english = true, zone = ZoneOffset.UTC)
        val doctor = PdfReportRenderer(context).render(
            emptyList(), from, until, includeDetail = false, medicationReport = summary.medicationReport,
        )
        try {
            for ((file, extraPages) in listOf(visit to 0, doctor to 2)) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { pdf ->
                        // The doctor PDF also has a cover and disclaimer.
                        assertTrue(pdf.pageCount - extraPages > 1)
                    }
                }
            }
        } finally {
            visit.delete()
            doctor.delete()
        }
    }
}
