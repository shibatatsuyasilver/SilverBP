package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkoutTemplateDao {
    @Transaction
    @Query("SELECT * FROM strength_workout_template ORDER BY lastUsedAt DESC, updatedAt DESC, id")
    fun observeAll(): Flow<List<WorkoutTemplateWithItems>>

    @Transaction
    @Query("SELECT * FROM strength_workout_template WHERE id = :id")
    suspend fun get(id: String): WorkoutTemplateWithItems?

    @Query("SELECT * FROM strength_workout_template ORDER BY id")
    suspend fun allTemplates(): List<WorkoutTemplateEntity>

    @Query("SELECT * FROM strength_workout_template_item ORDER BY templateId, orderIndex")
    suspend fun allItems(): List<WorkoutTemplateItemEntity>

    @Upsert
    suspend fun upsertTemplate(template: WorkoutTemplateEntity)

    @Insert
    suspend fun insertItems(items: List<WorkoutTemplateItemEntity>)

    @Query("DELETE FROM strength_workout_template_item WHERE templateId = :templateId")
    suspend fun clearItems(templateId: String)

    @Query("DELETE FROM strength_workout_template WHERE id = :id")
    suspend fun delete(id: String)

    @Transaction
    suspend fun replace(template: WorkoutTemplateEntity, items: List<WorkoutTemplateItemEntity>) {
        require(items.all { it.templateId == template.id })
        upsertTemplate(template)
        clearItems(template.id)
        insertItems(items)
    }

    /** Preserve a newly completed workout even when an editor has an older draft open. */
    @Transaction
    suspend fun save(template: WorkoutTemplateEntity, items: List<WorkoutTemplateItemEntity>): WorkoutTemplateEntity {
        val existing = get(template.id)?.template
        val saved = template.copy(
            createdAt = existing?.createdAt ?: template.createdAt,
            lastUsedAt = existing?.lastUsedAt,
        )
        replace(saved, items)
        return saved
    }
}
