package com.silverbp.android.training

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.PrimaryGoal
import com.silverbp.android.settings.TrainingStyle
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The injected owner lookup must follow the device owner across restores, never the family switcher. */
class TrainingRepository(
    private val db: SilverBpDatabase,
    private val ownerId: suspend () -> String,
    private val settings: suspend () -> UserSettings,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    internal val localSync: LocalSyncWriter? = null,
) {
    private val dao = db.trainingDao()
    private val strength = StrengthWorkoutRepository(db.strengthWorkoutDao(), db.exerciseLibraryDao())

    fun changes(): Flow<Unit> = db.invalidationTracker.createFlow(
        "member", "training_profile", "training_checkin", "training_week", "training_task_detail",
        "training_task_session", "training_feedback", "coach_plan", "coach_task",
        "exercise_session", "strength_workout_session", "exercise_catalog_item", "set_log",
        "bp_reading", "bp_workout_association", "strength_workout_template", "strength_workout_template_item",
    ).map { Unit }

    suspend fun savedProfile(): TrainingProfileEntity? = dao.profile(ownerId())

    /** DataStore is a source of questionnaire defaults only. A confirmed profile is authoritative. */
    suspend fun profile(): TrainingProfileEntity {
        val owner = ownerId()
        val current = dao.profile(owner)
        if (current != null && current.assessmentVersion > 0) return current
        val draft = (current ?: TrainingProfileEntity(owner, createdAt = nowMillis())).prefill(settings())
        if (draft == current) return draft
        return db.withGatedTransaction {
            val latest = dao.profile(owner)
            if (latest != null && latest != current) return@withGatedTransaction latest
            draft.stamped().also { dao.saveProfile(it) }
        }
    }

    private fun TrainingProfileEntity.stamped() =
        copy(updatedAt = nowMillis(), hlcUpdatedAt = localSync?.nextHlc() ?: "0")

    suspend fun saveProfile(profile: TrainingProfileEntity) {
        require(profile.ownerId == ownerId() && profile.id == profile.ownerId)
        require(profile.availableDaysMask in 1..127 && profile.availableMinutes in 1..1440)
        require(profile.recentDaysPerWeek in 0..7 && profile.breakDays >= 0)
        require(profile.cardioExperienceMonths >= 0 && profile.strengthExperienceMonths >= 0)
        require(ExperienceLevel.fromRaw(profile.cardioLevel) != null && ExperienceLevel.fromRaw(profile.strengthLevel) != null)
        dao.saveProfile(profile.stamped())
    }

    /** Recomputing a report must never overwrite a more recent user decision or change a confirmed level. */
    suspend fun saveSuggestions(expected: TrainingProfileEntity, updated: TrainingProfileEntity) {
        val suggested = expected.copy(
            pendingCardioLevel = updated.pendingCardioLevel,
            pendingStrengthLevel = updated.pendingStrengthLevel,
            cardioEstimatedLevel = updated.cardioEstimatedLevel,
            strengthEstimatedLevel = updated.strengthEstimatedLevel,
        )
        if (expected.assessmentVersion == 0 || suggested == expected || expected.ownerId != ownerId()) return
        db.withGatedTransaction {
            if (dao.profile(expected.ownerId) == expected) dao.saveProfile(suggested.stamped())
        }
    }

    suspend fun checkin(localDate: String) = dao.checkin(ownerId(), localDate)

    suspend fun saveCheckin(checkin: TrainingCheckinEntity) {
        require(checkin.ownerId == ownerId())
        LocalDate.parse(checkin.localDate)
        ZoneId.of(checkin.zoneId)
        require(checkin.readinessRaw in setOf("ready", "tired", "rest", "pain", "emergency"))
        validateRatings(checkin.fatigueLevel, checkin.sorenessLevel)
        dao.saveCheckin(checkin.copy(
            id = "${checkin.ownerId}:${checkin.localDate}", updatedAt = nowMillis(),
            hlcUpdatedAt = localSync?.nextHlc() ?: "0",
        ))
    }

    suspend fun deleteCheckin(localDate: String) {
        val owner = ownerId()
        if (localSync == null) dao.deleteCheckin(owner, localDate)
        else localSync.delete(SyncEntityType.TRAINING_CHECKIN, "$owner:$localDate")
    }

    suspend fun feedback(sessionType: String, sessionId: String) = dao.feedback(ownerId(), sessionType, sessionId)

    suspend fun recentFeedback(startInclusive: Long, endInclusive: Long) =
        dao.recentFeedback(ownerId(), startInclusive, endInclusive)

    suspend fun saveFeedback(feedback: TrainingFeedbackEntity) {
        val owner = ownerId()
        require(feedback.ownerId.isBlank() || feedback.ownerId == owner)
        val type = feedback.sessionType
        val id = feedback.sessionId
        db.withGatedTransaction {
            val duration = workoutDuration(type, id)
            val old = dao.feedback(owner, type, id)
            val row = feedback.copy(ownerId = owner).forStorage(old, duration, nowMillis())
            dao.saveFeedback(row.copy(hlcUpdatedAt = localSync?.nextHlc() ?: "0"))
        }
    }

    suspend fun deleteFeedback(sessionType: String, sessionId: String) {
        val owner = ownerId()
        db.withGatedTransaction {
            if (localSync == null) dao.deleteFeedback(owner, sessionType, sessionId)
            else dao.feedback(owner, sessionType, sessionId)?.let {
                localSync.delete(SyncEntityType.TRAINING_FEEDBACK, it.id)
            }
        }
    }

    private suspend fun workoutDuration(type: String, id: String): Long = when (type) {
        "cardio" -> requireNotNull(db.exerciseDao().findById(id)).toDomain().trainingMillis
        "strength" -> requireNotNull(db.strengthWorkoutDao().sessionById(id)).let {
            (it.endedAt - it.startedAt).coerceAtLeast(0)
        }
        else -> throw IllegalArgumentException("Unknown workout type")
    }

    /**
     * Half-open start-time range, including full coach weeks intersecting it. Room batches
     * relation lookups for plans and strength sets. No routes or per-session lookups are needed.
     */
    suspend fun history(
        startInclusive: Long,
        endExclusive: Long,
        zoneId: ZoneId,
        reviewSafety: TrainingSafety? = null,
    ): TrainingHistory {
        require(startInclusive < endExclusive)
        val owner = ownerId()
        val first = Instant.ofEpochMilli(startInclusive).atZone(zoneId).toLocalDate()
        val last = Instant.ofEpochMilli(endExclusive - 1).atZone(zoneId).toLocalDate()
        val monday = first.with(DayOfWeek.MONDAY)
        // A review reads from a Monday through now. Include next week's accepted
        // tasks for recovery across the Sunday/Monday boundary.
        val through = last.with(DayOfWeek.SUNDAY).plusWeeks(if (reviewSafety == null) 0 else 1)
        return db.withGatedTransaction {
            val history = TrainingHistory(
                cardio = dao.cardioSessions(startInclusive, endExclusive).map { it.toDomain() },
                strength = strength.sessionsWithSets(startInclusive, endExclusive),
                feedback = dao.feedbackInRange(owner, startInclusive, endExclusive),
                checkins = dao.checkins(owner, first.toString(), last.toString()),
                plans = dao.plansWithTasks(monday.atStartOfDay(zoneId).toInstant().toEpochMilli(), endExclusive)
                    .map { it.plan.toDomain(it.tasks) },
                taskDetails = dao.taskDetails(owner, monday.toString(), through.toString()),
                recentBpFlag = reviewSafety != null && dao.elevatedDuring(
                    owner, last.with(DayOfWeek.MONDAY).minusWeeks(2).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                    endExclusive, TrainingSafetyPolicy.CAUTION_SYSTOLIC, TrainingSafetyPolicy.CAUTION_DIASTOLIC,
                ),
                officialWeeks = dao.officialWeeks(owner, monday.toString(), through.toString()),
                previousCardioEnd = dao.previousCardioEnd(startInclusive),
                previousStrengthEnd = dao.previousStrengthEnd(startInclusive),
            )
            if (reviewSafety == null) history else {
                require(first == monday && startInclusive == first.atStartOfDay(zoneId).toInstant().toEpochMilli())
                reconcile(history, owner, first, last, zoneId, endExclusive - 1, reviewSafety)
            }
        }
    }

    /** Called on both workout save paths. A subsequent review also catches imports and missed writes. */
    internal suspend fun matchCurrentWeek(zone: ZoneId = ZoneId.systemDefault()) {
        val now = nowMillis()
        val owner = ownerId()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val monday = today.with(DayOfWeek.MONDAY)
        val start = monday.atStartOfDay(zone).toInstant().toEpochMilli()
        db.withGatedTransaction {
            val tasks = dao.taskDetails(owner, monday.toString(), today.toString())
            if (tasks.isEmpty()) return@withGatedTransaction
            val history = TrainingHistory(
                cardio = dao.cardioSessions(start, now + 1).map { it.toDomain() },
                strength = strength.sessionsWithSets(start, now + 1),
                taskDetails = tasks,
            )
            reconcile(history, owner, monday, today, zone, now, null)
        }
    }

    private suspend fun reconcile(
        history: TrainingHistory,
        owner: String,
        first: LocalDate,
        today: LocalDate,
        zone: ZoneId,
        now: Long,
        safety: TrainingSafety?,
    ): TrainingHistory {
        val due = history.taskDetails.filter { it.effectiveDate <= today.toString() }
        if (due.isEmpty()) return history
        val old = dao.allocations(owner, first.toString(), today.toString())
        val result = TrainingCompletionMatcher.match(history.copy(taskDetails = due), old, zone, now)
        val ids = result.links.mapTo(mutableSetOf()) { it.id }
        val removed = old.filterNot { it.id in ids }
        val saved = result.links - old.toSet()
        val updated = result.tasks.map { task ->
            if (safety == null || task.effectiveDate != today.toString()) return@map task
            // Keep the original task available for a light alternative. Never persist clearance.
            val reason = when {
                task.statusRaw in setOf("planned", "partial") && !task.permittedBy(safety) -> "hold:${safety.name}"
                task.safetyReasonRaw?.startsWith("hold:") == true && task.statusRaw != "skipped" -> null
                else -> task.safetyReasonRaw
            }
            if (reason == task.safetyReasonRaw) task else task.copy(safetyReasonRaw = reason, updatedAt = now)
        }
        val changed = updated - due.toSet()
        if (changed.isEmpty() && removed.isEmpty() && saved.isEmpty()) return history
        val hlc = localSync?.nextHlc() ?: "0"
        if (removed.isNotEmpty()) {
            dao.removeAllocations(removed)
            // The matcher already recalculated credit, including replacement workouts.
            if (localSync != null) for (row in removed) {
                db.localSyncMutationDao().upsertTombstone(
                    TombstoneEntity(SyncEntityType.TRAINING_TASK_SESSION.tableName, row.id, hlc, now),
                )
            }
        }
        if (saved.isNotEmpty()) dao.saveAllocations(saved.map { it.copy(hlcUpdatedAt = hlc) })
        if (changed.isEmpty()) return history
        val stamped = changed.associate { it.taskId to it.copy(hlcUpdatedAt = hlc) }
        dao.updateTasks(stamped.values.toList())
        return history.copy(taskDetails = history.taskDetails.map { stamped[it.taskId] ?: it })
    }

    suspend fun revisions(monday: String) = dao.revisions(ownerId(), monday)

    /** A revision is immutable once submitted. Supersede, insert and snapshot in one transaction. */
    suspend fun saveWeek(week: TrainingWeekEntity, tasks: List<TrainingTaskDetailEntity>) {
        require(week.ownerId == ownerId() && week.revision > 0)
        val start = LocalDate.parse(week.weekStartLocalDate)
        require(start.dayOfWeek == DayOfWeek.MONDAY)
        ZoneId.of(week.zoneId)
        require(tasks.all { it.trainingWeekId == week.id && LocalDate.parse(it.effectiveDate) in start..start.plusDays(6) })
        WeeklyPlanStore(db, localSync).append(week.plan(tasks))
    }

    suspend fun tasks(week: TrainingWeekEntity): List<TrainingTaskDetailEntity> {
        require(week.ownerId == ownerId())
        return dao.tasks(week.ownerId, week.id)
    }

    suspend fun link(match: TrainingTaskSessionEntity) {
        val owner = ownerId()
        db.withGatedTransaction {
            val task = requireNotNull(dao.task(owner, match.taskId))
            require(task.trainingTypeRaw == match.sessionType)
            workoutDuration(match.sessionType, match.sessionId) // Reject orphan links, independent of RPE.
            dao.link(match.copy(id = "${match.sessionType}:${match.sessionId}", hlcUpdatedAt = localSync?.nextHlc() ?: "0"))
        }
    }

    suspend fun matches(taskId: String): List<TrainingTaskSessionEntity> {
        requireNotNull(dao.task(ownerId(), taskId))
        return dao.matches(taskId)
    }

    suspend fun unlink(sessionType: String, sessionId: String) {
        val owner = ownerId()
        db.withGatedTransaction {
            if (localSync == null) dao.unlink(owner, sessionType, sessionId)
            else dao.matchId(owner, sessionType, sessionId)?.let {
                localSync.delete(SyncEntityType.TRAINING_TASK_SESSION, it)
            }
        }
    }
}

internal fun TrainingProfileEntity.prefill(settings: UserSettings): TrainingProfileEntity {
    val level = ExperienceLevel.fromRaw(settings.experienceLevel) ?: ExperienceLevel.Beginner
    // Seed the lowest questionnaire band matching the old self-rating, pending explicit confirmation.
    val months = when (level) {
        ExperienceLevel.Beginner -> 0
        ExperienceLevel.Intermediate -> 3
        ExperienceLevel.Advanced -> 12
    }
    val days = settings.weeklyAvailabilityDays.takeIf { it in 1..7 } ?: 3
    val mask = listOf(0, 2, 4, 6, 1, 3, 5).take(days).fold(0) { acc, day -> acc or (1 shl day) }
    return copy(
        goalRaw = PrimaryGoal.fromRaw(settings.primaryGoal)?.raw ?: goalRaw,
        trainingStyleRaw = TrainingStyle.fromRaw(settings.trainingStyle)?.raw ?: trainingStyleRaw,
        availableDaysMask = mask,
        cardioSelfLevel = level.raw,
        strengthSelfLevel = level.raw,
        cardioExperienceMonths = months,
        strengthExperienceMonths = months,
    )
}

/** Keep the original submission date and stable session key across edits. */
internal fun TrainingFeedbackEntity.forStorage(
    previous: TrainingFeedbackEntity?,
    duration: Long,
    now: Long,
): TrainingFeedbackEntity {
    require(sessionType == "cardio" || sessionType == "strength")
    require(sessionId.isNotBlank())
    require(difficultyRaw == null || DifficultyFeedback.entries.any { it.raw == difficultyRaw })
    validateRatings(sessionRpe, fatigueLevel, sorenessLevel)
    return copy(
        id = "$sessionType:$sessionId",
        painNotes = painNotes?.trim()?.takeIf { it.isNotEmpty() },
        durationUsedMillis = duration.takeIf { it > 0 },
        durationSourceRaw = if (sessionType == "cardio") "active" else "workout",
        feedbackAt = previous?.feedbackAt ?: now,
        updatedAt = now,
    )
}

private fun validateRatings(vararg ratings: Int?) {
    require(ratings.all { it == null || it in 0..10 })
}
