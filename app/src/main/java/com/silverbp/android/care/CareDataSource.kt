package com.silverbp.android.care

import androidx.sqlite.db.SimpleSQLiteQuery
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareCipher
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CarePolicy
import com.silverbp.android.sync.care.CareRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only these explicit projections may leave the database on a care-sharing path. */
class CareDataSource(private val db: SilverBpDatabase) {
    suspend fun collect(grant: CareGrant, now: Long): List<CareRecord> {
        grant.validate()
        if (!grant.isActive(now)) return emptyList()
        val member = db.memberDao().findById(grant.memberId)
        require(member != null && !member.archived)
        val isOwner = db.memberDao().getOwner()?.id == member.id
        val rows = mutableListOf<CareRecord>()
        var encodedBytes = 2L // JSON list brackets.
        fun append(record: CareRecord) {
            require(rows.size < CarePolicy.MAX_RECORDS) { "Care snapshot has too many records" }
            require(record.values.values.all { it.length <= CarePolicy.MAX_VALUE_CHARS })
            encodedBytes += Json.encodeToString(record).toByteArray(Charsets.UTF_8).size + 1L
            require(encodedBytes <= CareCipher.MAX_PLAINTEXT_BYTES) { "Care snapshot exceeds transfer limit" }
            rows += record
        }
        fun query(type: CareDataType, table: String, id: String, time: String, columns: String, memberColumn: String? = null) {
            if (!grant.includes(type) || (memberColumn == null && !isOwner)) return
            val args = mutableListOf<Any>(grant.from, grant.until)
            val ownership = if (memberColumn != null) {
                args += grant.memberId
                " AND $memberColumn = ?"
            } else ""
            // All SQL identifiers originate in the fixed call sites below; scope values are bound.
            // Fetch one overflow row so oversized scopes fail without silently truncating a snapshot.
            val limit = CarePolicy.MAX_RECORDS - rows.size + 1
            val sql = "SELECT $id AS careId, $time AS careTime, $columns FROM $table WHERE $time >= ? AND $time < ?$ownership ORDER BY $time, $id LIMIT $limit"
            db.query(SimpleSQLiteQuery(sql, args.toTypedArray())).use { cursor ->
                while (cursor.moveToNext()) {
                    val values = buildMap {
                        for (column in 2 until cursor.columnCount) {
                            if (!cursor.isNull(column)) put(cursor.getColumnName(column), cursor.getString(column))
                        }
                    }
                    append(CareRecord("${type.name}:${cursor.getString(0)}", grant.memberId, type, cursor.getLong(1), values))
                }
            }
        }
        query(CareDataType.BloodPressure, "bp_reading", "id", "timestamp", "systolic, diastolic, pulse, irregularHeartbeat", "memberId")
        query(CareDataType.Glucose, "glucose_reading", "id", "timestamp", "valueMgdl, measureContext", "memberId")
        query(CareDataType.Weight, "weight_log", "id", "timestamp", "valueKg", "memberId")
        // A parent identifies the member, but only a matching snapshot can
        // supply the historical dose. Never expose change reasons or notes.
        query(
            CareDataType.Medication,
            "medication_dose d JOIN medication m ON m.id = d.medicationId " +
                "LEFT JOIN medication_revision r ON r.id = d.revisionId AND r.medicationId = m.id AND r.status = 'ACTIVE'",
            "d.id", "d.dayStart",
            "COALESCE(r.name, m.name) AS name, r.dose, (r.id IS NOT NULL) AS snapshot, " +
                "d.taken, d.scheduledHour, d.scheduledMinute",
            "m.memberId",
        )
        query(
            CareDataType.Medication,
            "medication_revision r JOIN medication m ON m.id = r.medicationId AND r.changeType != 'BASELINE'",
            "'rx:' || r.id", "r.effectiveAt", "r.name, r.dose, r.changeType", "m.memberId",
        )
        // Include active prescriptions only when the requested range covers now.
        if (grant.includes(CareDataType.Medication) && now >= grant.from && now < grant.until) {
            val limit = CarePolicy.MAX_RECORDS - rows.size + 1
            db.query(SimpleSQLiteQuery(
                "SELECT id, name, dose FROM medication WHERE memberId = ? AND discontinuedAt IS NULL " +
                    "AND pausedAt IS NULL AND (startedAt IS NULL OR startedAt <= ?) ORDER BY id LIMIT $limit",
                arrayOf<Any>(grant.memberId, now),
            )).use { cursor ->
                while (cursor.moveToNext()) append(CareRecord(
                    "medication:${cursor.getString(0)}", grant.memberId, CareDataType.Medication, now,
                    mapOf("name" to cursor.getString(1), "dose" to cursor.getString(2), "current" to "true"),
                ))
            }
        }
        query(CareDataType.Diet, "food_log", "id", "timestamp", "caloriesKcal, proteinG, carbsG, fatG, sodiumMg")
        query(CareDataType.Diet, "diet_check", "dayStart", "dayStart", "sodiumLevelRaw, vegServings")
        query(CareDataType.Exercise, "exercise_session", "id", "startedAt", "activityKind, activeDurationMillis, distanceMeters, stepCount, caloriesKcal")
        query(CareDataType.Exercise, "daily_step_log", "dayStart", "dayStart", "steps AS stepCount")
        query(CareDataType.Exercise, "strength_workout_session", "id", "startedAt", "'strength' AS activityKind, (endedAt - startedAt) AS durationMillis")
        query(CareDataType.Sleep, "sleep_log", "dayStart", "dayStart", "durationMin")
        return CarePolicy.filter(grant, rows, now)
    }
}
