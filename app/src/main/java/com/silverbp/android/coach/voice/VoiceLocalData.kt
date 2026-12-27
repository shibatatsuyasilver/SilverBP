package com.silverbp.android.coach.voice

import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.ExerciseSessionEntity
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.StrengthSessionWithSets
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WorkoutStartCoordinator
import com.silverbp.android.training.evaluateWorkoutSafety
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** No repository capable of creating a member, generating a plan or saving suggestions is held. */
internal class VoiceReadQueries(
    val currentOwner: suspend () -> String? = { observeVoiceOwner().first() },
    val readings: suspend (String, LongRange) -> List<BpReadingEntity> = { owner, range ->
        ServiceLocator.database.bpDao().observeRange(owner, range.first, range.last).first()
    },
    val cardio: suspend (LongRange) -> List<ExerciseSessionEntity> = { range ->
        ServiceLocator.database.exerciseDao().observeRange(range.first, range.last).first()
    },
    val strength: suspend (LongRange) -> List<StrengthSessionWithSets> = { range ->
        ServiceLocator.database.strengthWorkoutDao().sessionsWithSets(range.first, range.last + 1)
    },
    val tasks: suspend (String, LocalDate, LocalDate) -> List<TrainingTaskDetailEntity> = { owner, start, end ->
        // Only the owner's accepted/completed weeks. Never recalculate task matches for voice.
        ServiceLocator.database.trainingDao().taskDetails(owner, start.toString(), end.toString())
    },
)

/** Reading the raw selection avoids the usual member switcher's owner-creation fallback. */
internal fun observeVoiceOwner(): Flow<String?> = flow {
    emitAll(combine(
        ServiceLocator.currentMemberStore.storedId,
        ServiceLocator.database.memberDao().observeActive(),
        ::selectedVoiceOwner,
    ))
}.catch { emit(null) }.distinctUntilChanged()

internal fun selectedVoiceOwner(selected: String?, active: List<MemberEntity>): String? {
    // Match CurrentMemberStore if a previously selected profile was deleted or archived.
    if (active.any { !it.archived && !it.isOwner && it.id == selected }) return null
    return active.singleOrNull { it.isOwner && !it.archived }?.id?.takeIf { it.isNotBlank() }
}

/**
 * Local training safety is independent of attachment permissions. Only the safety verdict
 * reaches the screen. Neither the underlying observations nor a safety reason are attachments.
 */
internal fun observeVoiceSafety(ownerId: String): Flow<TrainingSafety> = WorkoutStartCoordinator(
    changes = {
        ServiceLocator.database.invalidationTracker.createFlow(
            "member", "training_profile", "training_checkin", "training_feedback", "bp_reading",
            "bp_workout_association", "exercise_session", "strength_workout_session",
        ).map { Unit }
    },
    read = {
        val db = ServiceLocator.database
        check(ownerId.isNotBlank() && db.memberDao().getOwner()?.let { !it.archived && it.id == ownerId } == true)
        val clock = Clock.systemDefaultZone()
        val now = clock.instant()
        val training = db.trainingDao()
        val checkin = training.checkin(ownerId, now.atZone(clock.zone).toLocalDate().toString())
        if (checkin?.readinessRaw == "emergency") {
            TrainingSafety.Emergency
        } else {
            val readings = ServiceLocator.bpRepository.observeRange(ownerId, now.minus(7, ChronoUnit.DAYS), now).first()
            val post = ServiceLocator.bpWorkoutAssociationRepository.postReadingIds(readings.map { it.id.toString() })
            val recent = training.recentFeedback(ownerId, now.minus(24, ChronoUnit.HOURS).toEpochMilli(), now.toEpochMilli())
            evaluateWorkoutSafety(ownerId, now, checkin, training.profile(ownerId), recent, readings, post)
        }
    },
).observe()
