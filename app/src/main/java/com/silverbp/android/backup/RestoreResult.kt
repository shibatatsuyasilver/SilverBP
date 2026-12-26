package com.silverbp.android.backup

import com.silverbp.android.sync.SettingsRestorePlan
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.CancellationException

/** The retry holds only the bounded portable key changes. No backup buffer or recovery code. */
class SettingsRetry internal constructor(internal val plan: SettingsRestorePlan)

data class RestoreResult(
    override val mode: BackupManager.ImportMode = BackupManager.ImportMode.Merge,
    override val counts: RestoreCounts = emptyMap(),
    override val cascadeDeletes: Map<SyncEntityType, Int> = emptyMap(),
    override val removedByReplace: Map<SyncEntityType, Int> = emptyMap(),
    override val unknownRecords: Map<Int, Int> = emptyMap(),
    override val memberMappings: List<MemberMapping> = emptyList(),
    override val careGrantCount: Int = 0,
    val changedSettingKeys: Set<String> = emptySet(),
    internal val retry: SettingsRetry? = null,
) : RestoreSummary {
    val settingsRetryable: Boolean get() = retry != null

    /** Called only after a successful Room commit. Replaces failed counts on retry. */
    internal suspend fun finishSettings(
        plan: SettingsRestorePlan,
        apply: suspend (SettingsRestorePlan) -> Unit,
    ): RestoreResult {
        if (plan.counts.isEmpty()) return this
        val pending = try {
            if (plan.changeCount > 0) apply(plan)
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SettingsRetry(plan)
        }
        val outcomes = if (pending == null) plan.counts else
            plan.counts.filterKeys { !it.writesData } + (RestoreDecision.Failed to plan.changeCount)
        return copy(
            counts = counts + (SyncEntityType.SETTINGS_KV to outcomes),
            changedSettingKeys = if (pending == null) plan.changes.keys.toSet() else emptySet(),
            retry = pending,
        )
    }
}
