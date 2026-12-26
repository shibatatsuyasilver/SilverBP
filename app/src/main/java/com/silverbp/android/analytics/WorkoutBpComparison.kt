package com.silverbp.android.analytics

import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.strength.StrengthWorkoutSession
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable

/** A null id after an explicit unlink must stay unpaired on the next Room emission and on Save. */
@Serializable
data class WorkoutBpSelection(
    val preId: String? = null,
    val postId: String? = null,
    val suggestPre: Boolean = preId == null,
    val suggestPost: Boolean = postId == null,
)

/** Cardio keeps active duration. Pairing always uses the actual start and end instants. */
data class WorkoutBpSession(
    val id: String,
    val sessionType: String,
    val kind: ActivityKind?,
    val startedAt: Instant,
    val endedAt: Instant,
    val durationMillis: Long = Duration.between(startedAt, endedAt).toMillis(),
) {
    val kindRaw: String get() = kind?.raw ?: sessionType
}

fun ExerciseSession.toBpSession() =
    WorkoutBpSession(id.toString(), "cardio", kind, startedAt, endedAt, activeDurationMillis)

fun StrengthWorkoutSession.toBpSession() =
    WorkoutBpSession(id, "strength", null, Instant.ofEpochMilli(startedAt), Instant.ofEpochMilli(endedAt))

/**
 * The original row id and timestamp remain the link and timing anchor. For F03
 * sessions the numbers are averages and the entire group must fit the window.
 */
data class WorkoutBpValue(
    val bpReadingId: String,
    val timestamp: Instant,
    val systolic: Int,
    val diastolic: Int,
    val pulse: Int?,
    val count: Int = 1,
    val measurementSessionId: String? = null,
    val firstTimestamp: Instant = timestamp,
    val lastTimestamp: Instant = timestamp,
)

enum class WorkoutBpStatus { Complete, PreOnly, PostOnly, Unpaired }

data class WorkoutBpComparison(
    val workout: WorkoutBpSession,
    val pre: WorkoutBpValue?,
    val post: WorkoutBpValue?,
) {
    val status: WorkoutBpStatus = when {
        pre != null && post != null -> WorkoutBpStatus.Complete
        pre != null -> WorkoutBpStatus.PreOnly
        post != null -> WorkoutBpStatus.PostOnly
        else -> WorkoutBpStatus.Unpaired
    }
    val preOffsetMinutes = pre?.let { Duration.between(it.timestamp, workout.startedAt).toMinutes() }
    val postOffsetMinutes = post?.let { Duration.between(workout.endedAt, it.timestamp).toMinutes() }
    val spanMinutes = if (pre != null && post != null) Duration.between(pre.timestamp, post.timestamp).toMinutes() else null
    val deltaSystolic = if (pre != null && post != null) post.systolic - pre.systolic else null
    val deltaDiastolic = if (pre != null && post != null) post.diastolic - pre.diastolic else null
    val deltaPulse = if (pre?.pulse != null && post?.pulse != null) post.pulse - pre.pulse else null
}

/** All means and ranges describe the same set of complete pairs. */
data class WorkoutBpStats(
    val totalCount: Int,
    val pairedCount: Int,
    val preOnlyCount: Int,
    val postOnlyCount: Int,
    val averagePreSystolic: Double?,
    val averagePreDiastolic: Double?,
    val averagePostSystolic: Double?,
    val averagePostDiastolic: Double?,
    val averageDeltaSystolic: Double?,
    val averageDeltaDiastolic: Double?,
    val minDeltaSystolic: Int?,
    val maxDeltaSystolic: Int?,
    val minDeltaDiastolic: Int?,
    val maxDeltaDiastolic: Int?,
    val averagePreOffsetMinutes: Double?,
    val averagePostOffsetMinutes: Double?,
) {
    val unpairedCount: Int get() = totalCount - pairedCount - preOnlyCount - postOnlyCount
}

data class WorkoutBpInsights(
    /** All matching workouts, most recent first. */
    val comparisons: List<WorkoutBpComparison>,
    val totals: WorkoutBpStats,
    /** Keyed by [WorkoutBpSession.kindRaw]. */
    val byKind: Map<String, WorkoutBpStats>,
    /** Complete pairs only, in chronological order. */
    val trend: List<WorkoutBpComparison>,
)
