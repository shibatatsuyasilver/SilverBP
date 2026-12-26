package com.silverbp.android.exchange

import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.time.HealthDateWindow
import java.time.Instant

enum class CsvType { Bp, Glucose, Weight }

sealed class CsvMeasurement(val type: CsvType) {
    data class Bp(
        val systolic: Int,
        val diastolic: Int,
        val pulse: Int? = null,
        val arm: Arm = Arm.Left,
        val posture: Posture = Posture.Sitting,
    ) : CsvMeasurement(CsvType.Bp)

    data class Glucose(
        val valueMgdl: Double,
        val displayUnit: GlucoseUnit = GlucoseUnit.Mgdl,
        val context: MeasureContext = MeasureContext.Random,
    ) : CsvMeasurement(CsvType.Glucose) {
        val displayValue get() = if (displayUnit == GlucoseUnit.Mmol) GlucoseUnit.mgdlToMmol(valueMgdl) else valueMgdl
    }

    data class Weight(
        val valueKg: Double,
        val displayUnit: WeightUnit = WeightUnit.Kg,
    ) : CsvMeasurement(CsvType.Weight) {
        val displayValue get() = if (displayUnit == WeightUnit.Lb) WeightUnit.kgToLb(valueKg) else valueKg
    }
}

/** Only exchangeable fields. Identity, sync state and attachments never come from a file. */
data class CsvRecord(
    val memberId: String,
    val timestamp: Instant,
    val measurement: CsvMeasurement,
    val note: String = "",
) {
    val type get() = measurement.type
}

class CsvPreviewStaleException : IllegalStateException()

interface CsvStore {
    suspend fun read(
        memberId: String,
        types: Set<CsvType>,
        window: HealthDateWindow = HealthDateWindow.All,
    ): List<CsvRecord>

    /**
     * Commit one active member's selection atomically. [acknowledged] contains the indices in
     * [records] that the user explicitly selected despite a duplicate in the database.
     */
    suspend fun insert(memberId: String, records: List<CsvRecord>, acknowledged: Set<Int> = emptySet())
}
