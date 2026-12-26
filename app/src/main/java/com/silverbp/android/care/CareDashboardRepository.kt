package com.silverbp.android.care

import com.silverbp.android.core.db.CareGrantEntity
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.engine.Hlc
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CareDashboardSelection(
    val grantId: String? = null,
    val type: CareDataType? = null,
    val pageIndex: Int = 0,
    val attentionOnly: Boolean = false,
    val accessLost: Boolean = false,
)

internal data class CareDashboardMember(
    val grant: CareGrant,
    val deviceName: String,
    val summary: CareSnapshotSummary,
    val lastSyncAt: Long?,
    val freshness: CareFreshness,
    val validity: CareValidity,
) {
    val needsAttention get() = freshness != CareFreshness.Fresh || validity.expiringSoon
}

internal sealed interface CareDashboardState {
    data object Loading : CareDashboardState
    data object Error : CareDashboardState
    data class Ready(
        val members: List<CareDashboardMember>,
        val selection: CareDashboardSelection,
        val page: CareRecordPage?,
    ) : CareDashboardState {
        val selected get() = members.firstOrNull { it.grant.id == selection.grantId }
        val attentionCount = members.count { it.needsAttention }
        val visibleMembers = if (selection.attentionOnly) members.filter { it.needsAttention } else members
    }
}

/** The only inputs are the local consent ledger and paired-device metadata. */
internal class CareDashboardRepository(
    private val grants: CareGrantRepository,
    private val devices: Flow<List<SyncDeviceEntity>>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Received(val snapshot: CareSnapshot, val deviceName: String, val lastSyncAt: Long?)

    /**
     * Only this subscription owns decoded records. Null means the first authorization
     * check is pending, distinct from a confirmed empty set of grants.
     */
    private fun snapshots(): Flow<List<Received>> = channelFlow {
        val cache = MutableStateFlow<Map<CareGrantEntity, Received>?>(null)
        launch {
            combine(grants.metadataChanges, devices) { rows, peers ->
                val paired = peers.associateBy { it.deviceId }
                rows.filter { it.incoming && it.accepted && it.peerDeviceId in paired } to paired
            }.collectLatest { (rows, paired) ->
                // Remove lost consent before waiting on any reads. A changed watermark
                // alone means a replacement snapshot under the same immutable scope.
                val incoming = rows.associateBy { it.id }
                cache.update { previous ->
                    previous?.filterKeys { row -> incoming[row.id]?.copy(lastHlc = row.lastHlc) == row }
                }
                val refreshed = mutableMapOf<CareGrantEntity, Received>()
                for (row in rows) {
                    val snapshot = cache.value?.get(row)?.snapshot ?: try {
                        grants.readSnapshot(row)
                    } catch (_: IllegalArgumentException) {
                        // Malformed scope, JSON or record. Never log its contents.
                        null
                    } ?: continue
                    val device = paired.getValue(snapshot.grant.sourceDeviceId)
                    refreshed[row] = Received(snapshot, device.name, lastSync(row, device, snapshot))
                }
                cache.value = refreshed.filterValues { it.snapshot.grant.isActive(now()) }
            }
        }

        // Expiry must still clear a page while Room is busy fetching a different grant.
        // Drop expired snapshots at their deadline and also check for wall-clock changes.
        cache.filterNotNull().collectLatest { received ->
            while (true) {
                val at = now()
                val expiry = received.values.minOfOrNull { it.snapshot.grant.expiresAt }
                if (received.values.any { !it.snapshot.grant.isActive(at) }) {
                    cache.compareAndSet(received, received.filterValues { it.snapshot.grant.isActive(at) })
                    break
                }
                send(received.values.toList())
                if (expiry == null) break
                delay((expiry - now()).coerceIn(1L, 1_000L))
            }
        }
    }.buffer(0)

    // The incoming grant watermark dates this specific snapshot. A later device contact
    // may concern another grant. Pairing or receiving an empty list never counts as sync.
    private fun lastSync(row: CareGrantEntity, device: SyncDeviceEntity, snapshot: CareSnapshot): Long? {
        if (snapshot.summary.count == 0) return null
        val sentAt = try { Hlc(row.lastHlc).physicalMs } catch (_: IllegalArgumentException) { 0L }
        return sentAt.takeIf { it > 0 } ?: device.lastSeenAt.takeIf { it > 0 }
    }

    /** Project only summaries and one bounded page. Validate again on every user action. */
    fun observe(
        selection: Flow<CareDashboardSelection>,
        onCorrection: (CareDashboardSelection, CareDashboardSelection) -> Unit = { _, _ -> },
    ): Flow<CareDashboardState.Ready> =
        combine(snapshots(), selection) { received, requested ->
            val at = now()
            val active = received.filter { it.snapshot.grant.isActive(at) }
            val selected = active.firstOrNull { it.snapshot.grant.id == requested.grantId }?.snapshot
            val type = requested.type?.takeIf { selected?.grant?.includes(it) == true }
            val page = selected?.page(type, if (type == requested.type) requested.pageIndex else 0)
            val resolved = requested.copy(
                grantId = selected?.grant?.id,
                type = type,
                pageIndex = page?.pageIndex ?: 0,
                accessLost = requested.accessLost || (requested.grantId != null && selected == null),
            )
            if (resolved != requested) onCorrection(requested, resolved)
            val members = active.map { (snapshot, name, lastSyncAt) ->
                CareDashboardMember(
                    snapshot.grant, name, snapshot.summary, lastSyncAt,
                    snapshot.summary.freshness(at), snapshot.grant.validity(at),
                )
            }.sortedWith(compareByDescending<CareDashboardMember> { it.needsAttention }
                .thenBy { it.summary.latestAt }.thenBy { it.grant.memberName }.thenBy { it.grant.id })
            CareDashboardState.Ready(members, resolved, page)
        }
}
