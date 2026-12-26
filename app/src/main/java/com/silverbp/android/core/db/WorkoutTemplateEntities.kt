package com.silverbp.android.core.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateExercise

@Entity(tableName = "strength_workout_template")
data class WorkoutTemplateEntity(
    @PrimaryKey val id: String,
    val name: String,
    val notes: String?,
    val defaultRestSeconds: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long?,
)

@Entity(
    tableName = "strength_workout_template_item",
    foreignKeys = [
        ForeignKey(
            entity = WorkoutTemplateEntity::class,
            parentColumns = ["id"],
            childColumns = ["templateId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["templateId", "orderIndex"], unique = true),
        Index(value = ["templateId", "exerciseId"], unique = true),
    ],
)
data class WorkoutTemplateItemEntity(
    @PrimaryKey val id: String,
    val templateId: String,
    // Like set_log, resolve against exercise_catalog_item even if restored before the catalog.
    val exerciseId: String,
    val orderIndex: Int,
    val plannedSets: Int,
    val plannedReps: Int,
    val plannedWeightKg: Double?,
    val restSeconds: Int?,
    val notes: String?,
)

data class WorkoutTemplateWithItems(
    @Embedded val template: WorkoutTemplateEntity,
    @Relation(parentColumn = "id", entityColumn = "templateId")
    val items: List<WorkoutTemplateItemEntity>,
)

fun WorkoutTemplateEntity.toDomain(items: List<WorkoutTemplateItemEntity>) = WorkoutTemplate(
    id = id,
    name = name,
    notes = notes,
    defaultRestSeconds = defaultRestSeconds,
    exercises = items.sortedBy { it.orderIndex }.map { item ->
        WorkoutTemplateExercise(
            item.id, item.templateId, item.exerciseId, item.orderIndex,
            item.plannedSets, item.plannedReps, item.plannedWeightKg, item.restSeconds, item.notes,
        )
    },
    createdAt = createdAt,
    updatedAt = updatedAt,
    lastUsedAt = lastUsedAt,
)

fun WorkoutTemplate.toEntity() = WorkoutTemplateEntity(
    id, name, notes, defaultRestSeconds, createdAt, updatedAt, lastUsedAt,
)

fun WorkoutTemplateExercise.toEntity() = WorkoutTemplateItemEntity(
    id, templateId, exerciseId, orderIndex, plannedSets, plannedReps, plannedWeightKg, restSeconds, notes,
)
