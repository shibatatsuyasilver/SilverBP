package com.silverbp.android.training

import androidx.annotation.StringRes
import com.silverbp.android.R
import com.silverbp.android.coach.TaskIntensity
import com.silverbp.android.core.BpReading
import com.silverbp.android.exercise.ActivityKind
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Product restrictions for workouts, separate from the diagnostic BP categories. */
enum class TrainingSafety(
    @get:StringRes val reasonRes: Int?,
    val intensityCap: TaskIntensity = TaskIntensity.Rest,
) {
    Emergency(R.string.training_warning_emergency),
    Restricted(R.string.training_restricted),
    Block(R.string.training_warning_pause),
    Review(R.string.training_warning_review),
    Recovery(R.string.training_recovery_rest),
    MeasureFirst(R.string.training_measure_first),
    Caution(R.string.training_warning_elevated, TaskIntensity.Light),
    LightRecovery(R.string.training_recovery_light, TaskIntensity.Light),
    Allow(null, TaskIntensity.Moderate);

    val canProgress: Boolean get() = this == Allow
    val canSchedule: Boolean get() = intensityCap != TaskIntensity.Rest

    // Only an easy walk is explicitly offered at light intensity. Neither a template
    // nor an arbitrary strength exercise (null) can be assumed to be light.
    fun canStart(activity: ActivityKind?): Boolean =
        this == Allow || (intensityCap == TaskIntensity.Light && activity == ActivityKind.Walking)
}

/**
 * F12.1 safety rules. No training level, experience, or language-model output enters
 * the calculation. Severe individual readings are never averaged away or replaced
 * by the user's choice of a pre-workout association.
 */
object TrainingSafetyPolicy {
    const val CAUTION_SYSTOLIC = 140
    const val CAUTION_DIASTOLIC = 90
    const val BLOCK_SYSTOLIC = 180
    const val BLOCK_DIASTOLIC = 110
    const val REVIEW_SYSTOLIC = 160
    const val REVIEW_DIASTOLIC = 100
    const val POST_SPIKE_SYSTOLIC = 200

    fun evaluate(
        readings: List<BpReading>,
        now: Instant,
        ownerId: String? = null,
        postReadingIds: Set<String> = emptySet(),
        emergency: Boolean = false,
        restricted: Boolean = false,
        needsRest: Boolean = false,
        tired: Boolean = false,
    ): TrainingSafety {
        if (emergency) return TrainingSafety.Emergency
        if (restricted) return TrainingSafety.Restricted

        val weekStart = now.minus(7, ChronoUnit.DAYS)
        val dayStart = now.minus(24, ChronoUnit.HOURS)
        val week = readings.filter {
            (ownerId == null || it.memberId == ownerId) && it.timestamp in weekStart..now
        }.sortedBy { it.timestamp }
        val day = week.filter { it.timestamp >= dayStart }
        if (day.any { it.blocks() }) return TrainingSafety.Block

        // A linked post-exercise group counts for adverse signs, never for clearance.
        val postGroups = week.filter { it.id.toString() in postReadingIds }
            .mapNotNullTo(mutableSetOf()) { it.measurementSessionId }
        fun BpReading.isPost() = id.toString() in postReadingIds ||
            (measurementSessionId != null && measurementSessionId in postGroups)

        val resting = week.filter { !it.isPost() && it.validRestingReading() }
        val latest = resting.lastOrNull()
        if (latest == null || latest.timestamp < dayStart) return TrainingSafety.MeasureFirst
        val lastTime = day.last().timestamp
        if (week.any { it.timestamp >= now.minus(48, ChronoUnit.HOURS) && it.blocks() } ||
            day.any { it.timestamp == lastTime && it.needsReview() } || latest.needsReview() ||
            resting.map { it.systolic }.average() >= REVIEW_SYSTOLIC ||
            day.windowed(3).any { group -> group.all { it.needsReview() } }
        ) return TrainingSafety.Review
        if (needsRest) return TrainingSafety.Recovery
        if (day.any { it.timestamp == lastTime && !it.isPost() && !it.validRestingReading() }) {
            return TrainingSafety.MeasureFirst
        }
        if (latest.elevated() || day.any { it.timestamp == lastTime && it.elevated() } ||
            week.lastOrNull { it.isPost() }?.let { it.systolic > POST_SPIKE_SYSTOLIC } == true
        ) return TrainingSafety.Caution
        return if (tired) TrainingSafety.LightRecovery else TrainingSafety.Allow
    }

    internal fun BpReading.validRestingReading(): Boolean =
        systolic in 61..259 && diastolic in 31..159 && systolic > diastolic &&
            (pulse == null || pulse in 20..250) && confidence > 0.0 && confidence <= 1.0 &&
            (measurementSessionId == null || sessionEndedAt != null)

    internal fun BpReading.blocks() = systolic >= BLOCK_SYSTOLIC || diastolic >= BLOCK_DIASTOLIC
    internal fun BpReading.needsReview() = systolic >= REVIEW_SYSTOLIC || diastolic >= REVIEW_DIASTOLIC
    private fun BpReading.elevated() = systolic >= CAUTION_SYSTOLIC || diastolic >= CAUTION_DIASTOLIC
}
