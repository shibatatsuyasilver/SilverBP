package com.silverbp.android.sync

import com.silverbp.android.core.db.AchievementDao
import com.silverbp.android.core.db.AchievementEntity
import com.silverbp.android.core.db.CoachPlanDao
import com.silverbp.android.core.db.CoachPlanEntity
import com.silverbp.android.core.db.CoachTaskEntity
import com.silverbp.android.core.db.DailyStepLogEntity
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.DietDao
import com.silverbp.android.core.db.ExerciseDao
import com.silverbp.android.core.db.ExerciseSessionEntity
import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationDoseDao
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleDao
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.RoutePointEntity
import com.silverbp.android.core.db.SleepDao
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.mapping.SyncRecordMapper

/**
 * Phase 2 mappers — exercise + medication. Field-tag layout MUST stay
 * byte-identical with iOS [Phase2Mappers.swift].
 *
 * ### exercise_session payload (CBOR int→value)
 *   1: activityKind          (string)
 *   2: startedAtMs           (int)
 *   3: endedAtMs             (int)
 *   4: distanceMeters        (double)
 *   5: stepCount             (int?)
 *   6: averagePaceSecPerKm   (double?)
 *   7: source                (string)
 *   8: note                  (string)
 *   9: createdAtMs           (int)
 *  10: updatedAtMs           (int)
 *  11: caloriesKcal          (double?)
 *  12: elevationGainMeters   (double?, iOS-only data — null on Android)
 *  13: activeDurationMillis  (int, appended v21; absent => wall-clock fallback)
 *  14: heartRateBpm          (int?)
 *  15: caloriesIsEstimate    (bool)
 *  16: heartRateIsEstimate   (bool)
 *  17: distanceUnitRaw       (string?)
 *  18: floors                (int?)
 *  19: rawMetricsJson        (string?)
 *  // hcRecordId / hkWorkoutUUID intentionally NOT synced
 *
 * ### route_point payload
 *   1: sessionId             (string UUID)
 *   2: timestampMs           (int)
 *   3: latitude              (double)
 *   4: longitude             (double)
 *   5: horizontalAccuracy    (double, widened from Float on Android)
 *   6: altitudeMeters        (double?)
 *   7: speedMetersPerSec     (double?)
 *
 * ### medication payload
 *   1: name                  (string)
 *   2: dose                  (string)
 *   3: kindRaw               (string, "medication"|"supplement")
 *   4: memberId              (string, v18 owning member; absent on pre-v18 peers)
 *   5: discontinuedAtMs      (int?, v24; null or absent for active medications)
 *   6: startedAtMs           (int?, v26; unknown for legacy medications)
 *   7: pausedAtMs            (int?, v26)
 *   8: currentRevisionId     (string?, v26)
 *   9: permanentDelete       (bool, v26 tombstones only)
 *
 * ### medication_schedule payload
 *   1: medicationId          (string UUID)
 *   2: daysOfWeekMask        (int, 7-bit ISO)
 *   3: hour                  (int)
 *   4: minute                (int)
 *   5: enabled               (bool)
 *   6: endedAtMs             (int?, v24; formerly enabled at discontinuation)
 *
 * ### medication_dose payload
 *   1: dayStartMs            (int, local-midnight epoch ms)
 *   2: medicationId          (string UUID)
 *   3: scheduledHour         (int)
 *   4: taken                 (bool)
 *   5: updatedAtMs           (int)
 *   6: scheduledMinute       (int, appended v21; absent => 0)
 *   7: scheduleId            (string?, appended v21)
 *   8: revisionId            (string?, appended v26; null = legacy)
 *
 * ### daily_step_log payload
 *   1: steps                 (int)
 *   2: sourceRaw             (string)
 *   3: updatedAtMs           (int)
 *   // pk = dayStartMs (local-midnight epoch ms) — encoded as the SyncRecord
 *   // pk string for parity with iOS (`String(dayStart)`)
 *
 * ### achievement payload
 *   1: unlockedAtMs          (int)
 *   2: notifiedAtMs          (int?, null = unread)
 *   3: unlockedBackfilled    (bool)
 *   4: valueAtUnlock         (int)
 *   // pk = kindRaw (medal id, e.g. "daily.10000")
 */

class ExerciseSessionSyncMapper(
    private val dao: ExerciseDao,
    private val syncDao: SyncDao,
) : SyncRecordMapper<ExerciseSessionEntity> {

    override fun encode(entity: ExerciseSessionEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.activityKind),
            2 to SyncValue.Int64(entity.startedAt),
            3 to SyncValue.Int64(entity.endedAt),
            4 to SyncValue.Double(entity.distanceMeters),
            5 to (entity.stepCount?.let { SyncValue.Int64(it.toLong()) } ?: SyncValue.Null),
            6 to (entity.averagePaceSecPerKm?.let { SyncValue.Double(it) } ?: SyncValue.Null),
            7 to SyncValue.Text(entity.source),
            8 to SyncValue.Text(entity.note),
            9 to SyncValue.Int64(entity.createdAt),
            10 to SyncValue.Int64(entity.updatedAt),
            // caloriesKcal — now populated on Android by gym-machine OCR sessions.
            11 to (entity.caloriesKcal?.let { SyncValue.Double(it) } ?: SyncValue.Null),
            12 to SyncValue.Null, // elevationGainMeters — Android-side absent
            13 to SyncValue.Int64(entity.activeDurationMillis),
            14 to (entity.heartRateBpm?.let { SyncValue.Int64(it.toLong()) } ?: SyncValue.Null),
            15 to SyncValue.Bool(entity.caloriesIsEstimate),
            16 to SyncValue.Bool(entity.heartRateIsEstimate),
            17 to (entity.distanceUnitRaw?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            18 to (entity.floors?.let { SyncValue.Int64(it.toLong()) } ?: SyncValue.Null),
            19 to (entity.rawMetricsJson?.let { SyncValue.Text(it) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.EXERCISE_SESSION,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.EXERCISE_SESSION)
        if (record.isTombstone) {
            dao.delete(record.pk)
            syncDao.upsertTombstone(
                TombstoneEntity(
                    entityType = SyncEntityType.EXERCISE_SESSION.tableName,
                    pk = record.pk,
                    hlc = record.hlc.packed,
                    deletedAt = requireNotNull(record.deletedAt),
                ),
            )
            return
        }
        val p = record.payload
        val existing = dao.findById(record.pk)
        val startedAtMs = (p[2] as? SyncValue.Int64)?.value ?: 0L
        val endedAtMs = (p[3] as? SyncValue.Int64)?.value ?: 0L
        val entity = ExerciseSessionEntity(
            id = record.pk,
            activityKind = (p[1] as? SyncValue.Text)?.value ?: "walking",
            startedAt = startedAtMs,
            endedAt = endedAtMs,
            activeDurationMillis = (p[13] as? SyncValue.Int64)?.value
                ?: existing?.activeDurationMillis
                ?: (endedAtMs - startedAtMs).coerceAtLeast(0L),
            distanceMeters = (p[4] as? SyncValue.Double)?.value ?: 0.0,
            stepCount = (p[5] as? SyncValue.Int64)?.value?.toInt(),
            averagePaceSecPerKm = (p[6] as? SyncValue.Double)?.value,
            source = (p[7] as? SyncValue.Text)?.value ?: "gps",
            note = (p[8] as? SyncValue.Text)?.value ?: "",
            // hcRecordId stays platform-local — keep existing if any.
            hcRecordId = existing?.hcRecordId,
            createdAt = (p[9] as? SyncValue.Int64)?.value ?: 0L,
            updatedAt = (p[10] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
            caloriesKcal = (p[11] as? SyncValue.Double)?.value ?: existing?.caloriesKcal,
            heartRateBpm = (p[14] as? SyncValue.Int64)?.value?.toInt() ?: existing?.heartRateBpm,
            caloriesIsEstimate = (p[15] as? SyncValue.Bool)?.value ?: existing?.caloriesIsEstimate ?: true,
            heartRateIsEstimate = (p[16] as? SyncValue.Bool)?.value ?: existing?.heartRateIsEstimate ?: true,
            distanceUnitRaw = (p[17] as? SyncValue.Text)?.value ?: existing?.distanceUnitRaw,
            floors = (p[18] as? SyncValue.Int64)?.value?.toInt() ?: existing?.floors,
            rawMetricsJson = (p[19] as? SyncValue.Text)?.value ?: existing?.rawMetricsJson,
        )
        if (existing == null) dao.insertSession(entity) else dao.updateSession(entity)
    }
}

class RoutePointSyncMapper(
    private val dao: ExerciseDao,
) : SyncRecordMapper<RoutePointEntity> {

    override fun encode(entity: RoutePointEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.sessionId),
            2 to SyncValue.Int64(entity.timestamp),
            3 to SyncValue.Double(entity.lat),
            4 to SyncValue.Double(entity.lon),
            5 to SyncValue.Double(entity.horizontalAccuracy.toDouble()),
            6 to (entity.altitude?.let { SyncValue.Double(it) } ?: SyncValue.Null),
            7 to (entity.speedMps?.toDouble()?.let { SyncValue.Double(it) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.ROUTE_POINT,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.ROUTE_POINT)
        // route_point doesn't have a native delete-by-id (uses CASCADE from
        // session). Tombstones for route_point alone are rare — skip for now.
        if (record.isTombstone) return
        val p = record.payload
        val sessionId = (p[1] as? SyncValue.Text)?.value ?: return
        // Defer if the parent session isn't present locally yet (FK would fail);
        // ExerciseSession sync should run first. Throwing (vs silently dropping)
        // keeps the peer watermark from advancing past this orphan (QA #5).
        if (dao.findById(sessionId) == null) {
            throw OrphanRecordException("route_point ${record.pk}: parent session $sessionId not present yet")
        }
        val entity = RoutePointEntity(
            id = record.pk,
            sessionId = sessionId,
            timestamp = (p[2] as? SyncValue.Int64)?.value ?: 0L,
            lat = (p[3] as? SyncValue.Double)?.value ?: 0.0,
            lon = (p[4] as? SyncValue.Double)?.value ?: 0.0,
            horizontalAccuracy = ((p[5] as? SyncValue.Double)?.value ?: 0.0).toFloat(),
            altitude = (p[6] as? SyncValue.Double)?.value,
            speedMps = (p[7] as? SyncValue.Double)?.value?.toFloat(),
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.insertPoints(listOf(entity))
    }
}

class MedicationSyncMapper(
    private val dao: MedicationDao,
    private val syncDao: SyncDao,
    private val schedules: MedicationScheduleDao,
    /**
     * Resolves the owner member id for inbound medication records that arrive
     * without a memberId (old peers / pre-v18 backups). Production wires
     * [com.silverbp.android.core.member.MemberRepository.ownerId].
     */
    private val ownerIdProvider: suspend () -> String = { "" },
    private val erase: suspend (TombstoneEntity) -> Unit = { error("Missing medication erasure handler") },
) : SyncRecordMapper<MedicationEntity> {

    override fun encode(entity: MedicationEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.name),
            2 to SyncValue.Text(entity.dose),
            3 to SyncValue.Text(entity.kind),
            4 to SyncValue.Text(entity.memberId),
            5 to (entity.discontinuedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            6 to (entity.startedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            7 to (entity.pausedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            8 to (entity.currentRevisionId?.let { SyncValue.Text(it) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.MEDICATION,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.MEDICATION)
        val existing = dao.findById(record.pk)
        if (record.isTombstone) {
            if (record.erasesMedication) {
                erase(TombstoneEntity(
                    SyncEntityType.MEDICATION.tableName, record.pk, record.hlc.packed,
                    requireNotNull(record.deletedAt), permanentDelete = true,
                ))
                return
            }
            // A v23 delete must never cascade through doses already on this device.
            // A retained parent carries the incoming HLC and is exported as a
            // discontinued medication. Only an unknown ID still needs a tombstone.
            if (existing != null) {
                save(
                    existing.copy(
                        discontinuedAt = existing.discontinuedAt ?: requireNotNull(record.deletedAt),
                        pausedAt = null,
                        hlcUpdatedAt = record.hlc.packed,
                    ),
                )
                return
            }
            syncDao.upsertTombstone(
                TombstoneEntity(
                    entityType = SyncEntityType.MEDICATION.tableName,
                    pk = record.pk,
                    hlc = record.hlc.packed,
                    deletedAt = requireNotNull(record.deletedAt),
                ),
            )
            return
        }
        val p = record.payload
        val discontinuedAt = if (5 in p) (p[5] as? SyncValue.Int64)?.value else existing?.discontinuedAt
        val entity = MedicationEntity(
            id = record.pk,
            name = (p[1] as? SyncValue.Text)?.value ?: "",
            dose = (p[2] as? SyncValue.Text)?.value ?: "",
            kind = (p[3] as? SyncValue.Text)?.value ?: "medication",
            hlcUpdatedAt = record.hlc.packed,
            // Tag 4 (v18). Absent / blank on a pre-v18 peer or backup → owner.
            memberId = (p[4] as? SyncValue.Text)?.value?.takeIf { it.isNotBlank() }
                ?: ownerIdProvider(),
            // A v23 backup defaults to active on a fresh restore. During Merge
            // it has no information that could undo a local discontinuation.
            discontinuedAt = discontinuedAt,
            startedAt = if (6 in p) (p[6] as? SyncValue.Int64)?.value else existing?.startedAt,
            pausedAt = when {
                discontinuedAt != null -> null
                7 !in p -> existing?.pausedAt
                else -> (p[7] as? SyncValue.Int64)?.value
            },
            // An older editor cannot identify the updated prescription.
            currentRevisionId = (p[8] as? SyncValue.Text)?.value?.takeIf { it.isNotBlank() },
        )
        save(entity)
    }

    private suspend fun save(entity: MedicationEntity) {
        dao.upsert(entity)
        val at = entity.discontinuedAt ?: return
        // Leave each schedule's HLC intact so its own record (often stamped
        // with the parent's HLC) can still restore the original time and mask.
        val enabled = schedules.forMedication(entity.id).filter { it.enabled }
        if (enabled.isNotEmpty()) {
            schedules.upsertAll(enabled.map { it.discontinued(at, hlc = null) })
        }
    }
}

class MedicationScheduleSyncMapper(
    private val dao: MedicationScheduleDao,
    private val syncDao: SyncDao,
    private val medications: MedicationDao,
) : SyncRecordMapper<MedicationScheduleEntity> {

    override fun encode(entity: MedicationScheduleEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.medicationId),
            2 to SyncValue.Int64(entity.daysOfWeekMask.toLong()),
            3 to SyncValue.Int64(entity.hour.toLong()),
            4 to SyncValue.Int64(entity.minute.toLong()),
            5 to SyncValue.Bool(entity.enabled),
            6 to (entity.endedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.MEDICATION_SCHEDULE,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.MEDICATION_SCHEDULE)
        if (record.isTombstone) {
            // v23 paired the parent delete with same-HLC schedule deletes.
            // Retain those schedules for historical adherence calculations.
            val existing = dao.findById(record.pk)
            if (existing != null) {
                val parent = medications.findById(existing.medicationId)
                if (parent?.discontinuedAt != null && parent.hlcUpdatedAt == record.hlc.packed) {
                    dao.upsert(existing.discontinued(parent.discontinuedAt, record.hlc.packed))
                    return
                }
            }
            dao.deleteById(record.pk)
            syncDao.upsertTombstone(
                TombstoneEntity(
                    entityType = SyncEntityType.MEDICATION_SCHEDULE.tableName,
                    pk = record.pk,
                    hlc = record.hlc.packed,
                    deletedAt = requireNotNull(record.deletedAt),
                ),
            )
            return
        }
        val p = record.payload
        val medicationId = (p[1] as? SyncValue.Text)?.value ?: return
        val parent = medications.parentForSync(medicationId, syncDao) ?: return
        val endedAt = if (6 !in p && parent.discontinuedAt != null) {
            // An older peer cannot tell whether this disabled slot once ran.
            dao.findById(record.pk)?.takeIf { it.medicationId == medicationId }?.endedAt
        } else {
            (p[6] as? SyncValue.Int64)?.value
        }
        val entity = MedicationScheduleEntity(
            id = record.pk,
            medicationId = medicationId,
            daysOfWeekMask = ((p[2] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            hour = ((p[3] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            minute = ((p[4] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            enabled = endedAt == null && (p[5] as? SyncValue.Bool)?.value == true,
            hlcUpdatedAt = record.hlc.packed,
            endedAt = endedAt,
        )
        dao.upsert(parent.discontinuedAt?.let { entity.discontinued(it, hlc = null) } ?: entity)
    }
}

class AchievementSyncMapper(
    private val dao: AchievementDao,
) : SyncRecordMapper<AchievementEntity> {

    override fun encode(entity: AchievementEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Int64(entity.unlockedAt),
            2 to (entity.notifiedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            3 to SyncValue.Bool(entity.unlockedBackfilled),
            4 to SyncValue.Int64(entity.valueAtUnlock),
        )
        return SyncRecord(
            type = SyncEntityType.ACHIEVEMENT,
            pk = entity.kindRaw,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.ACHIEVEMENT)
        // Achievements are append-only by design; no tombstones.
        if (record.isTombstone) return
        val p = record.payload
        val entity = AchievementEntity(
            kindRaw = record.pk,
            unlockedAt = (p[1] as? SyncValue.Int64)?.value ?: 0L,
            notifiedAt = (p[2] as? SyncValue.Int64)?.value,
            unlockedBackfilled = (p[3] as? SyncValue.Bool)?.value ?: false,
            valueAtUnlock = (p[4] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
        )
        // insertAll(IGNORE) preserves the existing row if the medal is already
        // unlocked locally — matches the evaluator's idempotency guarantee.
        dao.insertAll(listOf(entity))
    }
}

class DailyStepLogSyncMapper(
    private val dao: AchievementDao,
) : SyncRecordMapper<DailyStepLogEntity> {

    override fun encode(entity: DailyStepLogEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Int64(entity.steps.toLong()),
            2 to SyncValue.Text(entity.sourceRaw),
            3 to SyncValue.Int64(entity.updatedAt),
        )
        return SyncRecord(
            type = SyncEntityType.DAILY_STEP_LOG,
            pk = entity.dayStart.toString(),
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.DAILY_STEP_LOG)
        // Step logs are deduplicated by dayStart and never deleted today.
        if (record.isTombstone) return
        val dayStart = record.pk.toLongOrNull() ?: return
        val p = record.payload
        val entity = DailyStepLogEntity(
            dayStart = dayStart,
            steps = ((p[1] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            sourceRaw = (p[2] as? SyncValue.Text)?.value ?: "health_connect",
            updatedAt = (p[3] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.upsertStepLog(entity)
    }
}

/** Cross-platform dose identity. Old records carried only the time of day. */
internal data class DoseIdentity(
    val dayStart: Long,
    val medicationId: String,
    val hour: Int,
    val minute: Int,
    val scheduleId: String?,
) {
    val androidId: String get() = "med-$dayStart-$scheduleId"
}

internal fun SyncRecord.doseIdentity(): DoseIdentity? {
    val medicationId = (payload[2] as? SyncValue.Text)?.value ?: return null
    return DoseIdentity(
        dayStart = (payload[1] as? SyncValue.Int64)?.value ?: 0L,
        medicationId = medicationId,
        hour = (payload[3] as? SyncValue.Int64)?.value?.toInt() ?: 0,
        minute = (payload[6] as? SyncValue.Int64)?.value?.toInt() ?: 0,
        scheduleId = (payload[7] as? SyncValue.Text)?.value?.takeIf { it.isNotBlank() },
    )
}

class MedicationDoseSyncMapper(
    private val dao: MedicationDoseDao,
    private val medications: MedicationDao? = null,
    private val syncDao: SyncDao? = null,
) : SyncRecordMapper<MedicationDoseEntity> {

    override fun encode(entity: MedicationDoseEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Int64(entity.dayStart),
            2 to SyncValue.Text(entity.medicationId),
            3 to SyncValue.Int64(entity.scheduledHour.toLong()),
            4 to SyncValue.Bool(entity.taken),
            5 to SyncValue.Int64(entity.updatedAt),
            6 to SyncValue.Int64(entity.scheduledMinute.toLong()),
            7 to (entity.scheduleId?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            8 to (entity.revisionId?.let { SyncValue.Text(it) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.MEDICATION_DOSE,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.MEDICATION_DOSE)
        // dose has no native delete-by-id today; tombstones unsupported.
        if (record.isTombstone) return
        val key = record.doseIdentity() ?: return
        val (dayStart, medicationId, scheduledHour, scheduledMinute, scheduleId) = key
        if (medications != null && syncDao != null) {
            medications.parentForSync(medicationId, syncDao) ?: return
        }
        // An exact ID wins even for a legacy record: two schedules can share a time.
        // Cross-platform IDs can differ, so then match schedule or the legacy tuple.
        val existing = dao.findById(record.pk) ?: if (scheduleId != null) {
            dao.findBySchedule(dayStart, medicationId, scheduleId)
                ?: dao.findById(key.androidId)
        } else {
            dao.findByContent(dayStart, medicationId, scheduledHour, scheduledMinute)
        }
        if (existing != null && existing.medicationId != medicationId) return
        // B6 LWW gate (in-mapper because dose is content-keyed, not pk-keyed, so
        // the sink-level pk lookup can't find the local row). Drop stale/equal
        // records: a pre-sync local row ("0") always loses to a real inbound HLC.
        if (LwwTables.preserved(record.hlc, existing?.hlcUpdatedAt, null) != null) return
        save(record, existing?.id ?: record.pk, existing?.revisionId)
    }

    /** Restore resolves the same identity and version from its transaction-local batch. */
    internal suspend fun save(record: SyncRecord, id: String, existingRevisionId: String? = null) {
        val p = record.payload
        val (dayStart, medicationId, scheduledHour, scheduledMinute, scheduleId) = requireNotNull(record.doseIdentity())
        val entity = MedicationDoseEntity(
            id = id,
            dayStart = dayStart,
            medicationId = medicationId,
            scheduledHour = scheduledHour,
            scheduledMinute = scheduledMinute,
            scheduleId = scheduleId,
            // An old peer changing taken/skipped must not erase a known
            // snapshot. Never look up the parent's *current* dose here.
            revisionId = existingRevisionId ?: (p[8] as? SyncValue.Text)?.value?.takeIf { it.isNotBlank() },
            taken = (p[4] as? SyncValue.Bool)?.value ?: false,
            updatedAt = (p[5] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.upsert(entity)
    }
}

/**
 * Coach module sync mappers (V11/V10 schema bump).
 *
 * ### coach_plan payload (CBOR int→value)
 *   1: weekStartMs           (int, local-midnight epoch ms)
 *   2: generatedAtMs         (int)
 *   3: ruleVersion           (int)
 *   4: phaseRaw              (string)
 *   5: goalsJson             (string)
 *
 * ### coach_task payload
 *   1: planId                (string UUID)
 *   2: dayOffset             (int)
 *   3: moduleRaw             (string)
 *   4: title                 (string)
 *   5: targetValue           (double?)
 *   6: targetUnit            (string?)
 *   7: intensityRaw          (string)
 *   8: safetyHold            (bool)
 *   9: completedAtMs         (int?)
 *  10: skipped               (bool)
 *  11: movedDayOffset        (int?)
 *
 * ### sleep_log payload
 *   1: durationMin           (int)
 *   2: sourceRaw             (string)
 *   3: updatedAtMs           (int)
 *   // pk = dayStartMs as String
 *
 * ### diet_check payload
 *   1: sodiumLevelRaw        (string, "low"|"mid"|"high")
 *   2: vegServings           (int)
 *   3: sourceRaw             (string)
 *   4: updatedAtMs           (int)
 *   // pk = dayStartMs as String
 */

class CoachPlanSyncMapper(
    private val dao: CoachPlanDao,
) : SyncRecordMapper<CoachPlanEntity> {

    override fun encode(entity: CoachPlanEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Int64(entity.weekStart),
            2 to SyncValue.Int64(entity.generatedAt),
            3 to SyncValue.Int64(entity.ruleVersion.toLong()),
            4 to SyncValue.Text(entity.phaseRaw),
            5 to SyncValue.Text(entity.goalsJson),
        )
        return SyncRecord(
            type = SyncEntityType.COACH_PLAN,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.COACH_PLAN)
        if (record.isTombstone) return
        val p = record.payload
        val entity = CoachPlanEntity(
            id = record.pk,
            weekStart = (p[1] as? SyncValue.Int64)?.value ?: 0L,
            generatedAt = (p[2] as? SyncValue.Int64)?.value ?: 0L,
            ruleVersion = ((p[3] as? SyncValue.Int64)?.value ?: 1L).toInt(),
            phaseRaw = (p[4] as? SyncValue.Text)?.value ?: "initiation",
            goalsJson = (p[5] as? SyncValue.Text)?.value ?: "{}",
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.mergePlan(entity)
    }
}

class CoachTaskSyncMapper(
    private val dao: CoachPlanDao,
) : SyncRecordMapper<CoachTaskEntity> {

    override fun encode(entity: CoachTaskEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.planId),
            2 to SyncValue.Int64(entity.dayOffset.toLong()),
            3 to SyncValue.Text(entity.moduleRaw),
            4 to SyncValue.Text(entity.title),
            5 to (entity.targetValue?.let { SyncValue.Double(it) } ?: SyncValue.Null),
            6 to (entity.targetUnit?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            7 to SyncValue.Text(entity.intensityRaw),
            8 to SyncValue.Bool(entity.safetyHold),
            9 to (entity.completedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            10 to SyncValue.Bool(entity.skipped),
            11 to (entity.movedDayOffset?.let { SyncValue.Int64(it.toLong()) } ?: SyncValue.Null),
        )
        return SyncRecord(
            type = SyncEntityType.COACH_TASK,
            pk = entity.id,
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.COACH_TASK)
        if (record.isTombstone) return
        val p = record.payload
        val planId = (p[1] as? SyncValue.Text)?.value ?: return
        // FK to coach_plan — defer orphan tasks. Throwing (vs silently dropping)
        // holds the peer watermark so the task is re-shipped once the parent
        // plan has landed, instead of being lost (QA #5).
        if (dao.findPlanById(planId) == null) {
            throw OrphanRecordException("coach_task ${record.pk}: parent plan $planId not present yet")
        }
        val entity = CoachTaskEntity(
            id = record.pk,
            planId = planId,
            dayOffset = ((p[2] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            moduleRaw = (p[3] as? SyncValue.Text)?.value ?: "exercise",
            title = (p[4] as? SyncValue.Text)?.value ?: "",
            targetValue = (p[5] as? SyncValue.Double)?.value,
            targetUnit = (p[6] as? SyncValue.Text)?.value,
            intensityRaw = (p[7] as? SyncValue.Text)?.value ?: "light",
            safetyHold = (p[8] as? SyncValue.Bool)?.value ?: false,
            completedAt = (p[9] as? SyncValue.Int64)?.value,
            // Tags 10/11 added later — peers that predate them fall back to the
            // entity defaults (not skipped, no move) for backward compatibility.
            skipped = (p[10] as? SyncValue.Bool)?.value ?: false,
            movedDayOffset = (p[11] as? SyncValue.Int64)?.value?.toInt(),
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.insertTasks(listOf(entity))
    }
}

class SleepLogSyncMapper(
    private val dao: SleepDao,
) : SyncRecordMapper<SleepLogEntity> {

    override fun encode(entity: SleepLogEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Int64(entity.durationMin.toLong()),
            2 to SyncValue.Text(entity.sourceRaw),
            3 to SyncValue.Int64(entity.updatedAt),
        )
        return SyncRecord(
            type = SyncEntityType.SLEEP_LOG,
            pk = entity.dayStart.toString(),
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.SLEEP_LOG)
        if (record.isTombstone) return
        val dayStart = record.pk.toLongOrNull() ?: return
        val p = record.payload
        val entity = SleepLogEntity(
            dayStart = dayStart,
            durationMin = ((p[1] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            sourceRaw = (p[2] as? SyncValue.Text)?.value ?: "manual",
            updatedAt = (p[3] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
        )
        dao.upsert(entity)
    }
}

class DietCheckSyncMapper(
    private val dao: DietDao,
) : SyncRecordMapper<DietCheckEntity> {

    override fun encode(entity: DietCheckEntity, hlc: Hlc): SyncRecord {
        val payload = mutableMapOf<Int, SyncValue>(
            1 to SyncValue.Text(entity.sodiumLevelRaw),
            2 to SyncValue.Int64(entity.vegServings.toLong()),
            3 to SyncValue.Text(entity.sourceRaw),
            4 to SyncValue.Int64(entity.updatedAt),
        )
        return SyncRecord(
            type = SyncEntityType.DIET_CHECK,
            pk = entity.dayStart.toString(),
            hlc = hlc,
            deletedAt = null,
            payload = payload,
        )
    }

    override suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.DIET_CHECK)
        val dayStart = record.pk.toLongOrNull() ?: return
        if (dayStart.toString() != record.pk) return
        if (record.isTombstone) {
            dao.clearFoodRollup(
                dayStart,
                TombstoneEntity(record.type.tableName, record.pk, record.hlc.packed, requireNotNull(record.deletedAt)),
            )
            return
        }
        val p = record.payload
        val entity = DietCheckEntity(
            dayStart = dayStart,
            sodiumLevelRaw = (p[1] as? SyncValue.Text)?.value ?: "mid",
            vegServings = ((p[2] as? SyncValue.Int64)?.value ?: 0L).toInt(),
            sourceRaw = (p[3] as? SyncValue.Text)?.value ?: "manual",
            updatedAt = (p[4] as? SyncValue.Int64)?.value ?: 0L,
            hlcUpdatedAt = record.hlc.packed,
        )
        if (entity.sourceRaw == "food") dao.upsertFoodRollup(entity) else dao.upsert(entity)
    }
}
