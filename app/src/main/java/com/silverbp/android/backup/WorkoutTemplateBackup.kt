package com.silverbp.android.backup

import com.silverbp.android.core.db.WorkoutTemplateDao
import com.silverbp.android.core.db.WorkoutTemplateEntity
import com.silverbp.android.core.db.WorkoutTemplateItemEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType.STRENGTH_WORKOUT_TEMPLATE
import com.silverbp.android.sync.engine.SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue

/**
 * A single ordered list is the merge unit. Each row still gets its own CBOR block
 * and preview count. These backup-only rows use the template's updatedAt for
 * conflict resolution, so an export never mints a fresh version for old content.
 */
internal data class WorkoutTemplateBackup(
    val template: WorkoutTemplateEntity,
    val items: List<WorkoutTemplateItemEntity>,
) {
    fun isValid(): Boolean =
        items.all { it.templateId == template.id } &&
            items.distinctBy { it.orderIndex }.size == items.size &&
            template.toDomain(items).isValid()

    fun records(): List<SyncRecord> = buildList {
        add(SyncRecord(STRENGTH_WORKOUT_TEMPLATE, template.id, Hlc.ZERO, null, mapOf(
            1 to SyncValue.Text(template.name),
            2 to (template.notes?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            3 to SyncValue.Int64(template.defaultRestSeconds.toLong()),
            4 to SyncValue.Int64(template.createdAt),
            5 to SyncValue.Int64(template.updatedAt),
            6 to (template.lastUsedAt?.let { SyncValue.Int64(it) } ?: SyncValue.Null),
            7 to SyncValue.Int64(items.size.toLong()),
        )))
        for (item in items.sortedBy { it.orderIndex }) {
            add(SyncRecord(STRENGTH_WORKOUT_TEMPLATE_ITEM, item.id, Hlc.ZERO, null, mapOf(
                1 to SyncValue.Text(item.templateId),
                2 to SyncValue.Text(item.exerciseId),
                3 to SyncValue.Int64(item.orderIndex.toLong()),
                4 to SyncValue.Int64(item.plannedSets.toLong()),
                5 to SyncValue.Int64(item.plannedReps.toLong()),
                6 to (item.plannedWeightKg?.let { SyncValue.Double(it) } ?: SyncValue.Null),
                7 to (item.restSeconds?.let { SyncValue.Int64(it.toLong()) } ?: SyncValue.Null),
                8 to (item.notes?.let { SyncValue.Text(it) } ?: SyncValue.Null),
            )))
        }
    }

    companion object {
        /** Caller holds the same Room transaction as the session/set snapshot. */
        suspend fun snapshot(dao: WorkoutTemplateDao): List<SyncRecord> {
            val byTemplate = dao.allItems().groupBy { it.templateId }
            return dao.allTemplates().flatMap { WorkoutTemplateBackup(it, byTemplate[it.id].orEmpty()).records() }
        }

        /** Read one template at a time. A truncated or ambiguous group must never replace a plan. */
        fun decode(records: Sequence<SyncRecord>): Sequence<WorkoutTemplateBackup> = sequence {
            val templates = mutableSetOf<String>()
            val itemIds = mutableSetOf<String>()
            val source = records.iterator()
            while (source.hasNext()) {
                val header = source.next()
                require(header.type == STRENGTH_WORKOUT_TEMPLATE && !header.isTombstone && templates.add(header.pk))
                val template = WorkoutTemplateEntity(
                    id = header.pk,
                    name = header.text(1),
                    notes = header.optionalText(2),
                    defaultRestSeconds = header.number(3),
                    createdAt = header.long(4),
                    updatedAt = header.long(5),
                    lastUsedAt = if (header.missing(6)) null else header.long(6),
                )
                val count = header.number(7)
                require(count in 0..BackupCodec.MAX_RECORDS)
                val items = List(count) {
                    require(source.hasNext())
                    val item = source.next()
                    require(item.type == STRENGTH_WORKOUT_TEMPLATE_ITEM && !item.isTombstone && itemIds.add(item.pk))
                    WorkoutTemplateItemEntity(
                        id = item.pk,
                        templateId = item.text(1),
                        exerciseId = item.text(2),
                        orderIndex = item.number(3),
                        plannedSets = item.number(4),
                        plannedReps = item.number(5),
                        plannedWeightKg = if (item.missing(6)) null
                            else requireNotNull(item.payload[6] as? SyncValue.Double).value,
                        restSeconds = if (item.missing(7)) null else item.number(7),
                        notes = item.optionalText(8),
                    )
                }
                yield(WorkoutTemplateBackup(template, items))
            }
        }

        private fun SyncRecord.missing(tag: Int) = tag !in payload || payload[tag] == SyncValue.Null
        private fun SyncRecord.text(tag: Int) = requireNotNull(payload[tag] as? SyncValue.Text).value
        private fun SyncRecord.optionalText(tag: Int) = if (missing(tag)) null else text(tag)
        private fun SyncRecord.long(tag: Int) = requireNotNull(payload[tag] as? SyncValue.Int64).value
        private fun SyncRecord.number(tag: Int) = Math.toIntExact(long(tag))
    }
}
