package com.silverbp.android.exchange

import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import java.io.InputStream
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalQueries
import java.util.Locale

enum class CsvField {
    Type, DateTime, Date, Time, Systolic, Diastolic, Pulse, Arm, Posture, Glucose, Context, Weight, Unit, Note;

    companion object {
        fun forType(type: CsvType): List<CsvField> {
            val values = when (type) {
                CsvType.Bp -> listOf(Systolic, Diastolic, Pulse, Arm, Posture)
                CsvType.Glucose -> listOf(Glucose, Context)
                CsvType.Weight -> listOf(Weight)
            }
            return listOf(Type, DateTime, Date, Time) + values + listOf(Unit, Note)
        }
    }
}

/** Columns are zero-based positions, so even duplicate or unnamed headers can be mapped. */
data class CsvMapping(
    val type: CsvType,
    val columns: Map<CsvField, Int> = emptyMap(),
    val glucoseUnit: GlucoseUnit = GlucoseUnit.Mgdl,
    val weightUnit: WeightUnit = WeightUnit.Kg,
) {
    val reusesColumn get() = columns.values.toSet().size != columns.size

    val complete: Boolean
        get() {
            if (reusesColumn || columns.values.any { it < 0 }) return false
            if (CsvField.DateTime in columns) {
                if (CsvField.Date in columns || CsvField.Time in columns) return false
            } else if (CsvField.Date !in columns || CsvField.Time !in columns) return false
            return when (type) {
                CsvType.Bp -> CsvField.Systolic in columns && CsvField.Diastolic in columns
                CsvType.Glucose -> CsvField.Glucose in columns
                CsvType.Weight -> CsvField.Weight in columns
            }
        }
}

/** Never include raw cell data in diagnostics, including the exported error report. */
enum class CsvError {
    MalformedRow, Type, DateTime, Systolic, Diastolic, PressureOrder, Pulse, Arm, Posture,
    Glucose, Context, Weight, Unit, Note,
}

data class CsvRow(val number: Int, val record: CsvRecord? = null, val error: CsvError? = null) {
    init {
        require((record == null) != (error == null))
    }
}

object HealthCsvImporter {
    /** The caller owns the document stream. Only tokenize at this stage. */
    fun read(input: InputStream): CsvTable = readCsvTable(input)

    private val headerPunctuation = Regex("""[\s_./()（）-]""")
    private val headerUnit = Regex("""(mmhg|bpm|mgdl|mmoll|mmol|毫克分升|毫莫耳公升|kg|lbs?|公斤|千克|磅)$""")

    private fun String.headerName() = lowercase().replace(headerPunctuation, "")

    private fun glucoseUnit(unit: String) = when (unit) {
        "mg/dl", "mgdl", "毫克/分升", "毫克分升" -> GlucoseUnit.Mgdl
        "mmol/l", "mmoll", "mmol", "毫莫耳/公升", "毫莫耳公升" -> GlucoseUnit.Mmol
        else -> null
    }

    private fun weightUnit(unit: String) = when (unit) {
        "kg", "公斤", "千克" -> WeightUnit.Kg
        "lb", "lbs", "磅" -> WeightUnit.Lb
        else -> null
    }

    /** A recognized unit on the selected column supplies a default. A mapped unit cell takes precedence. */
    fun withHeaderUnits(mapping: CsvMapping, headers: List<String>): CsvMapping {
        fun unit(field: CsvField): String {
            val header = mapping.columns[field]?.let { headers.getOrNull(it) } ?: return ""
            return headerUnit.find(header.headerName())?.value.orEmpty()
        }
        return when (mapping.type) {
            CsvType.Bp -> mapping
            CsvType.Glucose -> mapping.copy(glucoseUnit = glucoseUnit(unit(CsvField.Glucose)) ?: mapping.glucoseUnit)
            CsvType.Weight -> mapping.copy(weightUnit = weightUnit(unit(CsvField.Weight)) ?: mapping.weightUnit)
        }
    }

    fun autoMap(headers: List<String>, type: CsvType): CsvMapping {
        val fields = CsvField.forType(type)
        val columns = mutableMapOf<CsvField, Int>()
        var valueIndex: Int? = null
        headers.forEachIndexed { index, header ->
            val name = header.headerName()
            val unit = headerUnit.find(name)?.value.orEmpty()
            if (weightUnit(unit) != null && type != CsvType.Weight) return@forEachIndexed
            if (glucoseUnit(unit) != null && type != CsvType.Glucose) return@forEachIndexed
            val field = when (name.removeSuffix(unit).ifEmpty { name }) {
                "type", "measurementtype", "類別", "類型", "量測類型", "項目", "量測項目" -> CsvField.Type
                "datetime", "timestamp", "dateandtime", "measuredat",
                "日期時間", "日期及時間", "量測日期時間", "時間戳記" -> CsvField.DateTime
                "date", "measurementdate", "日期", "量測日期", "測量日期" -> CsvField.Date
                "time", "measurementtime", "時間", "量測時間", "測量時間" -> CsvField.Time
                "systolic", "sbp", "sys", "收縮壓", "高壓" -> CsvField.Systolic
                "diastolic", "dbp", "dia", "舒張壓", "低壓" -> CsvField.Diastolic
                "pulse", "heartrate", "hr", "bpm", "脈搏", "脈搏數", "心率", "心跳" -> CsvField.Pulse
                "arm", "side", "手臂", "量測手臂", "手臂側" -> CsvField.Arm
                "posture", "position", "姿勢", "量測姿勢", "體位" -> CsvField.Posture
                "glucose", "bloodglucose", "bloodsugar", "bg", "血糖", "血糖值" -> CsvField.Glucose
                "context", "measurecontext", "meal", "mealcontext", "情境", "時機",
                "量測情境", "量測時機", "量測時段", "餐別" -> CsvField.Context
                "weight", "bodyweight", "體重", "體重值" -> CsvField.Weight
                "value", "reading", "數值", "量測值" -> {
                    if (valueIndex == null) valueIndex = index
                    null
                }
                "unit", "units", "單位", "量測單位" -> CsvField.Unit
                "note", "notes", "comment", "comments", "remarks", "備註", "註記" -> CsvField.Note
                else -> when {
                    weightUnit(name) != null -> CsvField.Weight
                    glucoseUnit(name) != null -> CsvField.Glucose
                    else -> null
                }
            }
            if (field != null && field in fields) columns.putIfAbsent(field, index)
        }
        // Prefer an explicit measurement name over a generic "Value" column.
        valueIndex?.let { index ->
            when (type) {
                CsvType.Glucose -> columns.putIfAbsent(CsvField.Glucose, index)
                CsvType.Weight -> columns.putIfAbsent(CsvField.Weight, index)
                CsvType.Bp -> Unit
            }
        }
        if (CsvField.DateTime in columns) {
            columns.remove(CsvField.Date)
            columns.remove(CsvField.Time)
        } else if ((CsvField.Date in columns) != (CsvField.Time in columns)) {
            // Spreadsheets also use "Date" or "量測時間" for the entire timestamp.
            columns[CsvField.DateTime] = columns.remove(CsvField.Date) ?: columns.remove(CsvField.Time)!!
        }
        return withHeaderUnits(CsvMapping(type, columns), headers)
    }

    /** Filter mixed files by type. Never infer or change member ownership from the file. */
    fun parse(
        table: CsvTable,
        mapping: CsvMapping,
        memberId: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<CsvRow> {
        require(memberId.isNotBlank() && mapping.complete)
        require(mapping.columns.values.all { it in table.headers.indices })
        // Only undo spreadsheet escaping in the note column of our export layout.
        // Literal apostrophes in an arbitrary spreadsheet are part of the user's text.
        val headers = table.headers
        val note = mapping.columns[CsvField.Note]
        val escapedNotes = table.hasBom && note != null && headers[note] == "note" &&
            headers.getOrNull(note - 1) == "unit" &&
            (headers.first() == "timestamp" || headers.take(2) == listOf("type", "timestamp"))
        return table.rows.mapIndexedNotNull { index, cells ->
            val number = index + 2 // the header occupies spreadsheet row 1
            if (cells.size != table.headers.size) CsvRow(number, error = CsvError.MalformedRow)
            else parseRow(number, cells, mapping, memberId, zone, escapedNotes)
        }
    }

    private fun parseRow(
        number: Int,
        cells: List<String>,
        mapping: CsvMapping,
        memberId: String,
        zone: ZoneId,
        escapedNotes: Boolean,
    ): CsvRow? {
        fun invalid(error: CsvError) = CsvRow(number, error = error)
        fun cell(field: CsvField) = mapping.columns[field]?.let { cells[it].trim() }.orEmpty()
        if (CsvField.Type in mapping.columns) {
            val type = when (cell(CsvField.Type).lowercase()) {
                "bp", "blood pressure", "blood_pressure", "血壓" -> CsvType.Bp
                "glucose", "blood glucose", "blood_glucose", "blood sugar", "血糖" -> CsvType.Glucose
                "weight", "body weight", "體重" -> CsvType.Weight
                else -> return invalid(CsvError.Type)
            }
            if (mapping.type != type) return null
        }
        val dateTime = if (CsvField.DateTime in mapping.columns) cell(CsvField.DateTime)
            else cell(CsvField.Date) + "T" + cell(CsvField.Time)
        val instant = timestamp(dateTime, zone) ?: return invalid(CsvError.DateTime)
        val unit = mapping.columns[CsvField.Unit]?.let { cells[it].trim().lowercase() }
        val measurement = when (mapping.type) {
            CsvType.Bp -> {
                if (unit != null && unit != "mmhg" && unit != "毫米汞柱") return invalid(CsvError.Unit)
                val sys = cell(CsvField.Systolic).toIntOrNull()?.takeIf { it in 61..259 }
                    ?: return invalid(CsvError.Systolic)
                val dia = cell(CsvField.Diastolic).toIntOrNull()?.takeIf { it in 31..159 }
                    ?: return invalid(CsvError.Diastolic)
                if (sys <= dia) return invalid(CsvError.PressureOrder)
                val pulse = cell(CsvField.Pulse).takeIf { it.isNotEmpty() }?.let { text ->
                    text.toIntOrNull()?.takeIf { it in 20..250 } ?: return invalid(CsvError.Pulse)
                }
                val arm = when (cell(CsvField.Arm).lowercase()) {
                    "", "left", "left arm", "l", "左", "左臂", "左手" -> Arm.Left
                    "right", "right arm", "r", "右", "右臂", "右手" -> Arm.Right
                    else -> return invalid(CsvError.Arm)
                }
                val posture = when (cell(CsvField.Posture).lowercase()) {
                    "", "sitting", "seated", "坐姿", "坐" -> Posture.Sitting
                    "supine", "lying", "臥姿", "仰臥", "平躺" -> Posture.Supine
                    "standing", "站姿", "站立" -> Posture.Standing
                    else -> return invalid(CsvError.Posture)
                }
                CsvMeasurement.Bp(sys, dia, pulse, arm, posture)
            }
            CsvType.Glucose -> {
                val display = if (unit == null) mapping.glucoseUnit else glucoseUnit(unit)
                    ?: return invalid(CsvError.Unit)
                val value = decimal(cell(CsvField.Glucose)) ?: return invalid(CsvError.Glucose)
                val range = if (display == GlucoseUnit.Mgdl) 20.0..700.0 else 1.1..38.9
                if (value !in range) return invalid(CsvError.Glucose)
                val context = when (cell(CsvField.Context).lowercase()) {
                    "fasting", "空腹" -> MeasureContext.Fasting
                    "before_meal", "before meal", "premeal", "餐前", "飯前" -> MeasureContext.BeforeMeal
                    "after_meal", "after meal", "postmeal", "餐後", "飯後" -> MeasureContext.AfterMeal
                    "bedtime", "睡前" -> MeasureContext.Bedtime
                    "", "random", "隨機" -> MeasureContext.Random
                    else -> return invalid(CsvError.Context)
                }
                CsvMeasurement.Glucose(GlucoseReading.mgdlFrom(value, display), display, context)
            }
            CsvType.Weight -> {
                val display = if (unit == null) mapping.weightUnit else weightUnit(unit)
                    ?: return invalid(CsvError.Unit)
                val value = decimal(cell(CsvField.Weight)) ?: return invalid(CsvError.Weight)
                val kg = WeightReading.kgFrom(value, display)
                if (kg !in 2.0..500.0) return invalid(CsvError.Weight)
                CsvMeasurement.Weight(kg, display)
            }
        }
        val note = mapping.columns[CsvField.Note]?.let { cells[it] }.orEmpty()
        // Reverse one safety prefix, including a doubled literal apostrophe.
        val original = if (escapedNotes && note.startsWith("'")) {
            note.drop(1).takeIf { it.needsCsvEscape() } ?: note
        } else note
        if (original.length > 32_768 || '\u0000' in original) return invalid(CsvError.Note)
        return CsvRow(number, CsvRecord(memberId, instant, measurement, original))
    }

    private val decimalPattern = Regex("""(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)""")

    private fun decimal(value: String): Double? = value.takeIf { decimalPattern.matches(it) }
        ?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private val dateFormat = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("uuuu-M-d'T'H:mm")
        .optionalStart().appendPattern(":ss")
        .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd()
        .optionalEnd()
        .optionalStart().appendOffsetId().optionalEnd()
        .toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

    private fun timestamp(text: String, zone: ZoneId): Instant? {
        return try {
            val parsed = dateFormat.parse(text.replace('/', '-').replace(' ', 'T'))
            val local = LocalDateTime.from(parsed)
            if (local.year !in 1..9999) return null
            // Explicit offsets win. Reject nonexistent local times in DST gaps.
            val offset = parsed.query(TemporalQueries.offset()) ?: zone.rules.getValidOffsets(local).firstOrNull()
                ?: return null
            local.toInstant(offset).truncatedTo(ChronoUnit.MILLIS)
        } catch (_: DateTimeException) {
            null
        }
    }

    fun errorReport(
        rows: List<CsvRow>,
        rowLabel: String,
        errorLabel: String,
        message: (CsvError) -> String,
    ): ByteArray = buildString {
        append('\uFEFF')
        appendCsvRow(listOf(rowLabel, errorLabel))
        for (row in rows) {
            val error = row.error ?: continue
            appendCsvRow(listOf(row.number.toString(), message(error)))
        }
    }.toByteArray(Charsets.UTF_8)
}
