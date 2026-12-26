package com.silverbp.android.exchange

import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class HealthCsvImporterTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val instant = Instant.parse("2025-02-28T00:30:00Z")

    private fun parse(
        text: String,
        type: CsvType = CsvType.Bp,
        override: (CsvMapping) -> CsvMapping = { it },
    ): List<CsvRow> {
        val table = HealthCsvImporter.read(text.byteInputStream())
        val mapping = override(HealthCsvImporter.autoMap(table.headers, type))
        return HealthCsvImporter.parse(table, mapping, "selected", taipei)
    }

    @Test fun bomChineseHeadersQuotedNotesAndSplitTimestampsPreserveLogicalRowNumbers() {
        val rows = parse(
            "\uFEFF\"量測日期\",量測時間,收縮壓（mmHg）,舒張壓,心率,手臂,姿勢,備註\r\n" +
                "2025/2/28,8:30,120,78,65,右臂,仰臥,\" 起床,\"\"散步\"\"\r\n再量 \u2665\"\r\n" +
                "2025/02/28,08:31:02,121,80,,,,\n" +
                "2025/02/28,08:32:00,121,80,!,左,站姿,",
        )
        assertEquals(listOf(2, 3, 4), rows.map { it.number })
        assertEquals(
            CsvRecord(
                "selected", instant, CsvMeasurement.Bp(120, 78, 65, Arm.Right, Posture.Supine),
                " 起床,\"散步\"\r\n再量 \u2665",
            ),
            rows.first().record,
        )
        assertEquals(CsvRecord("selected", instant.plusSeconds(62), CsvMeasurement.Bp(121, 80)), rows[1].record)
        assertEquals(CsvError.Pulse, rows.last().error)
    }

    @Test fun combinedTimeUsesExplicitOffsetOrSelectedZoneAndRoomMillisecondPrecision() {
        val values = listOf(
            "2025-02-28 08:30", "2025/02/28 08:30:00", "2025-02-28T08:30:00", "2025-02-28T00:30Z",
            "2025-02-27T19:30:00-05:00", "2025-02-28T08:30:00.123987+08:00",
        )
        val rows = parse("Date Time,SBP,DBP\n" + values.joinToString("\n") { "$it,120,80" })
        assertTrue(rows.dropLast(1).all { it.record?.timestamp == instant })
        assertEquals(instant.plusMillis(123), rows.last().record?.timestamp)
    }

    @Test fun externalNotesKeepLiteralApostrophesAndSilverBpEscapingIsReversible() {
        val external = parse(
            "\uFEFFDateTime,SYS,DIA,Arm,備註\n2025/02/28 08:30,120,80,Right arm,'@home",
        ).single().record!!
        assertEquals("'@home", external.note)
        assertEquals(Arm.Right, (external.measurement as CsvMeasurement.Bp).arm)
        val notes = listOf("=1", "'=1", "'@home", "'left", "  +test", "''", "\rline", "\tcell")
        val out = ByteArrayOutputStream()
        HealthCsvExporter.write(
            out, notes.map { external.copy(note = it) },
            CsvExportOptions("selected", setOf(CsvType.Bp), columns = setOf(CsvOptionalColumn.Note)),
        )
        assertEquals(notes, parse(out.toString("UTF-8")).map { it.record?.note })
    }

    @Test fun invalidDatesAreRejectedInsteadOfSilentlyRollingToAnotherDay() {
        val dates = listOf(
            "", "2025-02-29 09:00", "2025-00-05 09:00", "2025-01-01 24:05",
            "2025/01/01 10:60", "0000-01-01T09:00Z", "+999999999-01-01T09:00Z",
        )
        val rows = parse("timestamp,sys,dia\n" + dates.joinToString("\n") { "$it,120,80" })
        assertEquals(List(dates.size) { CsvError.DateTime }, rows.map { it.error })
    }

    @Test fun duplicateHeaderNamesCanBeMappedByIndexAndColumnsCannotBeReused() {
        val table = HealthCsvImporter.read(
            "A,A,B,C,D\n70,120,2025-02-28,08:30,\"hello\nagain\"".byteInputStream(),
        )
        val auto = HealthCsvImporter.autoMap(table.headers, CsvType.Bp)
        assertFalse(auto.complete)
        val columns = mapOf(
            CsvField.Systolic to 1, CsvField.Diastolic to 0, CsvField.Date to 2,
            CsvField.Time to 3, CsvField.Note to 4,
        )
        assertFalse(auto.copy(columns = columns - CsvField.Time).complete)
        assertFalse(auto.copy(columns = columns + (CsvField.Note to 0)).complete)
        assertFalse(auto.copy(columns = columns + (CsvField.DateTime to 5)).complete)
        val rows = HealthCsvImporter.parse(table, auto.copy(columns = columns), "selected", taipei)
        assertEquals(
            CsvRecord("selected", instant, CsvMeasurement.Bp(120, 70), "hello\nagain"),
            rows.single().record,
        )
    }

    @Test fun glucoseUnitColumnsAreAuthoritativeAndConversionsPreservePrecisionAndContext() {
        val rows = parse(
            "量測時間,血糖,單位,量測情境\n" +
                "2025/2/28 08:30,5.5,mmol/L,餐後\n" +
                "2025/2/28 08:30,105,mg/dL,before_meal\n" +
                "2025/2/28 08:30,100,,隨機\n" +
                "2025/2/28 08:30,95,mg/dL,未知",
            CsvType.Glucose,
        )
        val glucose = rows.first().record!!.measurement as CsvMeasurement.Glucose
        assertEquals(99.088, glucose.valueMgdl, 1e-9)
        assertEquals(GlucoseUnit.Mmol, glucose.displayUnit)
        assertEquals(MeasureContext.AfterMeal, glucose.context)
        assertEquals(
            CsvMeasurement.Glucose(105.0, GlucoseUnit.Mgdl, MeasureContext.BeforeMeal),
            rows[1].record?.measurement,
        )
        assertEquals(CsvError.Unit, rows[2].error)
        assertEquals(CsvError.Context, rows[3].error)
    }

    @Test fun unitsCanBeInferredFromHeadersOrOverriddenWhenUnmapped() {
        val glucose = parse(
            "DateTime,Blood Glucose (mmol/L)\n2025-02-28 08:30,\"6,5\"",
            CsvType.Glucose,
        ).single().record!!.measurement as CsvMeasurement.Glucose
        assertEquals(6.5 * 18.016, glucose.valueMgdl, 1e-9)
        val glucoseOverride = parse(
            "DateTime,Value\n2025-02-28 08:30,6.5",
            CsvType.Glucose,
        ) { it.copy(glucoseUnit = GlucoseUnit.Mmol) }
        assertEquals(glucose, glucoseOverride.single().record?.measurement)
        val weight = parse(
            "日期時間,體重（磅）\n2025-02-28 08:30,135",
            CsvType.Weight,
        ).single().record!!.measurement as CsvMeasurement.Weight
        assertEquals(135 * 0.453592, weight.valueKg, 1e-9)
        assertEquals(WeightUnit.Lb, weight.displayUnit)
        val weightOverride = parse(
            "timestamp,weight\n2025-02-28 08:30,135",
            CsvType.Weight,
        ) { it.copy(weightUnit = WeightUnit.Lb) }
        assertEquals(weight, weightOverride.single().record?.measurement)
    }

    @Test fun manualReassignmentFollowsKnownUnitsAndKeepsOverrideForUnknownHeaders() {
        val headers = listOf("Measurement Date", "Measurement Time", "Value", "Weight (kg)", "lb", "Custom")
        val mapping = HealthCsvImporter.autoMap(headers, CsvType.Weight)
        assertTrue(mapping.complete)
        assertEquals(0, mapping.columns[CsvField.Date])
        assertEquals(1, mapping.columns[CsvField.Time])
        assertEquals(3, mapping.columns[CsvField.Weight])
        fun CsvMapping.assign(index: Int) = HealthCsvImporter.withHeaderUnits(
            copy(columns = columns + (CsvField.Weight to index)), headers,
        )
        val pounds = mapping.assign(4)
        assertEquals(WeightUnit.Lb, pounds.weightUnit)
        assertEquals(WeightUnit.Lb, pounds.assign(5).weightUnit)
        assertEquals(WeightUnit.Kg, pounds.assign(3).weightUnit)
        val glucose = HealthCsvImporter.autoMap(listOf("date", "mmol/L"), CsvType.Glucose)
        assertTrue(glucose.complete)
        assertEquals(GlucoseUnit.Mmol, glucose.glucoseUnit)
    }

    @Test fun pressureUsesRepositoryBoundsAndValidatesOptionalFields() {
        val values = listOf(
            "61,31,20,l,sitting", "259,159,250,r,standing", "60,50,,,", "260,90,,,",
            "100,30,,,", "200,160,,,", "90,90,,,", "84,85,,,", "120,70,19,,", "120,70,251,,",
            ",70,,,", "120,,,,", "120,70,,?,", "120,70,,,?",
        )
        val rows = parse("timestamp,sys,dia,pulse,arm,posture\n" + values.joinToString("\n") { "2025-02-28T08:30,$it" })
        assertEquals(
            listOf(
                null, null, CsvError.Systolic, CsvError.Systolic, CsvError.Diastolic, CsvError.Diastolic,
                CsvError.PressureOrder, CsvError.PressureOrder, CsvError.Pulse, CsvError.Pulse,
                CsvError.Systolic, CsvError.Diastolic, CsvError.Arm, CsvError.Posture,
            ),
            rows.map { it.error },
        )
    }

    @Test fun invalidNumbersAndOutOfRangeMeasurementsDoNotPassPreview() {
        val invalid = listOf("", "Infinity", "-Infinity", "NaN", "-1", "0", "1e999", "0x1.0p6", "100f")
        for (type in listOf(CsvType.Glucose, CsvType.Weight)) {
            val values = if (type == CsvType.Glucose) invalid + listOf("19.9", "700.1")
                else invalid + listOf("1.9", "500.1")
            val rows = parse("timestamp,value\n" + values.joinToString("\n") { "2025-02-28 08:30,$it" }, type)
            val error = if (type == CsvType.Glucose) CsvError.Glucose else CsvError.Weight
            assertEquals(List(values.size) { error }, rows.map { it.error })
        }
        val bounded = parse(
            "timestamp,value,unit\n" +
                listOf("1.1,mmol/L", "38.9,mmol/L", "1.0,mmol/L", "39,mmol/L", "90,g").joinToString("\n") {
                    "2025-02-28 08:30,$it"
                },
            CsvType.Glucose,
        )
        assertEquals(listOf(null, null, CsvError.Glucose, CsvError.Glucose, CsvError.Unit), bounded.map { it.error })
        val weights = parse(
            "timestamp,value,unit\n" +
                listOf("2,kg", "500,kg", "4.4,lb", "1103,lb", "80,g").joinToString("\n") {
                    "2025-02-28 08:30,$it"
                },
            CsvType.Weight,
        )
        assertEquals(listOf(null, null, CsvError.Weight, CsvError.Weight, CsvError.Unit), weights.map { it.error })
    }

    @Test fun malformedQuotesRowWidthsUnknownTypesAndOverlongNotesAreRowErrors() {
        val rows = parse(
            "type,datetime,weight,notes\n" +
                "bp,2025-02-28 08:30,,\n" +
                "unknown,2025-02-28 08:30,70,\n" +
                "weight,2025-02-28 08:30,70\n" +
                "weight,2025-02-28 08:30,70,stray\"\n" +
                "weight,2025-02-28 08:30,70,\"ok\"extra\n" +
                "weight,2025-02-28 08:30,70," + "a".repeat(32_769) + "\n" +
                "weight,2025-02-28 08:30,70,embedded\u0000null\n" +
                "weight,2025-02-28 08:30,70,\"open",
            CsvType.Weight,
        )
        assertEquals((3..9).toList(), rows.map { it.number })
        assertEquals(
            listOf(
                CsvError.Type, CsvError.MalformedRow, CsvError.MalformedRow, CsvError.MalformedRow,
                CsvError.Note, CsvError.Note, CsvError.MalformedRow,
            ),
            rows.map { it.error },
        )
    }

    @Test fun malformedUtf8HeadersAndWideDocumentsAreRejectedBeforeMapping() {
        assertThrows(IOException::class.java) { HealthCsvImporter.read(byteArrayOf(0xC3.toByte()).inputStream()) }
        assertThrows(IOException::class.java) { HealthCsvImporter.read("\"bad header".byteInputStream()) }
        assertThrows(IOException::class.java) { HealthCsvImporter.read("a\u0000b".byteInputStream()) }
        assertThrows(IOException::class.java) { HealthCsvImporter.read("".byteInputStream()) }
        assertThrows(CsvFileTooLargeException::class.java) { HealthCsvImporter.read("x,".repeat(256).byteInputStream()) }
        assertThrows(CsvFileTooLargeException::class.java) { HealthCsvImporter.read("x".repeat(513).byteInputStream()) }
        assertTrue(parse("timestamp,sys,dia\n").isEmpty())
    }

    @Test fun errorReportContainsOnlyRowsWithErrorsAndLocalizedMessages() {
        val rows = parse("timestamp,sys,dia,note\n2025-02-28 08:30,120,80,私人\ninvalid,120,80,私人")
        val report = HealthCsvImporter.errorReport(rows, "列", "錯誤") { "日期,時間錯誤" }
        assertEquals("\uFEFF列,錯誤\r\n3,\"日期,時間錯誤\"\r\n", report.decodeToString())
    }

    @Test fun mixedExportCanBeImportedByTypePreservingUnitsTimesValuesAndEscapedNotes() {
        val source = listOf(
            CsvRecord("source", instant, CsvMeasurement.Bp(120, 80, 64, Arm.Right, Posture.Standing), "=1+1"),
            CsvRecord(
                "source", instant.plusMillis(1),
                CsvMeasurement.Glucose(GlucoseUnit.mmolToMgdl(5.5), GlucoseUnit.Mmol, MeasureContext.Bedtime),
                "'備註,\n\"晚間\"",
            ),
            CsvRecord(
                "source", instant.plusMillis(2), CsvMeasurement.Weight(WeightUnit.lbToKg(150.0), WeightUnit.Lb),
                "\t個人\r\n備註",
            ),
        )
        val output = ByteArrayOutputStream()
        HealthCsvExporter.write(
            output, source,
            CsvExportOptions(
                "source", CsvType.entries.toSet(),
                columns = CsvOptionalColumn.entries.toSet(), memberName = "來源成員",
            ),
        )
        val table = HealthCsvImporter.read(output.toByteArray().inputStream())
        source.forEachIndexed { index, expected ->
            val mapping = HealthCsvImporter.autoMap(table.headers, expected.type)
            val row = HealthCsvImporter.parse(table, mapping, "target", taipei).single()
            assertEquals(index + 2, row.number)
            assertEquals(expected.copy(memberId = "target"), row.record)
        }
    }
}
