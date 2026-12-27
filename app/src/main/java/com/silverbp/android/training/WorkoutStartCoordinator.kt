package com.silverbp.android.training

import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.db.DatabaseUnavailableException
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.exercise.ActivityKind
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * One owner-only read path for starts, resumes, coach recommendations and analytics.
 * Never persist a clearance. In particular, observing Allow is not permission to start:
 * the confirmation button samples the source again, after Android permissions.
 */
class WorkoutStartCoordinator(
    private val changes: () -> Flow<Unit>,
    private val read: suspend () -> TrainingSafety,
) {
    constructor(
        bp: BpRepository,
        associations: BpWorkoutAssociationRepository,
        training: TrainingRepository,
        clock: Clock = Clock.systemDefaultZone(),
    ) : this(training::changes, {
        val now = clock.instant()
        val today = now.atZone(clock.zone).toLocalDate().toString()
        val owner = bp.ownerId()
        val checkin = training.checkin(today)
        val profile = training.savedProfile()
        val recent = training.recentFeedback(now.minus(24, ChronoUnit.HOURS).toEpochMilli(), now.toEpochMilli())
        val readings = bp.observeRange(owner, now.minus(7, ChronoUnit.DAYS), now).first()
        val post = associations.postReadingIds(readings.map { it.id.toString() })
        evaluateWorkoutSafety(owner, clock.instant(), checkin, profile, recent, readings, post)
    })

    suspend fun current(): TrainingSafety = try {
        read()
    } catch (_: DatabaseUnavailableException) {
        TrainingSafety.MeasureFirst
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        TrainingSafety.MeasureFirst
    }

    /** A clock tick also expires stale measurements and yesterday's check-in without a DB write. */
    fun observe(): Flow<TrainingSafety> = combine(
        flow { emitAll(changes()) },
        flow {
            while (true) {
                emit(Unit)
                delay(60_000L)
            }
        },
    ) { _, _ -> current() }
        .catch { emit(TrainingSafety.MeasureFirst) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /** Passed synchronously to the cardio controller. No Intent can grant a start. */
    class Clearance internal constructor(val activity: ActivityKind?)

    suspend fun authorize(
        activity: ActivityKind?,
        expected: TrainingSafety,
        onAuthorized: (Clearance) -> Unit,
    ): TrainingSafety {
        val safety = current()
        // A change (including normal → light) requires another explicit confirmation.
        if (safety == expected && safety.canStart(activity)) onAuthorized(Clearance(activity))
        return safety
    }
}

/** Shared by the workout coordinator and the voice coach's read-only local safety check. */
internal fun evaluateWorkoutSafety(
    owner: String,
    now: Instant,
    checkin: TrainingCheckinEntity?,
    profile: TrainingProfileEntity?,
    recent: List<TrainingFeedbackEntity>,
    readings: List<BpReading>,
    post: Set<String>,
): TrainingSafety {
    val fatigue = maxOf(
        checkin?.fatigueLevel ?: 0,
        checkin?.sorenessLevel ?: 0,
        recent.maxOfOrNull { maxOf(it.fatigueLevel ?: 0, it.sorenessLevel ?: 0) } ?: 0,
    )
    return TrainingSafetyPolicy.evaluate(
        readings, now, owner, post,
        emergency = checkin?.readinessRaw == "emergency",
        restricted = !profile?.restrictionsRaw.isNullOrBlank(),
        needsRest = checkin?.readinessRaw in setOf("rest", "pain") ||
            recent.any { it.discomfortReported || !it.painNotes.isNullOrBlank() } || fatigue >= 8,
        tired = checkin?.readinessRaw == "tired" || fatigue >= 6,
    )
}
