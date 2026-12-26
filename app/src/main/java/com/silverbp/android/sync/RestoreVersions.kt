package com.silverbp.android.sync

import android.database.Cursor
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.backup.WorkoutTemplateBackup
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/**
 * Short-lived version index for one restore pass. Preview advances the index alone.
 * The sink advances it only after the mapper succeeds, in the very same transaction
 * that read it. Neither pass retains the local health rows or backup payloads.
 */
internal class RestoreVersions {
    val training = TrainingRestoreIndex()
    private val live = mutableMapOf<SyncEntityType, MutableMap<String, String>>()
    private val tombstones = mutableMapOf<SyncEntityType, MutableMap<String, String>>()
    private val doses = DoseIndex()
    private val doseRevisions = mutableMapOf<String, String>()
    private val erased = mutableSetOf<String>()
    private val discontinued = mutableSetOf<String>()
    private val scheduleParents = mutableMapOf<String, String>()
    private val dietSources = mutableMapOf<String, String>()
    private val owners = mutableSetOf<String>()
    private val templateUsage = mutableMapOf<String, Long>()
    // Both indexes reference the same child sets, avoiding one parent UUID per route point.
    private val byParent = mutableMapOf<SyncEntityType, MutableMap<String, MutableSet<String>>>()
    private val byChild = mutableMapOf<SyncEntityType, MutableMap<String, MutableSet<String>>>()
    private val cascades = mutableMapOf<SyncEntityType, Int>()

    /** Extra rows deleted by Room foreign keys, separate from the decision per input record. */
    val cascadeDeletes: Map<SyncEntityType, Int> get() = cascades.toMap()

    var fingerprint: String = ""
        private set
    var initialCounts: Map<SyncEntityType, Int> = emptyMap()
        private set

    fun ids(type: SyncEntityType): Set<String> = live[type]?.keys.orEmpty()

    fun simulate(record: SyncRecord): RestoreDecision = decide(record).also { accept(record, it) }

    /**
     * A template edit replaces the entire ordered child list, including removals.
     * Decide once for the group to avoid mixing revisions or colliding on positions.
     * A workout can advance lastUsedAt without changing the template's edit time.
     */
    suspend fun restoreTemplate(
        group: WorkoutTemplateBackup,
        save: suspend (WorkoutTemplateBackup) -> Unit,
        count: (SyncEntityType, RestoreDecision) -> Unit,
    ) {
        val parent = STRENGTH_WORKOUT_TEMPLATE
        val child = STRENGTH_WORKOUT_TEMPLATE_ITEM
        val template = group.template
        val id = template.id
        val updated = live[parent]?.get(id)?.toLong()
        val used = templateUsage[id]
        val lastUsed = listOfNotNull(used, template.lastUsedAt).maxOrNull()
        val existing = byParent[child]?.get(id).orEmpty()
        val decision = when {
            !group.isValid() || group.items.any { it.id in ids(child) && it.id !in existing } -> SkipInvalid
            updated == null -> Insert
            updated > template.updatedAt -> KeepNewerLocal
            updated == template.updatedAt && lastUsed == used -> Duplicate
            else -> Update
        }
        count(parent, decision)
        for (item in group.items) {
            count(child, if (decision == Update && item.id !in existing) Insert else decision)
        }
        if (!decision.writesData) return
        save(group.copy(template = template.copy(lastUsedAt = lastUsed)))
        live.getOrPut(parent) { HashMap() }[id] = template.updatedAt.toString()
        if (lastUsed != null) templateUsage[id] = lastUsed
        val removed = existing - group.items.map { it.id }.toSet()
        if (removed.isNotEmpty()) {
            for (item in removed) remove(child, item)
            cascades[child] = (cascades[child] ?: 0) + removed.size
        }
        for (item in group.items) {
            live.getOrPut(child) { HashMap() }[item.id] = "0"
            link(child, id, item.id)
        }
    }

    fun decide(record: SyncRecord): RestoreDecision {
        val type = record.type
        // Only restoreTemplate can apply a complete, validated plan.
        if (type == STRENGTH_WORKOUT_TEMPLATE || type == STRENGTH_WORKOUT_TEMPLATE_ITEM) return SkipUnsupported
        if (LwwTables.restoreKey(type) == null || type == TAG || type == USER_PROFILE || type == READING_TAG) {
            return SkipUnsupported
        }
        if (record.pk.isBlank()) return SkipInvalid
        if (type == DAILY_STEP_LOG || type == DIET_CHECK || type == SLEEP_LOG) {
            if (record.pk.toLongOrNull()?.toString() != record.pk) return SkipInvalid
        }
        val id = if (type == MEDICATION_DOSE && !record.isTombstone) doseId(record) else record.pk
        val local = live[type]?.get(id)
        if (type == CHAT_SESSION || type == CHAT_MESSAGE) {
            // Chat mappers do not store HLCs. Compare the portable fields only, so
            // re-merging an identical message also preserves its local image path.
            if (record.isTombstone) return if (local == null) Duplicate else Delete
            if (local != null && local == record.chatDigest()) return Duplicate
        } else {
            LwwTables.preserved(record.hlc, local, tombstones[type]?.get(id))?.let { return it }
        }
        // Match DietCheckSyncMapper. Only a food rollup may be cleared by
        // a diet tombstone, and a manual entry takes precedence over food.
        if (type == DIET_CHECK && local != null) {
            val source = dietSources[id]
            if (record.isTombstone && source != "food") return SkipUnsupported
            if (record.text(3) == "food" && source == "manual") return SkipUnsupported
        }
        if (record.isTombstone) return deletion(record, local != null)
        if (record.payload.isEmpty() || !record.hasRequiredFields()) return SkipInvalid
        if (type == TRAINING_FEEDBACK || type == TRAINING_TASK_SESSION) {
            val workout = when (record.text(2)) {
                "cardio" -> EXERCISE_SESSION
                "strength" -> STRENGTH_WORKOUT_SESSION
                else -> return SkipInvalid
            }
            if (record.text(3) !in ids(workout)) {
                // A local workout deletion must win over a stale orphaned link.
                return if (record.text(3) in tombstones[workout].orEmpty()) KeepNewerLocal else SkipInvalid
            }
            if (type == TRAINING_TASK_SESSION && local != null && training.archivedTask(record.text(1))) {
                // An archived competing plan must not take credit from a local task.
                return KeepNewerLocal
            }
        }
        // These mappers skip empty parent keys, or throw for an absent parent.
        val parent = when (type) {
            MEDICATION_SCHEDULE, MEDICATION_DOSE, MEDICATION_REVISION -> MEDICATION
            ROUTE_POINT -> EXERCISE_SESSION
            SET_LOG -> STRENGTH_WORKOUT_SESSION
            COACH_TASK -> COACH_PLAN
            TRAINING_TASK_DETAIL -> TRAINING_WEEK
            TRAINING_TASK_SESSION -> TRAINING_TASK_DETAIL
            CHAT_MESSAGE -> CHAT_SESSION
            else -> null
        }
        if (parent != null) {
            val parentId = record.text(if (type == MEDICATION_DOSE) 2 else 1)
            if (parent == MEDICATION && parentId in erased && parentId !in ids(parent)) return KeepNewerLocal
            if (parentId.isBlank() || parentId !in ids(parent)) return SkipInvalid
            if (type == MEDICATION_DOSE && local != null && id !in byParent[type]?.get(parentId).orEmpty()) {
                return SkipInvalid
            }
            val revision = record.text(8)
            if (type == MEDICATION_DOSE && revision.isNotBlank() &&
                revision !in byParent[MEDICATION_REVISION]?.get(parentId).orEmpty()
            ) return SkipInvalid
        }
        // Neither achievement nor prescription snapshots can overwrite existing IDs.
        if ((type == ACHIEVEMENT || type == MEDICATION_REVISION) && local != null) return Duplicate
        return if (local == null) Insert else Update
    }

    private fun deletion(record: SyncRecord, exists: Boolean): RestoreDecision {
        // Keep a marker even if there was no live row. Counting it as a deleted
        // measurement would overstate data loss on a fresh install or Replace.
        val remove = if (exists) Delete else RecordTombstone
        return when (record.type) {
            BP_READING, GLUCOSE_READING, WEIGHT_LOG, FOOD_LOG, DIET_CHECK, EXERCISE_SESSION,
            STRENGTH_WORKOUT_SESSION, BP_WORKOUT_ASSOCIATION,
            TRAINING_PROFILE, TRAINING_WEEK, TRAINING_FEEDBACK, TRAINING_CHECKIN,
            TRAINING_TASK_DETAIL, TRAINING_TASK_SESSION -> remove
            MEMBER -> if (record.pk in owners) SkipInvalid else remove
            MEDICATION -> if (record.erasesMedication) remove else if (exists) Update else RecordTombstone
            MEDICATION_SCHEDULE -> {
                // A paired v23 medication/schedule delete is a discontinuation in v24+.
                val parent = scheduleParents[record.pk]
                if (parent in discontinued && live[MEDICATION]?.get(parent) == record.hlc.packed) Update else remove
            }
            EXERCISE_CATALOG_ITEM -> RecordTombstone
            else -> SkipUnsupported
        }
    }

    internal fun doseId(record: SyncRecord): String =
        record.doseIdentity()?.let { doses.match(record.pk, it) } ?: record.pk

    internal fun doseRevision(id: String) = doseRevisions[id]

    fun accept(record: SyncRecord, decision: RestoreDecision) {
        if (!decision.writesData) return
        val type = record.type
        val id = record.pk
        if (decision == Delete || decision == RecordTombstone) {
            if (record.erasesMedication) erased.add(id)
            if (type != CHAT_SESSION && type != CHAT_MESSAGE) {
                tombstones.getOrPut(type) { HashMap() }[id] = record.hlc.packed
            }
            if (decision == Delete) remove(type, id, record.hlc.packed)
            if (type == EXERCISE_SESSION || type == STRENGTH_WORKOUT_SESSION) {
                val key = if (type == EXERCISE_SESSION) "cardio:$id" else "strength:$id"
                for (child in listOf(TRAINING_FEEDBACK, TRAINING_TASK_SESSION)) {
                    if (key !in ids(child)) continue
                    val markers = tombstones.getOrPut(child) { HashMap() }
                    markers[key] = maxOf(markers[key].orEmpty(), record.hlc.packed)
                    remove(child, key, record.hlc.packed)
                    cascades[child] = (cascades[child] ?: 0) + 1
                }
            }
            return
        }
        val localId = if (type == MEDICATION_DOSE) doseId(record) else id
        val version = if (type == CHAT_SESSION || type == CHAT_MESSAGE) record.chatDigest() else record.hlc.packed
        live.getOrPut(type) { HashMap() }[localId] = version
        when (type) {
            DIET_CHECK -> dietSources[id] = (record.payload[3] as? SyncValue.Text)?.value ?: "manual"
            MEDICATION_DOSE -> {
                val key = requireNotNull(record.doseIdentity())
                doses.put(localId, key)
                link(type, key.medicationId, localId)
                record.text(8).takeIf { it.isNotBlank() }?.let { doseRevisions.putIfAbsent(localId, it) }
            }
            MEDICATION -> when {
                record.isTombstone || record.payload[5] is SyncValue.Int64 -> discontinued.add(id)
                5 in record.payload -> discontinued.remove(id)
            }
            MEDICATION_SCHEDULE -> if (!record.isTombstone) {
                scheduleParents[id] = record.text(1)
                link(type, record.text(1), id)
            }
            MEMBER -> if ((record.payload[2] as? SyncValue.Bool)?.value == true) owners.add(id)
            TRAINING_WEEK -> training.putWeek(
                id, record.text(1), record.text(3), (record.payload[5] as SyncValue.Int64).value.toInt(), record.text(6),
            )
            TRAINING_TASK_DETAIL -> {
                training.putTask(id, record.text(1), record.text(2), record.text(4))
                link(type, record.text(1), id)
            }
            TRAINING_TASK_SESSION -> {
                training.putMatch(id, record.text(1))
                link(type, record.text(1), id)
            }
            CHAT_MESSAGE, ROUTE_POINT, SET_LOG, MEDICATION_REVISION -> link(type, record.text(1), id)
            else -> Unit
        }
    }

    private fun link(type: SyncEntityType, parent: String, id: String) {
        val group = byParent.getOrPut(type) { HashMap() }.getOrPut(parent) { HashSet() }
        val previous = byChild.getOrPut(type) { HashMap() }.put(id, group)
        if (previous === group) return
        previous?.remove(id)
        group.add(id)
    }

    private fun remove(type: SyncEntityType, id: String, version: String? = null) {
        live[type]?.remove(id)
        if (type == DIET_CHECK) dietSources.remove(id)
        if (type == MEDICATION_SCHEDULE) scheduleParents.remove(id)
        byChild[type]?.remove(id)?.remove(id)
        when (type) {
            CHAT_SESSION -> cascade(CHAT_MESSAGE, id)
            EXERCISE_SESSION -> cascade(ROUTE_POINT, id)
            STRENGTH_WORKOUT_SESSION -> cascade(SET_LOG, id)
            TRAINING_WEEK -> {
                training.removeWeek(id)
                cascade(TRAINING_TASK_DETAIL, id)
            }
            TRAINING_TASK_DETAIL -> {
                training.removeTask(id)
                cascade(TRAINING_TASK_SESSION, id)
            }
            TRAINING_TASK_SESSION -> training.removeMatch(id, version, live[TRAINING_TASK_DETAIL])
            BP_READING -> cascade(READING_TAG, id)
            MEDICATION -> {
                discontinued.remove(id)
                cascade(MEDICATION_SCHEDULE, id)
                cascade(MEDICATION_DOSE, id)
                cascade(MEDICATION_REVISION, id)
            }
            else -> Unit
        }
    }

    private fun cascade(child: SyncEntityType, id: String) {
        val removed = byParent[child]?.remove(id) ?: return
        if (removed.isEmpty()) return
        removed.forEach {
            live[child]?.remove(it)
            byChild[child]?.remove(it)
            if (child == TRAINING_TASK_SESSION) training.removeMatch(it, null, null)
            if (child == TRAINING_TASK_DETAIL) {
                training.removeTask(it)
                cascade(TRAINING_TASK_SESSION, it)
            }
            if (child == MEDICATION_SCHEDULE) scheduleParents.remove(it)
            if (child == MEDICATION_DOSE) {
                doses.remove(it)
                doseRevisions.remove(it)
            }
        }
        cascades[child] = (cascades[child] ?: 0) + removed.size
    }

    private fun load(type: SyncEntityType, key: String, row: Cursor) {
        val id = row.text(key)
        val version = when (type) {
            CHAT_SESSION -> digest(row.text("title"), row.text("createdAt"), row.text("updatedAt"))
            CHAT_MESSAGE -> digest(row.text("sessionId"), row.text("role"), row.text("text"), row.text("createdAt"))
            STRENGTH_WORKOUT_TEMPLATE -> row.text("updatedAt")
            STRENGTH_WORKOUT_TEMPLATE_ITEM, TAG, USER_PROFILE, READING_TAG -> "0"
            else -> row.text("hlcUpdatedAt")
        }
        live.getOrPut(type) { HashMap() }[id] = version
        if (type == MEDICATION_SCHEDULE || type == MEDICATION_REVISION || type == MEDICATION_DOSE) {
            link(type, row.text("medicationId"), id)
        }
        if (type == MEDICATION_DOSE) {
            row.text("revisionId").takeIf { it.isNotBlank() }?.let { doseRevisions[id] = it }
        }
        when (type) {
            DIET_CHECK -> dietSources[id] = row.text("sourceRaw")
            MEMBER -> if (row.text("isOwner") == "1") owners.add(id)
            MEDICATION -> if (!row.isNull(row.getColumnIndexOrThrow("discontinuedAt"))) discontinued.add(id)
            MEDICATION_SCHEDULE -> scheduleParents[id] = row.text("medicationId")
            MEDICATION_DOSE -> doses.put(
                id, DoseIdentity(
                    row.text("dayStart").toLong(), row.text("medicationId"),
                    row.text("scheduledHour").toInt(), row.text("scheduledMinute").toInt(),
                    row.text("scheduleId").takeIf { it.isNotBlank() },
                ),
            )
            CHAT_MESSAGE, ROUTE_POINT -> link(type, row.text("sessionId"), id)
            SET_LOG -> link(type, row.text("workoutSessionId"), id)
            TRAINING_WEEK -> training.putWeek(
                id, row.text("ownerId"), row.text("weekStartLocalDate"), row.text("revision").toInt(), row.text("statusRaw"),
            )
            TRAINING_TASK_DETAIL -> {
                training.putTask(id, row.text("trainingWeekId"), row.text("trainingTypeRaw"), row.text("statusRaw"))
                link(type, row.text("trainingWeekId"), id)
            }
            TRAINING_TASK_SESSION -> {
                training.putMatch(id, row.text("taskId"))
                link(type, row.text("taskId"), id)
            }
            STRENGTH_WORKOUT_TEMPLATE -> row.text("lastUsedAt").toLongOrNull()?.let { templateUsage[id] = it }
            STRENGTH_WORKOUT_TEMPLATE_ITEM -> link(type, row.text("templateId"), id)
            READING_TAG -> link(type, row.text("readingId"), id)
            else -> Unit
        }
    }

    companion object {
        /** Caller holds SilverBpDatabase.withGatedTransaction across the snapshot and any writes. */
        suspend fun read(db: SilverBpDatabase): RestoreVersions {
            val versions = RestoreVersions()
            val database = db.openHelper.readableDatabase
            val hash = MessageDigest.getInstance("SHA-256")
            val number = ByteBuffer.allocate(Long.SIZE_BYTES)
            suspend fun scan(table: String, load: (Cursor) -> Unit) {
                hash.update(0x10.toByte())
                hash.field(table)
                SyncDao.forEachRestoreRow(database, table) { row ->
                    // Include edits made without advancing the HLC. Hash numbers directly:
                    // no string allocation per numeric field, no loss of floating precision.
                    hash.update(0x11.toByte())
                    for (i in 1 until row.columnCount) {
                        val type = row.getType(i)
                        hash.update(type.toByte())
                        when (type) {
                            Cursor.FIELD_TYPE_NULL -> Unit
                            Cursor.FIELD_TYPE_INTEGER -> hash.update(number.putLong(0, row.getLong(i)).array())
                            Cursor.FIELD_TYPE_FLOAT -> hash.update(number.putDouble(0, row.getDouble(i)).array())
                            Cursor.FIELD_TYPE_STRING -> hash.field(row.getString(i))
                            else -> error("Unexpected restore column type")
                        }
                    }
                    load(row)
                }
            }
            for (type in SyncEntityType.entries) {
                val key = LwwTables.restoreKey(type) ?: continue
                scan(type.tableName) { versions.load(type, key, it) }
            }
            val byTable = SyncEntityType.entries.associateBy { it.tableName }
            scan("tombstone") { row ->
                val type = byTable[row.text("entityType")] ?: return@scan
                versions.tombstones.getOrPut(type) { HashMap() }[row.text("pk")] = row.text("hlc")
                if (type == MEDICATION && row.text("permanentDelete") == "1") {
                    versions.erased.add(row.text("pk"))
                }
            }
            scan("care_grant") {}
            versions.initialCounts = versions.live.mapValues { it.value.size }
            versions.fingerprint = Base64.getEncoder().encodeToString(hash.digest())
            return versions
        }
    }
}

private fun Cursor.text(name: String): String = getString(getColumnIndexOrThrow(name)).orEmpty()

private fun SyncRecord.text(tag: Int) = (payload[tag] as? SyncValue.Text)?.value.orEmpty()
private fun SyncRecord.millis(tag: Int) = ((payload[tag] as? SyncValue.Int64)?.value ?: 0L).toString()

/** Don't let a mapper default a missing measurement to zero or synthesize a blank medication. */
private fun SyncRecord.hasRequiredFields(): Boolean = when (type) {
    BP_READING -> payload[1] is SyncValue.Int64 && payload[2] is SyncValue.Int64
    GLUCOSE_READING, WEIGHT_LOG -> when (val value = payload[1]) {
        is SyncValue.Int64 -> true
        is SyncValue.Double -> value.value.isFinite()
        else -> false
    }
    MEDICATION -> payload[1] is SyncValue.Text
    MEDICATION_REVISION -> MedicationRevisionSyncMapper.decode(this) != null
    else -> true
}

private fun SyncRecord.chatDigest() = when (type) {
    CHAT_SESSION -> digest(text(1), millis(2), millis(3))
    CHAT_MESSAGE -> digest(text(1), text(2), text(3), millis(5))
    else -> error("Expected a chat record")
}

private fun digest(vararg values: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    values.forEach { hash.field(it) }
    return Base64.getEncoder().encodeToString(hash.digest())
}

private fun MessageDigest.field(value: String) {
    val bytes = value.toByteArray()
    for (shift in 24 downTo 0 step 8) update((bytes.size ushr shift).toByte())
    update(bytes)
}

/** Mirrors MedicationDoseSyncMapper's schedule / deterministic Android / legacy time lookups. */
private class DoseIndex {
    private val byId = HashMap<String, DoseIdentity>()
    private val bySchedule = HashMap<Triple<Long, String, String>, MutableList<String>>()
    private val byTime = HashMap<DoseIdentity, MutableList<String>>()

    private fun DoseIdentity.scheduleKey() = scheduleId?.let { Triple(dayStart, medicationId, it) }

    fun remove(id: String) {
        byId.remove(id)?.let { previous ->
            previous.scheduleKey()?.let { bySchedule[it]?.remove(id) }
            byTime[previous.copy(scheduleId = null)]?.remove(id)
        }
    }

    fun put(id: String, key: DoseIdentity) {
        remove(id)
        byId[id] = key
        key.scheduleKey()?.let { bySchedule.getOrPut(it) { ArrayList(1) }.add(id) }
        byTime.getOrPut(key.copy(scheduleId = null)) { ArrayList(1) }.add(id)
    }

    fun match(id: String, key: DoseIdentity): String {
        if (id in byId) return id
        val schedule = key.scheduleKey() ?: return byTime[key]?.firstOrNull() ?: id
        return bySchedule[schedule]?.firstOrNull() ?: key.androidId.takeIf { it in byId } ?: id
    }
}
