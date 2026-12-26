package com.silverbp.android.strength

import com.silverbp.android.core.db.WorkoutTemplateDao
import com.silverbp.android.core.db.WorkoutTemplateEntity
import com.silverbp.android.core.db.WorkoutTemplateItemEntity
import com.silverbp.android.core.db.WorkoutTemplateWithItems
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal class FakeWorkoutTemplateDao : WorkoutTemplateDao {
    private val rows = MutableStateFlow<Map<String, WorkoutTemplateWithItems>>(emptyMap())
    override fun observeAll() = rows.map { entries ->
        entries.values.sortedWith(
            compareByDescending<WorkoutTemplateWithItems> { it.template.lastUsedAt }
                .thenByDescending { it.template.updatedAt }
                .thenBy { it.template.id },
        )
    }

    override suspend fun get(id: String) = rows.value[id]
    override suspend fun allTemplates() = rows.value.values.map { it.template }
    override suspend fun allItems() = rows.value.values.flatMap { it.items }

    override suspend fun upsertTemplate(template: WorkoutTemplateEntity) {
        replace(template, get(template.id)?.items.orEmpty())
    }

    override suspend fun clearItems(templateId: String) {
        get(templateId)?.let { replace(it.template, emptyList()) }
    }

    override suspend fun insertItems(items: List<WorkoutTemplateItemEntity>) {
        for ((id, children) in items.groupBy { it.templateId }) {
            val row = requireNotNull(get(id))
            replace(row.template, row.items + children)
        }
    }

    override suspend fun replace(template: WorkoutTemplateEntity, items: List<WorkoutTemplateItemEntity>) {
        rows.value += template.id to WorkoutTemplateWithItems(template, items)
    }

    override suspend fun delete(id: String) {
        rows.value -= id
    }
}
