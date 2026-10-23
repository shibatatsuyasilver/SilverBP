package com.silverbp.android.sync

import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.protocol.SyncRecordSink
import com.silverbp.android.sync.protocol.SyncRecordSource

/** Every LAN path requires an authenticated peer and explicit care consent. */
object LanSyncAdapters {
    fun buildSource(peerId: String): SyncRecordSource = buildSource(peerId, ServiceLocator.careGrantRepository)
    fun buildSink(peerId: String): SyncRecordSink = buildSink(peerId, ServiceLocator.careGrantRepository)

    internal fun buildSource(peerId: String, grants: CareGrantRepository): SyncRecordSource = grants.source(peerId)
    internal fun buildSink(peerId: String, grants: CareGrantRepository): SyncRecordSink = grants.sink(peerId)
}
