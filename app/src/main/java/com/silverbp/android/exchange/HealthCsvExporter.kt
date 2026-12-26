package com.silverbp.android.exchange

import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.exchange.CsvMeasurement.Bp
import com.silverbp.android.exchange.CsvMeasurement.Glucose
import com.silverbp.android.exchange.CsvMeasurement.Weight
import java.io.OutputStream

enum class CsvOptionalColumn(val type: CsvType? = null) {
    Pulse(CsvType.Bp), Arm(CsvType.Bp), Posture(CsvType.Bp),
    Context(CsvType.Glucose), Note, MemberName;

    companion object {
        val defaults = setOf(Pulse, Arm, Posture, Context)
    }
}

data class CsvExportOptions(
    val memberId: String,
    val types: Set<CsvType>,
    val window: HealthDateWindow = HealthDateWindow.All,
    val columns: Set<CsvOptionalColumn> = CsvOptionalColumn.defaults,
    val memberName: String = "",
)

object HealthCsvExporter {
    /** Write a header even for an empty result. The caller owns [output]. */
    fun write(output: OutputStream, records: List<CsvRecord>, options: CsvExportOptions): Int {
        require(options.memberId.isNotBlank() && options.types.isNotEmpty())
        val columns = columnsFor(options)
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.append('\uFEFF')
        writer.appendCsvRow(columns.map { it.header })
        // Keep the scope check at the file boundary even for pre-filtered DAO results.
        val selected = records.filter {
            it.memberId == options.memberId && it.type in options.types && it.timestamp in options.window
        }.sortedBy { it.timestamp }
        for (record in selected) writer.appendCsvRow(columns.map { it.value(record) })
        writer.flush()
        return selected.size
    }

    // Define headers and cells together so any subset, including mixed types,
    // has the same number and order of columns on every row.
    private class Column(val header: String, val value: (CsvRecord) -> String)

    private fun columnsFor(options: CsvExportOptions) = buildList {
        val selected = options.columns
        if (options.types.size > 1) {
            add(Column("type") {
                when (it.type) {
                    CsvType.Bp -> "bp"
                    CsvType.Glucose -> "glucose"
                    CsvType.Weight -> "weight"
                }
            })
        }
        add(Column("timestamp") { it.timestamp.toString() })
        if (CsvType.Bp in options.types) {
            add(Column("systolic") { (it.measurement as? Bp)?.systolic?.toString().orEmpty() })
            add(Column("diastolic") { (it.measurement as? Bp)?.diastolic?.toString().orEmpty() })
            if (CsvOptionalColumn.Pulse in selected) {
                add(Column("pulse") { (it.measurement as? Bp)?.pulse?.toString().orEmpty() })
            }
            if (CsvOptionalColumn.Arm in selected) {
                add(Column("arm") { (it.measurement as? Bp)?.arm?.raw.orEmpty() })
            }
            if (CsvOptionalColumn.Posture in selected) {
                add(Column("posture") { (it.measurement as? Bp)?.posture?.raw.orEmpty() })
            }
        }
        if (CsvType.Glucose in options.types) {
            add(Column("glucose") { (it.measurement as? Glucose)?.displayValue?.toString().orEmpty() })
            if (CsvOptionalColumn.Context in selected) {
                add(Column("context") { (it.measurement as? Glucose)?.context?.raw.orEmpty() })
            }
        }
        if (CsvType.Weight in options.types) {
            add(Column("weight") { (it.measurement as? Weight)?.displayValue?.toString().orEmpty() })
        }
        add(Column("unit") {
            when (val measurement = it.measurement) {
                is Bp -> "mmHg"
                is Glucose -> if (measurement.displayUnit == GlucoseUnit.Mmol) "mmol/L" else "mg/dL"
                is Weight -> if (measurement.displayUnit == WeightUnit.Lb) "lb" else "kg"
            }
        })
        if (CsvOptionalColumn.Note in selected) add(Column("note") { it.note.safeText() })
        if (CsvOptionalColumn.MemberName in selected) {
            val name = options.memberName.safeText()
            add(Column("member_name") { name })
        }
    }

    private fun String.safeText() = if (needsCsvEscape()) "'$this" else this
}

// Quoting alone does not prevent formula evaluation. Escape leading apostrophes
// too, so the importer can recover the original text by removing one prefix.
internal fun String.needsCsvEscape(): Boolean {
    for (character in this) {
        if (character in "'=+-@\t\r\n＝＋－＠") return true
        if (!character.isWhitespace() && character != '\uFEFF') return false
    }
    return false
}

internal fun Appendable.appendCsvRow(cells: List<String>) {
    cells.forEachIndexed { index, cell ->
        if (index > 0) append(',')
        if (cell.any { it in ",\"\r\n" }) {
            append('"').append(cell.replace("\"", "\"\"")).append('"')
        } else {
            append(cell)
        }
    }
    append("\r\n")
}
