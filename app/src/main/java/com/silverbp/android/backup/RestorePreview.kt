package com.silverbp.android.backup

import com.silverbp.android.sync.engine.SyncEntityType
import java.io.IOException
import java.util.concurrent.TimeUnit

internal val trainingTypes = setOf(
    SyncEntityType.TRAINING_PROFILE, SyncEntityType.TRAINING_FEEDBACK, SyncEntityType.TRAINING_WEEK,
    SyncEntityType.TRAINING_TASK_DETAIL, SyncEntityType.TRAINING_TASK_SESSION, SyncEntityType.TRAINING_CHECKIN,
)

class StaleRestorePreviewException : IOException("Restore preview has expired or changed")
class InvalidRecoveryCodeException : IOException("Unable to unlock backup")

data class MemberMapping(
    val sourceName: String? = null,
    val targetName: String? = null,
    val isOwner: Boolean = false,
    val remapped: Boolean = false,
    val legacy: Boolean = false,
    val replacesOwner: Boolean = false,
    val newOwner: Boolean = false,
    val skipped: Boolean = false,
)

class RestorePreviews(val merge: RestorePreview, val replace: RestorePreview) {
    fun forMode(mode: BackupManager.ImportMode): RestorePreview =
        if (mode == BackupManager.ImportMode.Merge) merge else replace
}

/** Only summaries and opaque checksums cross the preview/UI boundary. */
data class RestorePreview(
    override val mode: BackupManager.ImportMode = BackupManager.ImportMode.Merge,
    val backupVersion: Int = 0,
    val schemaVersion: Int = 0,
    val createdAt: Long = 0,
    val includesChat: Boolean = false,
    val photoReferences: Int = 0,
    val changedSettingKeys: Set<String> = emptySet(),
    val recordCounts: Map<SyncEntityType, Int> = emptyMap(),
    val localCounts: Map<SyncEntityType, Int> = emptyMap(),
    override val counts: RestoreCounts = emptyMap(),
    override val cascadeDeletes: Map<SyncEntityType, Int> = emptyMap(),
    override val removedByReplace: Map<SyncEntityType, Int> = emptyMap(),
    override val unknownRecords: Map<Int, Int> = emptyMap(),
    override val memberMappings: List<MemberMapping> = emptyList(),
    override val careGrantCount: Int = 0,
    val trainingConflicts: Int = 0,
    val unmatchedTrainingLinks: Int = 0,
    internal val sourceFingerprint: String = "",
    internal val localFingerprint: String = "",
    internal val checkedAtNanos: Long = System.nanoTime(),
) : RestoreSummary {
    val canRestore: Boolean
        get() = mode == BackupManager.ImportMode.Merge || counts.none { (type, decisions) ->
            type != SyncEntityType.SETTINGS_KV && (decisions[RestoreDecision.SkipInvalid] ?: 0) > 0
        }

    val chatLossWarning: Boolean get() = mode == BackupManager.ImportMode.Replace && !includesChat
    val trainingRemovals: Int get() = trainingTypes.sumOf { removedByReplace[it] ?: 0 }

    /** Check the committed set of Room decisions while the transaction can still roll back.
     * A rejected Merge row is reported as Failed. Settings are verified independently. */
    internal fun verifyRoomResult(result: RestoreResult) {
        val partialMerge = mode == BackupManager.ImportMode.Merge && result.total(RestoreDecision.Failed) > 0
        if (mode != result.mode || careGrantCount != result.careGrantCount ||
            removedByReplace != result.removedByReplace || unknownRecords != result.unknownRecords ||
            !partialMerge && (counts - SyncEntityType.SETTINGS_KV != result.counts ||
                memberMappings != result.memberMappings || cascadeDeletes != result.cascadeDeletes)
        ) throw StaleRestorePreviewException()
    }

    internal fun verify(source: String, local: String, now: Long = System.nanoTime()) {
        if (source.isEmpty() || source != sourceFingerprint || local != localFingerprint ||
            now - checkedAtNanos !in 0..TimeUnit.MINUTES.toNanos(15)
        ) throw StaleRestorePreviewException()
    }
}
