package com.silverbp.android.backup

import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.sync.CombinedRoomSyncSink
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.TrainingTaskSessionSyncMapper
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A single pass through either a virtual or a real target. Never shared across operations. */
internal class RestorePlanBuilder(
    private val backup: BackupInspection,
    private val local: RestoreSnapshot,
    private val mode: ImportMode,
) {
    private val replace = mode == ImportMode.Replace
    private val target = if (replace) RestoreVersions() else local.versions
    private val members = buildMap {
        for (record in backup.members()) {
            if (record.isTombstone) continue
            val name = (record.payload[1] as? SyncValue.Text)?.value.orEmpty().take(120)
            val isOwner = (record.payload[2] as? SyncValue.Bool)?.value ?: false
            require(put(record.pk, BackupMember(name, isOwner)) == null) { "Duplicate member" }
        }
    }
    private val sourceOwner = members.filterValues { it.isOwner }.keys.singleOrNull()
    val legacy: Boolean get() = members.isEmpty()
    private val targetOwner = if (replace) sourceOwner else local.ownerId ?: sourceOwner
    private val remap = sourceOwner != null && sourceOwner != targetOwner
    private var trainingConflicts = 0
    private var unmatchedTrainingLinks = 0

    // Resolve only when the first task is reached, after all workouts and deletion
    // markers. A missing workout cannot leave behind an apparent manual completion.
    private val uncreditedTasks by lazy {
        backup.trainingMatches().mapNotNull(TrainingTaskSessionSyncMapper::decode).filter { link ->
            val workout = if (link.sessionType == "cardio") SyncEntityType.EXERCISE_SESSION
                else SyncEntityType.STRENGTH_WORKOUT_SESSION
            link.sessionId !in target.ids(workout)
        }.map { it.taskId }.toSet()
    }

    init {
        require(legacy || sourceOwner != null) { "Expected one backup owner" }
    }

    private fun mappings(): List<MemberMapping> {
        if (legacy) {
            return listOf(MemberMapping(
                targetName = targetOwner?.let(local.names::get),
                isOwner = true, remapped = true, legacy = true,
                replacesOwner = replace && local.ownerId != null,
            ))
        }
        return members.map { (id, member) ->
            val targetId = if (member.isOwner) targetOwner else id
            val name = if (replace) member.name else local.names[targetId] ?: member.name
            MemberMapping(
                sourceName = member.name,
                targetName = name,
                isOwner = member.isOwner,
                remapped = member.isOwner && remap,
                newOwner = member.isOwner && local.ownerId == null,
                skipped = targetId !in target.ids(SyncEntityType.MEMBER) || (!member.isOwner && id == targetOwner),
                replacesOwner = replace && member.isOwner && local.ownerId != null && id != local.ownerId,
            )
        }
    }

    suspend fun preview(): RestorePreview {
        val room = classify { target.simulate(it) }
        val counts = if (local.settings.counts.isEmpty()) room else
            room + (SyncEntityType.SETTINGS_KV to local.settings.counts)
        return RestorePreview(
            mode = mode,
            backupVersion = backup.header.formatVersion,
            schemaVersion = backup.header.schemaVersion,
            createdAt = backup.header.createdAtMs,
            includesChat = backup.header.includesChat,
            photoReferences = backup.photoReferences,
            changedSettingKeys = local.settings.changes.keys.toSet(),
            recordCounts = backup.recordCounts,
            localCounts = local.versions.initialCounts,
            counts = counts,
            cascadeDeletes = if (replace) emptyMap() else target.cascadeDeletes,
            removedByReplace = removals(),
            unknownRecords = backup.unknownRecords,
            memberMappings = mappings(),
            careGrantCount = local.careGrantCount,
            trainingConflicts = trainingConflicts,
            unmatchedTrainingLinks = unmatchedTrainingLinks,
            sourceFingerprint = backup.fingerprint,
            localFingerprint = local.fingerprint,
        )
    }

    suspend fun apply(
        sink: CombinedRoomSyncSink,
        revoked: Int,
        saveTemplate: suspend (WorkoutTemplateBackup) -> Unit = { error("Missing template writer") },
    ): RestoreResult = apply(sink::applyRestore, revoked, saveTemplate)

    suspend fun apply(
        write: suspend (SyncRecord, RestoreVersions) -> RestoreDecision,
        revoked: Int,
        saveTemplate: suspend (WorkoutTemplateBackup) -> Unit = { error("Missing template writer") },
    ): RestoreResult {
        val counts = classify(saveTemplate) { record ->
            try {
                write(record, target)
            } catch (failure: OrphanRecordException) {
                // The mapper rejected this record before writing. All unexpected failures,
                // including database errors and cancellation, roll the transaction back.
                if (replace) throw failure
                RestoreDecision.Failed
            }
        }
        check(!replace || counts.values.none { RestoreDecision.SkipInvalid in it || RestoreDecision.Failed in it })
        return RestoreResult(
            mode = mode,
            counts = counts,
            cascadeDeletes = if (replace) emptyMap() else target.cascadeDeletes,
            removedByReplace = removals(),
            unknownRecords = backup.unknownRecords,
            memberMappings = mappings(),
            careGrantCount = revoked,
        )
    }

    /** Local-only removals are separate from explicit tombstones, including chat when omitted. */
    private fun removals(): Map<SyncEntityType, Int> {
        if (!replace) return emptyMap()
        return buildMap {
            for (type in SyncEntityType.entries) {
                val remaining = target.ids(type)
                val removed = local.versions.ids(type).count { it !in remaining }
                if (removed > 0) put(type, removed)
            }
        }
    }

    private suspend fun classify(
        saveTemplate: suspend (WorkoutTemplateBackup) -> Unit = {},
        process: suspend (SyncRecord) -> RestoreDecision,
    ): RestoreCounts {
        val counts = mutableMapOf<SyncEntityType, MutableMap<RestoreDecision, Int>>()
        fun count(type: SyncEntityType, decision: RestoreDecision) {
            val bucket = counts.getOrPut(type) { mutableMapOf() }
            bucket[decision] = (bucket[decision] ?: 0) + 1
        }
        val context = currentCoroutineContext()
        for (record in backup.roomRecords()) {
            context.ensureActive()
            val decision = when {
                record.type == SyncEntityType.MEMBER && record.isTombstone &&
                    (record.pk == targetOwner || record.pk == sourceOwner) -> RestoreDecision.SkipInvalid
                record.type == SyncEntityType.MEMBER && remap && record.pk == sourceOwner ->
                    RestoreDecision.RemapOwner
                // Never demote the current owner or fold a different relative into the owner.
                record.type == SyncEntityType.MEMBER && record.pk == targetOwner && record.pk != sourceOwner ->
                    RestoreDecision.SkipInvalid
                else -> resolveMember(record)?.let { resolved ->
                    val result = process(resolved)
                    if (result.writesData && record.type == SyncEntityType.TRAINING_WEEK &&
                        resolved.payload[6] != record.payload[6]
                    ) trainingConflicts++
                    // The owner, task and link are valid. Only the workout is missing.
                    // Leave the link in the encrypted source for a later confirmed Merge.
                    if (result == RestoreDecision.SkipInvalid && record.type == SyncEntityType.TRAINING_TASK_SESSION) {
                        unmatchedTrainingLinks++
                    }
                    result
                } ?: RestoreDecision.SkipInvalid
            }
            count(record.type, decision)
        }
        for (group in backup.templates()) {
            context.ensureActive()
            target.restoreTemplate(group, saveTemplate, ::count)
        }
        return counts
    }

    /** Missing fields in single-member backups bind to the owner. Explicit dangling IDs
     * are invalid, never silently reassigned to another person's health history. */
    private fun resolveMember(record: SyncRecord): SyncRecord? {
        if (record.type in trainingTypes) {
            // All six training types are owner-only. A family member in the backup
            // cannot acquire a profile or attach feedback to the owner's workout.
            if (sourceOwner == null || targetOwner == null || targetOwner !in target.ids(SyncEntityType.MEMBER)) {
                return null
            }
            val withdrawCredit = record.type == SyncEntityType.TRAINING_TASK_DETAIL && record.pk in uncreditedTasks
            return target.training.resolve(record, sourceOwner, targetOwner, withdrawCredit)
        }
        if (record.isTombstone) return record
        val tag = when (record.type) {
            SyncEntityType.BP_READING -> 17
            SyncEntityType.GLUCOSE_READING -> 11
            SyncEntityType.WEIGHT_LOG -> 10
            SyncEntityType.MEDICATION -> 4
            else -> return record
        }
        val id = when (val value = record.payload[tag]) {
            null, SyncValue.Null -> null
            is SyncValue.Text -> value.value.takeIf { it.isNotBlank() }
            else -> return null
        }
        if (id != null && id !in members) return null
        if (id != null && id == targetOwner && id != sourceOwner) return null
        val resolved = if (id == null || id == sourceOwner) targetOwner else id
        if (!legacy && resolved !in target.ids(SyncEntityType.MEMBER)) return null
        // For a legacy backup with no local owner the mapper resolves its missing
        // field only when actually writing, after ensureOwnerId inside the transaction.
        if (resolved == null || resolved == id) return record
        return record.copy(payload = record.payload + (tag to SyncValue.Text(resolved)))
    }

    private data class BackupMember(val name: String, val isOwner: Boolean)
}
