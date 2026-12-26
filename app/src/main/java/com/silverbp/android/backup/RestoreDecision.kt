package com.silverbp.android.backup

import com.silverbp.android.sync.engine.SyncEntityType

/** One outcome per input block. Clearing local-only rows in Replace is a separate operation. */
enum class RestoreDecision {
    Insert, Update, Delete, RecordTombstone, KeepNewerLocal, Duplicate, RemapOwner,
    SkipUnsupported, SkipInvalid, Failed;

    val writesData: Boolean get() = this == Insert || this == Update || this == Delete || this == RecordTombstone
}

typealias RestoreCounts = Map<SyncEntityType, Map<RestoreDecision, Int>>

interface RestoreSummary {
    val mode: BackupManager.ImportMode
    val counts: RestoreCounts
    val cascadeDeletes: Map<SyncEntityType, Int>
    val removedByReplace: Map<SyncEntityType, Int>
    val unknownRecords: Map<Int, Int>
    val memberMappings: List<MemberMapping>
    val careGrantCount: Int

    val settingsChanges: Int
        get() = counts[SyncEntityType.SETTINGS_KV].orEmpty().entries.sumOf { (decision, n) ->
            if (decision.writesData) n else 0
        }

    fun total(decision: RestoreDecision): Int =
        counts.values.sumOf { it[decision] ?: 0 } +
            if (decision == RestoreDecision.SkipUnsupported) unknownRecords.values.sum() else 0
}
