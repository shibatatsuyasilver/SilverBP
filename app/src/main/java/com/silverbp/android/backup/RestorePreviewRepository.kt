package com.silverbp.android.backup

import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.SettingsRestorePlan

/** Read the exact tables used by Replace, without calling the sync exporter (which mints HLCs). */
class RestorePreviewRepository(
    private val database: SilverBpDatabase,
    private val settings: SettingsKvSyncMapper,
    private val grants: CareGrantRepository,
) {
    internal suspend fun preview(backup: BackupInspection): RestorePreviews {
        val snapshot = database.withGatedTransaction { snapshot(backup) }
        // Release the database before simulating either mode. Replace compares against
        // the original IDs, so run it before Merge advances the in-memory version map.
        val replace = RestorePlanBuilder(backup, snapshot, BackupManager.ImportMode.Replace).preview()
        val merge = RestorePlanBuilder(backup, snapshot, BackupManager.ImportMode.Merge).preview()
        return RestorePreviews(merge, replace)
    }

    /** The apply caller holds the same Room transaction through the last write. */
    internal suspend fun snapshot(backup: BackupInspection): RestoreSnapshot {
        val versions = RestoreVersions.read(database)
        val localMembers = database.memberDao().getAll()
        return RestoreSnapshot(
            versions = versions,
            ownerId = localMembers.singleOrNull { it.isOwner }?.id,
            names = localMembers.associate { it.id to it.displayName.take(120) },
            careGrantCount = grants.revocationCount(),
            settings = settings.planRestore(backup.settings()),
        )
    }
}

internal class RestoreSnapshot(
    val versions: RestoreVersions,
    val ownerId: String?,
    val names: Map<String, String>,
    val careGrantCount: Int,
    val settings: SettingsRestorePlan,
) {
    val fingerprint = versions.fingerprint + "/" + settings.localFingerprint
}
