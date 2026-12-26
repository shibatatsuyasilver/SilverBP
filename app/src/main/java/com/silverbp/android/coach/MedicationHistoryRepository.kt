package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationDoseDao
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleDao
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.db.resolveRevision
import com.silverbp.android.core.db.status
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class MedicationEditData(
    val medication: MedicationEntity,
    val schedules: List<MedicationScheduleEntity>,
)

class MedicationTimeline(
    val medication: MedicationEntity,
    val revisions: List<MedicationRevisionEntity>,
    val doses: List<MedicationDoseEntity>,
) {
    private val snapshots = revisions.associateBy { it.id }

    /** A missing, unresolved or foreign link always renders as an unknown historical dose. */
    fun revisionFor(dose: MedicationDoseEntity): MedicationRevisionEntity? =
        dose.takeIf { it.medicationId == medication.id }?.resolveRevision(snapshots)
}

/**
 * A pre-schedule-ID log can match a time only if both sides have a single
 * candidate. Never reuse one legacy log for two reminders at the same time.
 */
internal fun legacyDoseForSlot(
    slot: MedicationScheduleEntity,
    schedules: List<MedicationScheduleEntity>,
    dayLogs: List<MedicationDoseEntity>,
    date: LocalDate,
): MedicationDoseEntity? {
    val log = dayLogs.singleOrNull {
        it.medicationId == slot.medicationId && it.scheduleId == null &&
            it.scheduledHour == slot.hour && it.scheduledMinute == slot.minute
    } ?: return null
    if (schedules.any { other ->
            other.medicationId == slot.medicationId && other.id != slot.id &&
                (MedicationActionReceiver.doseId(log.dayStart, other.id) == log.id ||
                    (other.hour == slot.hour && other.minute == slot.minute && other.enabled &&
                        other.endedAt == null && DayOfWeekMask.contains(other.daysOfWeekMask, date.dayOfWeek)))
        }) return null
    return log
}

/** Single write path for prescriptions and their dose links. All DB mutations commit together. */
class MedicationHistoryRepository(
    private val medications: MedicationDao,
    private val schedules: MedicationScheduleDao,
    private val revisions: MedicationRevisionDao,
    private val doses: MedicationDoseDao,
    private val currentMemberId: suspend () -> String,
    private val ownerMemberId: suspend () -> String,
    private val localSync: LocalSyncWriter? = null,
    private val writeTombstone: suspend (TombstoneEntity) -> Unit = {},
    private val inTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val cancelReminder: (scheduleId: String) -> Unit = {},
    private val reschedule: suspend (medicationId: String) -> Unit = {},
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    @Volatile private var legacyBackfillChecked = false

    fun observeForMember(memberId: String): Flow<List<MedicationEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(medications.observeForMember(memberId))
    }

    /** Keep discontinued parents available to member-scoped dose reports. */
    fun observeHistoryForMember(memberId: String): Flow<List<MedicationEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(medications.observeHistoryForMember(memberId))
    }

    fun observeSchedulesForMember(memberId: String): Flow<List<MedicationScheduleEntity>> = flow {
        ensureLegacyBackfilled()
        emitAll(schedules.observeForMember(memberId))
    }

    suspend fun findForCurrentMember(medicationId: String): MedicationEditData? {
        ensureLegacyBackfilled()
        val memberId = currentMemberId()
        val medication = medications.findById(medicationId)
            ?.takeIf { it.memberId == memberId && it.discontinuedAt == null }
            ?: return null
        return MedicationEditData(
            medication = medication,
            schedules = schedules.forMedication(medicationId),
        )
    }

    fun observeDoseRevisions(memberId: String, dayStart: Long): Flow<List<MedicationRevisionEntity>> =
        revisions.observeDoseRevisions(memberId, dayStart)

    fun observeTimeline(memberId: String, medicationId: String): Flow<MedicationTimeline?> = flow {
        ensureLegacyBackfilled()
        emitAll(revisions.observeHistory(memberId, medicationId).map { rows ->
            rows?.let {
                MedicationTimeline(
                    it.medication,
                    it.revisions.sortedWith(compareByDescending<MedicationRevisionEntity> { r -> r.effectiveAt }
                        .thenByDescending { r -> r.recordedAt }.thenByDescending { r -> r.hlcUpdatedAt }),
                    it.doses.sortedWith(compareByDescending<MedicationDoseEntity> { d -> d.dayStart }
                        .thenByDescending { d -> d.scheduledHour }.thenByDescending { d -> d.scheduledMinute }),
                )
            }
        })
    }

    suspend fun saveForCurrentMember(
        medication: MedicationEntity,
        scheduleRows: List<MedicationScheduleEntity>,
        reason: String? = null,
        editing: Boolean = medication.currentRevisionId != null,
    ): Boolean {
        ensureLegacyBackfilled()
        val member = currentMemberId()
        val slots = MedicationRevisionEntity.encodeSchedules(scheduleRows)
        if (medication.name.isBlank() || medication.discontinuedAt != null ||
            !MedicationRevisionEntity.validSchedules(slots)) return false
        var saved = false
        var refresh = false
        val removedIds = mutableListOf<String>()
        inTransaction {
            val existing = medications.findById(medication.id)
            if (editing && existing == null) return@inTransaction
            if (existing != null && (existing.memberId != member || existing.discontinuedAt != null ||
                    (editing && medication.currentRevisionId != existing.currentRevisionId))) return@inTransaction

            val previous = schedules.forMedication(medication.id)
            val existingById = previous.associateBy { it.id }
            if (scheduleRows.any { it.id !in existingById && schedules.findById(it.id) != null }) return@inTransaction

            val now = nowMs()
            val start = if (existing == null) medication.startedAt ?: now else existing.startedAt
            if (start != null && start > now) return@inTransaction
            val doseChanged = existing?.dose != medication.dose
            val timesChanged = MedicationRevisionEntity.encodeSchedules(previous) != slots
            val change = when {
                existing == null -> MedicationChange.START
                doseChanged && timesChanged -> MedicationChange.DOSE_AND_SCHEDULE
                doseChanged -> MedicationChange.DOSE
                timesChanged -> MedicationChange.SCHEDULE
                medication.kind != existing.kind || medication.name != existing.name -> MedicationChange.EDIT
                existing.currentRevisionId == null -> MedicationChange.BASELINE
                else -> {
                    saved = true
                    return@inTransaction
                }
            }
            val hlc = localSync?.nextHlc()
            val updated = medication.copy(
                memberId = member,
                startedAt = start,
                pausedAt = existing?.pausedAt,
                hlcUpdatedAt = hlc ?: existing?.hlcUpdatedAt ?: medication.hlcUpdatedAt,
            )
            append(updated, slots, change, reason, if (existing == null) requireNotNull(start) else now, now)
            val rows = scheduleRows.map { row ->
                row.copy(
                    medicationId = medication.id,
                    hlcUpdatedAt = hlc ?: existingById[row.id]?.hlcUpdatedAt ?: row.hlcUpdatedAt,
                    endedAt = null,
                )
            }
            if (rows.isNotEmpty()) schedules.upsertAll(rows)
            removedIds += existingById.keys - rows.map { it.id }.toSet()
            for (id in removedIds) {
                schedules.deleteById(id)
                if (hlc != null) {
                    writeTombstone(TombstoneEntity(SyncEntityType.MEDICATION_SCHEDULE.tableName, id, hlc, now))
                }
            }
            saved = true
            refresh = updated.pausedAt == null
        }
        removedIds.forEach(cancelReminder)
        if (refresh) reschedule(medication.id)
        return saved
    }

    suspend fun pause(medicationId: String, reason: String? = null): Boolean =
        transition(medicationId, MedicationChange.PAUSE, reason)

    suspend fun resume(medicationId: String, reason: String? = null): Boolean =
        transition(medicationId, MedicationChange.RESUME, reason)

    suspend fun discontinue(medicationId: String, at: Long, reason: String? = null): Boolean =
        transition(medicationId, MedicationChange.DISCONTINUE, reason, at)

    /** Existing removal calls retain their non-destructive semantics. */
    suspend fun delete(medicationId: String) {
        discontinue(medicationId, nowMs())
    }

    private suspend fun transition(
        medicationId: String,
        change: String,
        reason: String?,
        at: Long? = null,
    ): Boolean {
        ensureLegacyBackfilled()
        val member = currentMemberId()
        var changed = false
        val cancelled = mutableListOf<String>()
        inTransaction {
            val med = medications.findById(medicationId) ?: return@inTransaction
            if (med.memberId != member || med.discontinuedAt != null) return@inTransaction
            val now = nowMs()
            val effective = at ?: now
            if (effective > now || (med.startedAt != null && effective < med.startedAt)) return@inTransaction
            val updated = when (change) {
                MedicationChange.PAUSE -> if (med.pausedAt == null) med.copy(pausedAt = now) else return@inTransaction
                MedicationChange.RESUME -> if (med.pausedAt != null) med.copy(pausedAt = null) else return@inTransaction
                MedicationChange.DISCONTINUE -> med.copy(pausedAt = null, discontinuedAt = effective)
                else -> return@inTransaction
            }
            val rows = schedules.forMedication(medicationId)
            val hlc = localSync?.nextHlc()
            // Pause retains all enabled flags. A discontinued snapshot describes the slots that ended.
            append(updated.copy(hlcUpdatedAt = hlc ?: med.hlcUpdatedAt),
                MedicationRevisionEntity.encodeSchedules(rows), change, reason, effective, now)
            if (change == MedicationChange.DISCONTINUE && rows.isNotEmpty()) {
                schedules.upsertAll(rows.map { it.discontinued(effective, hlc) })
            }
            if (change != MedicationChange.RESUME) rows.mapTo(cancelled) { it.id }
            changed = true
        }
        cancelled.forEach(cancelReminder)
        if (changed && change == MedicationChange.RESUME) reschedule(medicationId)
        return changed
    }

    suspend fun permanentlyDelete(medicationId: String, confirmed: Boolean): Boolean {
        if (!confirmed) return false
        ensureLegacyBackfilled()
        val member = currentMemberId()
        var removed = false
        val cancelled = mutableListOf<String>()
        inTransaction {
            val med = medications.findById(medicationId) ?: return@inTransaction
            if (med.memberId != member) return@inTransaction
            schedules.forMedication(medicationId).mapTo(cancelled) { it.id }
            // One parent tombstone cascades atomically on both ends. A pre-v26
            // medication tombstone only indicated a discontinuation.
            revisions.deleteMedication(medicationId)
            if (localSync != null) {
                writeTombstone(TombstoneEntity(SyncEntityType.MEDICATION.tableName,
                    medicationId, localSync.nextHlc(), nowMs(), permanentDelete = true))
            }
            removed = true
        }
        cancelled.forEach(cancelReminder)
        return removed
    }

    /**
     * Today, coach and notification actions all write through this gate. Correcting
     * an existing entry only changes taken and update metadata, even after an edit.
     * Legacy entries remain unlinked. An old notification cannot assign a newer Rx.
     */
    suspend fun recordDose(dose: MedicationDoseEntity) {
        val scheduleId = dose.scheduleId ?: return
        inTransaction {
            val med = medications.findById(dose.medicationId) ?: return@inTransaction
            val schedule = schedules.findById(scheduleId) ?: return@inTransaction
            val now = nowMs()
            if (!MedicationReminderScheduler.canRemind(schedule, med, now)) return@inTransaction
            val snapshot = med.currentRevisionId?.let { revisions.findById(it) }
            // A notification from before the first edit has no version ID. Only
            // a baseline captured by another log can still describe that intent.
            if (dose.revisionId != med.currentRevisionId &&
                !(dose.revisionId == null && snapshot?.changeType == MedicationChange.BASELINE &&
                    snapshot.medicationId == med.id)) return@inTransaction
            val localZone = zone()
            val today = Instant.ofEpochMilli(now).atZone(localZone).toLocalDate()
            if (dose.dayStart != today.atStartOfDay(localZone).toInstant().toEpochMilli() ||
                !DayOfWeekMask.contains(schedule.daysOfWeekMask, today.dayOfWeek)) return@inTransaction
            val rows = schedules.forMedication(med.id)
            val existing = doses.findById(dose.id)
                ?: doses.findBySchedule(dose.dayStart, med.id, scheduleId)
                ?: legacyDoseForSlot(schedule, rows, doses.forDay(dose.dayStart), today)
            if (existing != null) {
                if (existing.medicationId != med.id || existing.dayStart != dose.dayStart ||
                    (existing.scheduleId != null && existing.scheduleId != scheduleId)) return@inTransaction
                doses.upsert(existing.copy(taken = dose.taken, updatedAt = now,
                    hlcUpdatedAt = localSync?.nextHlc() ?: existing.hlcUpdatedAt))
                return@inTransaction
            }
            if (schedule.hour != dose.scheduledHour || schedule.minute != dose.scheduledMinute) return@inTransaction
            val hlc = localSync?.nextHlc()
            val slots = MedicationRevisionEntity.encodeSchedules(rows)
            val revision = if (snapshot != null && snapshot.medicationId == med.id &&
                snapshot.status == MedicationStatus.ACTIVE && snapshot.dose == med.dose &&
                snapshot.name == med.name && snapshot.kind == med.kind && snapshot.schedulesJson == slots) {
                snapshot.id
            } else {
                // Pre-v26 medication or an unversioned change from an older peer.
                // Only a newly recorded dose may use this first known snapshot.
                append(med.copy(hlcUpdatedAt = hlc ?: med.hlcUpdatedAt),
                    slots, MedicationChange.BASELINE, null, now, now)
            }
            doses.upsert(dose.copy(revisionId = revision, updatedAt = now, hlcUpdatedAt = hlc ?: dose.hlcUpdatedAt))
        }
    }

    private suspend fun append(
        med: MedicationEntity,
        slots: String,
        change: String,
        reason: String?,
        effective: Long,
        now: Long,
    ): String {
        val id = UUID.randomUUID().toString()
        medications.upsert(med.copy(currentRevisionId = id))
        revisions.insert(
            MedicationRevisionEntity(
                id = id, medicationId = med.id, name = med.name, dose = med.dose, kind = med.kind,
                schedulesJson = slots, startedAt = med.startedAt, discontinuedAt = med.discontinuedAt,
                status = med.status, changeType = change, reason = reason?.trim()?.takeIf { it.isNotEmpty() },
                effectiveAt = effective, recordedAt = now, hlcUpdatedAt = med.hlcUpdatedAt,
            ),
        )
        return id
    }

    suspend fun ensureLegacyBackfilled() {
        if (legacyBackfillChecked) return
        if (medications.countBlankMemberIds() > 0) {
            medications.backfillBlankMemberIds(
                ownerId = ownerMemberId(),
                hlc = localSync?.nextHlc(),
            )
        }
        reconcileOrphans()
        legacyBackfillChecked = true
    }

    /**
     * Re-home medications whose [MedicationEntity.memberId] resolves to no member
     * row back to the local owner, so a cross-device import that stranded a
     * medication under a foreign/absent member doesn't leave it invisible to the
     * member-scoped manage screen (and thus undeletable). A genuine family
     * member's medication (its member row exists) is left untouched.
     *
     * Unlike [ensureLegacyBackfilled] this is NOT gated by the once-per-process
     * flag, so callers can force a fresh sweep right after an import even when the
     * lazy backfill has already run earlier this session.
     */
    suspend fun reconcileOrphans() {
        if (medications.countOrphanedMemberIds() > 0) {
            medications.rehomeOrphanedMedications(
                ownerId = ownerMemberId(),
                hlc = localSync?.nextHlc(),
            )
        }
    }
}
