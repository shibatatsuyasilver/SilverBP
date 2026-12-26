package com.silverbp.android.exchange

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.sync.LocalSyncWriter
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

class RoomCsvStore(
    private val database: SilverBpDatabase,
    private val localSync: LocalSyncWriter,
) : CsvStore {
    override suspend fun read(
        memberId: String,
        types: Set<CsvType>,
        window: HealthDateWindow,
    ): List<CsvRecord> = database.withGatedTransaction {
        snapshot(memberId, types, window)
    }

    /** The caller holds a single transaction. Deletes remove the row and write a separate tombstone. */
    private suspend fun snapshot(
        memberId: String,
        types: Set<CsvType>,
        window: HealthDateWindow,
    ): List<CsvRecord> {
        require(memberId.isNotBlank() && database.memberDao().findById(memberId)?.archived == false)
        if (window.startInclusive >= window.endExclusive) return emptyList()
        // All three DAO range queries use BETWEEN, including its upper bound.
        val from = window.startInclusive
        val through = window.endExclusive - 1L
        return buildList {
            if (CsvType.Bp in types) {
                database.bpDao().observeRange(memberId, from, through).first().mapTo(this) {
                    val row = it.toDomain()
                    CsvRecord(
                        row.memberId, row.timestamp,
                        CsvMeasurement.Bp(row.systolic, row.diastolic, row.pulse, row.arm, row.posture),
                        row.note,
                    )
                }
            }
            if (CsvType.Glucose in types) {
                database.glucoseDao().observeRange(memberId, from, through).first().mapTo(this) {
                    val row = it.toDomain()
                    CsvRecord(
                        row.memberId, row.timestamp,
                        CsvMeasurement.Glucose(row.valueMgdl, row.displayUnit, row.measureContext),
                        row.note,
                    )
                }
            }
            if (CsvType.Weight in types) {
                database.weightDao().observeRange(memberId, from, through).first().mapTo(this) {
                    val row = it.toDomain()
                    CsvRecord(
                        row.memberId, row.timestamp,
                        CsvMeasurement.Weight(row.valueKg, row.displayUnit),
                        row.note,
                    )
                }
            }
        }
    }

    override suspend fun insert(memberId: String, records: List<CsvRecord>, acknowledged: Set<Int>) {
        if (records.isEmpty()) return
        require(records.all { it.memberId == memberId })
        database.withGatedTransaction {
            // Another device or screen could have added a match after preview.
            val existing = snapshot(
                memberId, records.mapTo(mutableSetOf()) { it.type }, ImportDuplicateDetector.window(records),
            )
            ImportDuplicateDetector(existing).verifySelection(records, acknowledged)

            // Fresh domain instances mint UUIDs. Leave mirror IDs null for the existing
            // owner-only Health Connect workers after this transaction commits.
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            for (row in records) {
                val hlc = localSync.nextHlc()
                when (val m = row.measurement) {
                    is CsvMeasurement.Bp -> {
                        val morning = row.timestamp.atZone(zone).hour in 5 until 12
                        val reading = BpReading(
                            memberId = memberId, timestamp = row.timestamp, note = row.note,
                            systolic = m.systolic, diastolic = m.diastolic, pulse = m.pulse,
                            arm = m.arm, posture = m.posture,
                            partOfDay = if (morning) PartOfDay.Morning else PartOfDay.Evening,
                            createdAt = now, updatedAt = now,
                        )
                        database.bpDao().insert(reading.toEntity().copy(hlcUpdatedAt = hlc))
                    }
                    is CsvMeasurement.Glucose -> {
                        val reading = GlucoseReading(
                            memberId = memberId, timestamp = row.timestamp, note = row.note,
                            valueMgdl = m.valueMgdl, displayUnit = m.displayUnit, measureContext = m.context,
                            createdAt = now, updatedAt = now,
                        )
                        database.glucoseDao().upsert(reading.toEntity().copy(hlcUpdatedAt = hlc))
                    }
                    is CsvMeasurement.Weight -> {
                        val reading = WeightReading(
                            memberId = memberId, timestamp = row.timestamp, note = row.note,
                            valueKg = m.valueKg, displayUnit = m.displayUnit,
                            createdAt = now, updatedAt = now,
                        )
                        database.weightDao().upsert(reading.toEntity().copy(hlcUpdatedAt = hlc))
                    }
                }
            }
        }
    }
}
