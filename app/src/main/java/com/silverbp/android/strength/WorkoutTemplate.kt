package com.silverbp.android.strength

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Saved routines and generated plans share the same exercise targets. */
@Serializable
data class WorkoutTemplateExercise(
    val id: String = UUID.randomUUID().toString(),
    val templateId: String = "",
    val exerciseId: String,
    val orderIndex: Int = 0,
    val plannedSets: Int = 3,
    val plannedReps: Int = 10,
    val plannedWeightKg: Double? = null,
    val restSeconds: Int? = null,
    val notes: String? = null,
) {
    fun isValid(): Boolean =
        id.isNotBlank() && exerciseId.isNotBlank() && orderIndex >= 0 &&
            plannedSets in 1..20 && plannedReps in 1..100 &&
            (plannedWeightKg == null || plannedWeightKg in 0.0..1000.0) &&
            (restSeconds == null || restSeconds in 30..300)
}

typealias PlannedStrengthExercise = WorkoutTemplateExercise

@Serializable
data class WorkoutTemplate(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val notes: String? = null,
    val defaultRestSeconds: Int = 60,
    val exercises: List<WorkoutTemplateExercise> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val lastUsedAt: Long? = null,
) {
    val orderedExercises: List<WorkoutTemplateExercise> get() = exercises.sortedBy { it.orderIndex }
    val plannedSetsTotal: Int get() = exercises.sumOf { it.plannedSets }

    // Set logs are identified within a session by exerciseId and set number.
    fun isValid(): Boolean =
        id.isNotBlank() && name.isNotBlank() && defaultRestSeconds in 30..300 &&
            exercises.isNotEmpty() && exercises.all { it.isValid() } &&
            exercises.distinctBy { it.id }.size == exercises.size &&
            exercises.distinctBy { it.exerciseId }.size == exercises.size
}

/** Stored on the session. Keep even default values stable if future defaults change. */
object PlannedWorkoutSnapshot {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(plans: List<PlannedStrengthExercise>): String =
        json.encodeToString(plans.sortedBy { it.orderIndex })

    fun decode(json: String?): List<PlannedStrengthExercise> {
        if (json == null) return emptyList()
        return try {
            this.json.decodeFromString<List<PlannedStrengthExercise>>(json)
                .sortedBy { it.orderIndex }
                .takeIf { list -> list.all { it.isValid() } }
                .orEmpty()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }
}
