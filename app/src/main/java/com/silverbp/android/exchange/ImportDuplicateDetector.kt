package com.silverbp.android.exchange

import com.silverbp.android.core.time.HealthDateWindow
import java.time.Instant
import java.util.TreeSet
import kotlin.math.roundToInt

enum class CsvDuplicate { Existing, InFile }

/**
 * Consume validated records in file order, even if the file is not chronological.
 * Per-measurement time indexes avoid scanning every earlier row for each lookup.
 */
class ImportDuplicateDetector(existing: List<CsvRecord>) {
    private data class Key(
        val memberId: String,
        val type: CsvType,
        val value: Int,
        val diastolic: Int? = null,
        val pulse: Int? = null,
    )

    private fun CsvRecord.key(): Key = when (val m = measurement) {
        is CsvMeasurement.Bp -> Key(memberId, type, m.systolic, m.diastolic, m.pulse)
        is CsvMeasurement.Glucose -> Key(memberId, type, m.valueMgdl.roundToInt())
        is CsvMeasurement.Weight -> Key(memberId, type, (m.valueKg * 10).roundToInt())
    }

    private val database = mutableMapOf<Key, TreeSet<Instant>>()
    private val earlier = mutableMapOf<Key, TreeSet<Instant>>()

    init {
        for (record in existing) {
            database.getOrPut(record.key()) { TreeSet() }.add(record.timestamp)
        }
    }

    /** Recheck the database snapshot before writing any confirmed rows. */
    internal fun verifySelection(records: List<CsvRecord>, acknowledged: Set<Int>) {
        records.forEachIndexed { index, record ->
            if (index !in acknowledged && database[record.key()]?.matches(record.timestamp) == true) {
                throw CsvPreviewStaleException()
            }
        }
    }

    /** The database takes precedence. Even a duplicate can match a later file row. */
    fun checkAndAdd(record: CsvRecord): CsvDuplicate? {
        val key = record.key()
        val time = record.timestamp
        val seen = earlier.getOrPut(key) { TreeSet() }
        val result = when {
            database[key]?.matches(time) == true -> CsvDuplicate.Existing
            seen.matches(time) -> CsvDuplicate.InFile
            else -> null
        }
        seen.add(time)
        return result
    }

    private fun TreeSet<Instant>.matches(time: Instant): Boolean {
        val candidate = ceiling(time.minusSeconds(TOLERANCE_SECONDS)) ?: return false
        return candidate <= time.plusSeconds(TOLERANCE_SECONDS)
    }

    companion object {
        private const val TOLERANCE_SECONDS = 60L

        /** Include both tolerance boundaries in Room's half-open millisecond window. */
        fun window(records: List<CsvRecord>): HealthDateWindow {
            if (records.isEmpty()) return HealthDateWindow(0, 0)
            return HealthDateWindow(
                records.minOf { it.timestamp }.minusSeconds(TOLERANCE_SECONDS).toEpochMilli(),
                records.maxOf { it.timestamp }.plusSeconds(TOLERANCE_SECONDS).toEpochMilli() + 1L,
            )
        }
    }
}
