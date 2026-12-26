package com.silverbp.android.core.db

import com.silverbp.android.strength.BodyPart
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthWorkoutSession
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Strength domain ↔ persistence mappers. Muscle groups are serialised as a
 * JSON String[] inside [ExerciseCatalogItemEntity.muscleGroupsJson] — same
 * tolerant-codec approach as [CoachMappers].
 */

private val strengthJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

private val stringListSerializer = ListSerializer(String.serializer())

fun ExerciseCatalogItem.toEntity(createdAt: Long, updatedAt: Long) = ExerciseCatalogItemEntity(
    id = id,
    name = name,
    bodyPart = bodyPart.raw,
    muscleGroupsJson = strengthJson.encodeToString(stringListSerializer, muscleGroups),
    description = description,
    isFavorite = isFavorite,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

// Pure structural mapping: returns the stored (canonical) bytes verbatim so the
// entity↔domain round-trip is identity and stays unit-testable without a Context.
// Display localization is applied at the repository/UI edge via
// [com.silverbp.android.strength.localized], not here.
fun ExerciseCatalogItemEntity.toDomain() = ExerciseCatalogItem(
    id = id,
    name = name,
    bodyPart = BodyPart.fromRaw(bodyPart),
    muscleGroups = runCatching {
        strengthJson.decodeFromString(stringListSerializer, muscleGroupsJson)
    }.getOrDefault(emptyList()),
    description = description,
    isFavorite = isFavorite,
)

fun SetLog.toEntity(workoutSessionId: String, createdAt: Long) = SetLogEntity(
    id = id,
    workoutSessionId = workoutSessionId,
    exerciseId = exerciseId,
    setNumber = setNumber,
    reps = reps,
    weightKg = weightKg,
    isCompleted = isCompleted,
    skipped = skipped,
    notes = notes,
    createdAt = createdAt,
)

fun SetLogEntity.toDomain() = SetLog(
    id = id,
    exerciseId = exerciseId,
    setNumber = setNumber,
    reps = reps,
    weightKg = weightKg,
    isCompleted = isCompleted,
    skipped = skipped,
    notes = notes,
)

fun StrengthWorkoutSession.toEntity(createdAt: Long, updatedAt: Long) = StrengthWorkoutSessionEntity(
    id = id,
    startedAt = startedAt,
    endedAt = endedAt,
    note = note,
    difficultyRaw = difficulty?.raw,
    createdAt = createdAt,
    updatedAt = updatedAt,
    templateId = templateId,
    templateNameSnapshot = templateNameSnapshot,
    plannedSetsTotal = plannedSetsTotal,
    plannedExercisesCount = plannedExercisesCount,
    plannedSnapshotJson = plannedSnapshotJson,
)

/**
 * Rebuild in the recorded plan order, using first appearance for unplanned
 * exercises. A catalog row may arrive later than the session over LAN.
 */
fun StrengthWorkoutSessionEntity.toDomain(
    sets: List<SetLogEntity>,
    catalog: Map<String, ExerciseCatalogItem>,
): StrengthWorkoutSession {
    val order = if (sets.isEmpty()) emptyMap() else {
        PlannedWorkoutSnapshot.decode(plannedSnapshotJson).associate { it.exerciseId to it.orderIndex }
    }
    val items = sets
        .groupBy { it.exerciseId }
        .map { (exerciseId, rows) ->
            val item = catalog[exerciseId] ?: ExerciseCatalogItem(
                exerciseId, exerciseId, BodyPart.FullBody, emptyList(), "",
            )
            item to rows.sortedBy { it.setNumber }.map { it.toDomain() }
        }.sortedBy { order[it.first.id] ?: Int.MAX_VALUE }
    return StrengthWorkoutSession(
        id = id,
        startedAt = startedAt,
        endedAt = endedAt,
        note = note,
        difficulty = difficultyRaw?.let(DifficultyFeedback::fromRaw),
        items = items,
        templateId = templateId,
        templateNameSnapshot = templateNameSnapshot,
        plannedSetsTotal = plannedSetsTotal,
        plannedExercisesCount = plannedExercisesCount,
        plannedSnapshotJson = plannedSnapshotJson,
    )
}
