package com.silverbp.android.exchange

import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.time.HealthDateRange
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthCsvExporterTest {
    private val time = Instant.parse("2026-01-01T16:00:00.123Z")
    private val bp = CsvRecord("a", time, CsvMeasurement.Bp(120, 75, 70), "晨間")
    private val options = CsvExportOptions("a", setOf(CsvType.Bp), memberName = "怡君")

    private fun export(
        selected: CsvExportOptions = options,
        records: List<CsvRecord> = listOf(bp),
        count: Int = records.size,
    ): String {
        val output = ByteArrayOutputStream()
        assertEquals(count, HealthCsvExporter.write(output, records, selected))
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    @Test fun defaultColumnsAndIndependentPrivacyChoices() {
        assertEquals(
            "\uFEFFtimestamp,systolic,diastolic,pulse,arm,posture,unit\r\n" +
                "$time,120,75,70,left,sitting,mmHg\r\n",
            export(),
        )
        val withName = export(options.copy(columns = setOf(CsvOptionalColumn.MemberName)))
        assertEquals(
            "\uFEFFtimestamp,systolic,diastolic,unit,member_name\r\n$time,120,75,mmHg,怡君\r\n",
            withName,
        )
        val withNote = export(options.copy(columns = setOf(CsvOptionalColumn.Arm, CsvOptionalColumn.Note)))
        assertTrue(withNote.endsWith("diastolic,arm,unit,note\r\n$time,120,75,left,mmHg,晨間\r\n"))
        assertFalse(withNote.contains("怡君"))
    }

    @Test fun traditionalChineseWithQuotesCommasAndEmbeddedLineBreaks() {
        val text = export(
            options.copy(columns = CsvOptionalColumn.entries.toSet(), memberName = "林,小美"),
            listOf(bp.copy(note = "早晨,\"散步\"\r\n第二行\n第三行\r結束")),
        )
        assertTrue(text.endsWith("mmHg,\"早晨,\"\"散步\"\"\r\n第二行\n第三行\r結束\",\"林,小美\"\r\n"))
    }

    @Test fun formulaEscapesAffectOnlyFreeTextAndProtectBothSensitiveFields() {
        val columns = setOf(CsvOptionalColumn.Note, CsvOptionalColumn.MemberName)
        for (prefix in listOf("=", "+", "-", "@", "\t", "\r", "\n", "  =", "'")) {
            val content = prefix + "test"
            val escaped = if (prefix == "\r" || prefix == "\n") "\"'$content\"" else "'$content"
            val text = export(options.copy(columns = columns, memberName = content), listOf(bp.copy(note = content)))
            assertTrue(text.endsWith("$time,120,75,mmHg,$escaped,$escaped\r\n"))
        }
    }

    @Test fun headerOnlyForEmptyDataset() {
        val empty = export(options.copy(types = setOf(CsvType.Weight)), emptyList())
        assertEquals("\uFEFFtimestamp,weight,unit\r\n", empty)
    }

    @Test fun mixedExportKeepsDisplayUnitsAndConsistentBlankCellsInTimestampOrder() {
        val glucose = CsvMeasurement.Glucose(GlucoseUnit.mmolToMgdl(5.5), GlucoseUnit.Mmol, MeasureContext.AfterMeal)
        val weight = CsvMeasurement.Weight(WeightUnit.lbToKg(150.0), WeightUnit.Lb)
        val text = export(
            options.copy(types = CsvType.entries.toSet(), columns = setOf(CsvOptionalColumn.Context)),
            listOf(
                bp.copy(timestamp = time.plusSeconds(2), measurement = weight),
                bp, bp.copy(timestamp = time.plusSeconds(1), measurement = glucose),
            ),
        )
        assertEquals(
            "\uFEFFtype,timestamp,systolic,diastolic,glucose,context,weight,unit\r\n" +
                "bp,$time,120,75,,,,mmHg\r\n" +
                "glucose,${time.plusSeconds(1)},,,5.5,after_meal,,mmol/L\r\n" +
                "weight,${time.plusSeconds(2)},,,,,150.0,lb\r\n",
            text,
        )
    }

    @Test fun filtersMemberTypeAndHalfOpenLocalDayEvenWithUnfilteredInput() {
        val date = LocalDate.of(2026, 1, 2)
        val zone = ZoneId.of("Asia/Taipei")
        val start = date.atStartOfDay(zone).toInstant()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant()
        val range = HealthDateRange.Custom(date, date).window(date, zone)
        val text = export(
            options.copy(window = range),
            listOf(
                bp.copy(memberId = "b"), bp.copy(measurement = CsvMeasurement.Weight(66.0)),
                bp.copy(timestamp = start.minusMillis(1)), bp.copy(timestamp = start),
                bp.copy(timestamp = end.minusMillis(1)), bp.copy(timestamp = end),
            ),
            count = 2,
        )
        assertTrue(text.contains(start.toString()))
        assertTrue(text.contains(end.minusMillis(1).toString()))
    }
}
