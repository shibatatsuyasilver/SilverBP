package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.measurement.BpSessionCalculator
import com.silverbp.android.core.time.HealthDateWindow
import java.time.Duration
import java.time.Instant

/**
 * One snapshot shared by suggestions, edit validation and history. Supply whole
 * measurement groups and include reservations outside the displayed date range.
 * An association alone never establishes ownership or eligibility.
 */
class WorkoutBpComparisonEngine(
    ownerId: String,
    readings: List<BpReading>,
    associations: List<BpWorkoutAssociationEntity> = emptyList(),
) {
    companion object {
        /** Inclusive on both sides, measured from the respective workout boundary. */
        const val WINDOW_MINUTES = 120L
        private val window = Duration.ofMinutes(WINDOW_MINUTES)
        val linkOrder = compareBy<BpWorkoutAssociationEntity>({ it.hlcUpdatedAt }, { it.createdAt }, { it.id })
    }

    private data class Slot(val type: String, val id: String, val role: String)
    private fun WorkoutBpSession.slot(role: String) = Slot(sessionType, id, role)
    private val BpWorkoutAssociationEntity.slot get() = Slot(sessionType, sessionId, contextType)
    private val WorkoutBpValue.key get() = measurementSessionId?.let { "group:$it" } ?: bpReadingId

    private val values = indexReadings(ownerId, readings)

    // Older backups or concurrent writers can supply several ids for one role.
    // Choose deterministically and keep all reservations until explicit repair.
    private val links = associations.groupBy { it.slot }.mapValues { (_, rows) ->
        rows.maxWith(linkOrder)
    }
    private val reservations = associations.groupBy { values[it.bpReadingId]?.key }

    fun hasAssociation(workout: WorkoutBpSession, contextType: String): Boolean =
        workout.slot(contextType) in links

    fun compare(workout: WorkoutBpSession) = resolve(
        workout,
        links[workout.slot("pre")]?.bpReadingId,
        links[workout.slot("post")]?.bpReadingId,
    )

    /** Preview an unsaved choice. Null means intentionally empty. */
    fun resolve(workout: WorkoutBpSession, preId: String?, postId: String?): WorkoutBpComparison {
        val pre = values[preId]?.takeIf { it.eligible(workout, "pre") }
        val post = values[postId]?.takeIf {
            it.eligible(workout, "post") && (pre == null || ordered(pre, it))
        }
        return WorkoutBpComparison(workout, pre, post)
    }

    /** Commit-time check against the stored opposite role, even after a concurrent edit. */
    fun canSet(workout: WorkoutBpSession, contextType: String, bpReadingId: String): Boolean {
        val value = values[bpReadingId] ?: return false
        val oppositeId = storedOpposite(workout, contextType)
        return value.eligible(workout, contextType) && value.compatible(workout, contextType, oppositeId)
    }

    private fun storedOpposite(workout: WorkoutBpSession, role: String) =
        links[workout.slot(if (role == "pre") "post" else "pre")]?.bpReadingId

    /** Preserve an existing link's anchor. For new groups use the row nearest this boundary. */
    fun candidates(
        workout: WorkoutBpSession,
        contextType: String,
        oppositeId: String? = null,
    ): List<WorkoutBpValue> {
        val linked = values[links[workout.slot(contextType)]?.bpReadingId]
        val opposite = oppositeId ?: storedOpposite(workout, contextType)
        return values.values.asSequence()
            .filter { it.eligible(workout, contextType) && it.compatible(workout, contextType, opposite) }
            .filter { it == linked || it.key != linked?.key }
            .nearestFirst(contextType)
    }

    /** Gate suggestions have no workout id yet. Never borrow an existing pairing. */
    fun preCandidates(startedAt: Instant): List<WorkoutBpValue> = values.values.asSequence()
        .filter { it.fitsBefore(startedAt) && it.key !in reservations }
        .nearestFirst("pre")

    private fun Sequence<WorkoutBpValue>.nearestFirst(role: String): List<WorkoutBpValue> {
        val byTime = compareBy<WorkoutBpValue> { it.timestamp }
        val order = if (role == "pre") byTime.reversed() else byTime
        return sortedWith(order.thenBy { it.bpReadingId }).distinctBy { it.key }.toList()
    }

    private fun WorkoutBpValue.fitsBefore(startedAt: Instant) =
        lastTimestamp <= startedAt && firstTimestamp >= startedAt.minus(window)

    private fun WorkoutBpValue.eligible(workout: WorkoutBpSession, role: String, replacing: String? = null): Boolean {
        if (workout.startedAt > workout.endedAt) return false
        if (workout.sessionType != "cardio" && workout.sessionType != "strength") return false
        val fits = when (role) {
            "pre" -> fitsBefore(workout.startedAt)
            "post" -> firstTimestamp >= workout.endedAt && lastTimestamp <= workout.endedAt.plus(window)
            else -> false
        }
        return fits && reservations[key].orEmpty().all {
            it.sessionType == workout.sessionType && it.sessionId == workout.id &&
                (it.contextType == role || it.contextType == replacing)
        }
    }

    private fun WorkoutBpValue.compatible(
        workout: WorkoutBpSession,
        role: String,
        oppositeId: String?,
    ): Boolean {
        if (oppositeId == null) return true
        val other = values[oppositeId] ?: return false
        // Replacing an erroneous duplicate releases that role's reservation.
        return if (role == "pre") other.eligible(workout, "post", replacing = role) && ordered(this, other)
        else other.eligible(workout, "pre", replacing = role) && ordered(other, this)
    }

    private fun ordered(pre: WorkoutBpValue, post: WorkoutBpValue) =
        pre.key != post.key && pre.timestamp < post.timestamp

    private fun indexReadings(ownerId: String, readings: List<BpReading>): Map<String, WorkoutBpValue> = buildMap {
        if (ownerId.isBlank()) return@buildMap
        val groups = readings.asSequence().filter { it.memberId == ownerId }.groupBy { it.measurementSessionId }
        for ((id, rows) in groups) {
            if (id == null) {
                for (row in rows) {
                    val key = row.id.toString()
                    put(key, WorkoutBpValue(key, row.timestamp, row.systolic, row.diastolic, row.pulse))
                }
                continue
            }
            // Never split corrupt metadata into several independently linkable candidates.
            val group = BpSessionCalculator.calculateOrNull(rows) ?: continue
            val first = rows.minOf { it.timestamp }
            val last = rows.maxOf { it.timestamp }
            for (row in rows) {
                val key = row.id.toString()
                put(key, WorkoutBpValue(
                    key, row.timestamp, group.averageSystolic, group.averageDiastolic, group.averagePulse,
                    rows.size, id, first, last,
                ))
            }
        }
    }

    /** F01 calendar selection applies to the workout start, even for overnight sessions. */
    fun analyze(
        workouts: List<WorkoutBpSession>,
        window: HealthDateWindow = HealthDateWindow.All,
        kindRaw: String? = null,
    ): WorkoutBpInsights {
        val comparisons = workouts.asSequence()
            .filter { it.startedAt in window && (kindRaw == null || it.kindRaw == kindRaw) }
            .sortedByDescending { it.startedAt }
            .map(::compare)
            .toList()
        return WorkoutBpInsights(
            comparisons = comparisons,
            totals = stats(comparisons),
            byKind = comparisons.groupBy { it.workout.kindRaw }.mapValues { stats(it.value) },
            trend = comparisons.asReversed().filter { it.status == WorkoutBpStatus.Complete },
        )
    }

    private fun stats(rows: List<WorkoutBpComparison>): WorkoutBpStats {
        val pairs = rows.filter { it.status == WorkoutBpStatus.Complete }
        fun mean(metric: (WorkoutBpComparison) -> Number?): Double? =
            if (pairs.isEmpty()) null else pairs.sumOf { requireNotNull(metric(it)).toDouble() } / pairs.size
        val sys = pairs.mapNotNull { it.deltaSystolic }
        val dia = pairs.mapNotNull { it.deltaDiastolic }
        return WorkoutBpStats(
            totalCount = rows.size,
            pairedCount = pairs.size,
            preOnlyCount = rows.count { it.status == WorkoutBpStatus.PreOnly },
            postOnlyCount = rows.count { it.status == WorkoutBpStatus.PostOnly },
            averagePreSystolic = mean { it.pre?.systolic },
            averagePreDiastolic = mean { it.pre?.diastolic },
            averagePostSystolic = mean { it.post?.systolic },
            averagePostDiastolic = mean { it.post?.diastolic },
            averageDeltaSystolic = mean { it.deltaSystolic },
            averageDeltaDiastolic = mean { it.deltaDiastolic },
            minDeltaSystolic = sys.minOrNull(),
            maxDeltaSystolic = sys.maxOrNull(),
            minDeltaDiastolic = dia.minOrNull(),
            maxDeltaDiastolic = dia.maxOrNull(),
            averagePreOffsetMinutes = mean { it.preOffsetMinutes },
            averagePostOffsetMinutes = mean { it.postOffsetMinutes },
        )
    }
}
