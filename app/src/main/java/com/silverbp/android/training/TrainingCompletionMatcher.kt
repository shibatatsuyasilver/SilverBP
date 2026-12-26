package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import java.time.Instant
import java.time.ZoneId

/**
 * Allocate each whole workout once. Preserve existing assignments first, including a
 * partially completed task, then try new sessions in chronological order. Recompute
 * credit from the live records so an edit or deletion also corrects the weekly report.
 */
internal object TrainingCompletionMatcher {
    data class Result(
        val tasks: List<TrainingTaskDetailEntity>,
        val links: List<TrainingTaskSessionEntity>,
    )

    private data class Session(
        val type: String,
        val id: String,
        val start: Long,
        val kind: String? = null,
        val millis: Long = 0,
        val sets: Map<String, Int> = emptyMap(),
    ) {
        val key = type to id
    }

    fun match(
        history: TrainingHistory,
        existing: List<TrainingTaskSessionEntity>,
        zone: ZoneId,
        now: Long,
    ): Result {
        val sessions = history.cardio.uniqueTrainingSessions().filter {
            it.trainingMillis > 0 && it.endedAt.toEpochMilli() <= now
        }.map {
            Session("cardio", it.id.toString(), it.startedAt.toEpochMilli(), it.kind.raw, it.trainingMillis)
        } + history.strength.distinctBy { it.id }.filter {
            it.startedAt < it.endedAt && it.endedAt <= now
        }.map { workout ->
            val sets = workout.items.flatMap { it.second }.distinctBy { it.id }
                .filter(StrengthVolumeCalculator::effective).groupingBy { it.exerciseId }.eachCount()
            Session("strength", workout.id, workout.startedAt, sets = sets)
        }
        val ordered = sessions.sortedWith(compareBy({ it.start }, { it.id }))
        val byKey = sessions.associateBy { it.key }
        val byDate = ordered.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate().toString() }
        val details = history.taskDetails.associateBy { it.taskId }
        val reserved = existing.filter { link ->
            val task = details[link.taskId] ?: return@filter false
            val session = byKey[link.sessionType to link.sessionId] ?: return@filter false
            link.matchSourceRaw != "auto" || (
                session in byDate[task.effectiveDate].orEmpty() &&
                    (task.activityKindRaw == null || task.activityKindRaw == session.kind)
                )
        }.associateBy { it.sessionType to it.sessionId }
        val allocated = mutableSetOf<Pair<String, String>>()
        val links = mutableListOf<TrainingTaskSessionEntity>()
        val oldLinks = existing.groupBy { it.taskId }
        val tasks = history.taskDetails.map { task ->
            val prior = oldLinks[task.taskId].orEmpty()
            if (task.statusRaw !in setOf("planned", "partial", "completed", "safety_hold") ||
                (task.statusRaw == "completed" && prior.isEmpty())
            ) {
                links.addAll(prior)
                return@map task
            }
            val cardio = task.trainingTypeRaw == "cardio"
            val target = (if (cardio) task.targetMinutes else task.targetSets) ?: 0
            if (target <= 0) {
                links.addAll(prior)
                return@map task
            }
            val planned = PlannedWorkoutSnapshot.decode(task.exercisePlanJson)
                .associate { it.exerciseId to it.plannedSets }
            // A damaged F11 snapshot cannot establish which sets belong to this task.
            if (!cardio && task.exercisePlanJson != null && planned.isEmpty()) {
                links.addAll(prior)
                return@map task
            }
            val remaining = planned.toMutableMap()
            val assigned = prior.mapNotNull {
                val key = it.sessionType to it.sessionId
                byKey[key]?.takeIf { reserved[key]?.taskId == task.taskId }
            }
            val candidates = byDate[task.effectiveDate].orEmpty().filter {
                it.type == task.trainingTypeRaw && it.key !in reserved &&
                    (!cardio || task.activityKindRaw == null || task.activityKindRaw == it.kind)
            }
            var credited = 0L
            val goal = target * (if (cardio) 60_000L else 1L)
            fun complete() = credited * 5 >= goal * 4
            for (session in assigned + candidates) {
                if (session.key in allocated) continue
                val previous = reserved[session.key]
                if (previous == null && complete()) break
                val sets = if (planned.isEmpty()) session.sets.values.sum() else session.sets.entries.sumOf { (id, count) ->
                    val available = remaining[id] ?: 0
                    minOf(count, available).also { remaining[id] = available - it }
                }
                if (!cardio && sets == 0) continue
                credited += if (cardio) session.millis else sets.toLong()
                allocated.add(session.key)
                val match = previous ?: TrainingTaskSessionEntity(
                    task.taskId, session.type, session.id, matchSourceRaw = "auto", createdAt = now,
                )
                links += match.copy(
                    matchedMinutes = if (cardio) session.millis / 60_000.0 else null,
                    matchedSets = if (cardio) null else sets,
                )
            }
            val status = when {
                complete() -> "completed"
                credited > 0 -> "partial"
                task.statusRaw == "safety_hold" -> "safety_hold"
                else -> "planned"
            }
            if (status == task.statusRaw) task else task.copy(statusRaw = status, updatedAt = now)
        }
        return Result(tasks, links)
    }
}
