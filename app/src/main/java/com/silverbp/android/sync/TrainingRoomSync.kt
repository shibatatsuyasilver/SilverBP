package com.silverbp.android.sync

import com.silverbp.android.core.db.LocalSyncMutationDao
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.TrainingDao
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import java.time.LocalDate

/** Only installed for owner data. LAN care adapters never receive these DAOs. */
class TrainingSyncMappers internal constructor(
    private val dao: TrainingDao,
    private val mutations: LocalSyncMutationDao,
    private val sync: SyncDao,
    private val ownerId: suspend () -> String?,
    private val transaction: suspend (suspend () -> Unit) -> Unit = { it() },
) {
    constructor(db: SilverBpDatabase) : this(
        db.trainingDao(), db.localSyncMutationDao(), db.syncDao(),
        { db.memberDao().getOwner()?.id }, { block -> db.withGatedTransaction { block() } },
    )

    /** Repair v28 rows created before HLC writes shipped. Persist once, including
     * for backups, so exporting an unchanged database twice cannot create edits. */
    internal suspend fun snapshot(clock: HlcClock): List<SyncRecord> {
        val rows = mutableListOf<SyncRecord>()
        suspend fun version(id: String, value: String, stamp: suspend (String, String) -> Unit): Hlc =
            if (value == "0" || value == Hlc.ZERO.packed) clock.next().also { stamp(id, it.packed) }
            else Hlc(value)

        transaction {
            val owner = ownerId() ?: return@transaction
            dao.profile(owner)?.let {
                val hlc = version(it.id, it.hlcUpdatedAt, mutations::stampTrainingProfile)
                rows += TrainingProfileSyncMapper.encode(it, hlc)
            }
            for (row in dao.feedbackInRange(owner, Long.MIN_VALUE, Long.MAX_VALUE)) {
                val hlc = version(row.id, row.hlcUpdatedAt, mutations::stampTrainingFeedback)
                rows += TrainingFeedbackSyncMapper.encode(row, hlc)
            }
            for (row in dao.allWeeks(owner)) {
                val hlc = version(row.id, row.hlcUpdatedAt, mutations::stampTrainingWeek)
                rows += TrainingWeekSyncMapper.encode(row, hlc)
            }
            // Phase 2 could leave links behind after a workout deletion. Drop
            // those links and let matching recompute any affected task credit.
            val matches = dao.allMatches(owner)
            val affected = matches.filterNot { it.hasWorkout }.mapTo(mutableSetOf()) { it.match.taskId }
            for (task in dao.allTasks(owner)) {
                val row = if (task.taskId in affected && task.statusRaw in setOf("completed", "partial")) {
                    task.copy(statusRaw = "planned")
                } else task
                val hlc = version(row.taskId, row.hlcUpdatedAt, mutations::stampTrainingTask)
                rows += TrainingTaskDetailSyncMapper.encode(row, hlc)
            }
            for ((row, hasWorkout) in matches) {
                if (!hasWorkout) continue
                val hlc = version(row.id, row.hlcUpdatedAt, mutations::stampTrainingMatch)
                rows += TrainingTaskSessionSyncMapper.encode(row, hlc)
            }
            for (row in dao.allCheckins(owner)) {
                val hlc = version(row.id, row.hlcUpdatedAt, mutations::stampTrainingCheckin)
                rows += TrainingCheckinSyncMapper.encode(row, hlc)
            }
        }
        return rows
    }

    /** F04 already resolved the owner, revision collisions and dependencies in
     * its transaction. Incremental application must instead check the live rows. */
    internal suspend fun apply(record: SyncRecord, restoring: Boolean) {
        if (record.isTombstone) {
            mutations.deleteTrainingWithTombstone(record.type, record.pk, record.hlc.packed, requireNotNull(record.deletedAt))
            return
        }
        val owner = if (restoring) null else (ownerId() ?: throw OrphanRecordException("Missing training owner"))
        suspend fun checkWorkout(type: String, id: String) {
            if (!restoring && !dao.hasWorkout(type, id)) throw OrphanRecordException("Missing workout")
        }
        when (record.type) {
            TRAINING_PROFILE -> {
                val profile = requireNotNull(TrainingProfileSyncMapper.decode(record))
                require(restoring || profile.ownerId == owner)
                dao.saveProfile(profile)
            }
            TRAINING_FEEDBACK -> {
                val feedback = requireNotNull(TrainingFeedbackSyncMapper.decode(record))
                require(restoring || feedback.ownerId == owner)
                checkWorkout(feedback.sessionType, feedback.sessionId)
                dao.saveFeedback(feedback)
            }
            TRAINING_WEEK -> {
                val week = requireNotNull(TrainingWeekSyncMapper.decode(record))
                require(restoring || week.ownerId == owner)
                if (restoring) {
                    dao.upsertWeek(week)
                } else {
                    // Use the same whole-revision conflict rule as Merge.
                    val revisions = TrainingRestoreIndex()
                    for (local in dao.revisions(week.ownerId, week.weekStartLocalDate)) {
                        revisions.putWeek(local.id, local.ownerId, local.weekStartLocalDate, local.revision, local.statusRaw)
                    }
                    val resolved = requireNotNull(revisions.resolve(record, week.ownerId, week.ownerId))
                    dao.upsertWeek(requireNotNull(TrainingWeekSyncMapper.decode(resolved)))
                }
            }
            TRAINING_TASK_DETAIL -> {
                val task = requireNotNull(TrainingTaskDetailSyncMapper.decode(record))
                if (owner != null) {
                    val week = dao.week(owner, task.trainingWeekId) ?: throw OrphanRecordException("Missing week")
                    val monday = LocalDate.parse(week.weekStartLocalDate)
                    require(LocalDate.parse(task.effectiveDate) in monday..monday.plusDays(6))
                    dao.task(owner, task.taskId)?.let { require(it.trainingWeekId == task.trainingWeekId) }
                }
                dao.upsertTask(task)
            }
            TRAINING_TASK_SESSION -> {
                val link = requireNotNull(TrainingTaskSessionSyncMapper.decode(record))
                if (owner != null) {
                    val task = dao.task(owner, link.taskId) ?: throw OrphanRecordException("Missing task")
                    require(task.trainingTypeRaw == link.sessionType)
                    if (dao.week(owner, task.trainingWeekId)?.statusRaw == "superseded" &&
                        dao.matchId(owner, link.sessionType, link.sessionId) != null
                    ) return
                }
                checkWorkout(link.sessionType, link.sessionId)
                dao.saveAllocations(listOf(link))
            }
            TRAINING_CHECKIN -> {
                val checkin = requireNotNull(TrainingCheckinSyncMapper.decode(record))
                require(restoring || checkin.ownerId == owner)
                dao.saveCheckin(checkin)
            }
            else -> error("Expected a training record")
        }
    }

    /** Older backups may only carry the workout tombstone. Delete its live
     * feedback and match atomically even when their own markers are absent. */
    internal suspend fun deleteWorkout(record: SyncRecord, delete: suspend () -> Unit) = transaction {
        val type = if (record.type == EXERCISE_SESSION) "cardio" else "strength"
        val key = "$type:${record.pk}"
        val markers = mutations.removeWorkoutTraining(key, record.hlc.packed, requireNotNull(record.deletedAt))
        for (marker in markers) {
            if (marker.hlc > sync.tombstoneFor(marker.entityType, key)?.hlc.orEmpty()) {
                sync.upsertTombstone(marker)
            }
        }
        delete()
    }
}
