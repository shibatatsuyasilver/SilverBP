package com.silverbp.android.sync

import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.protocol.SyncRecordSink
import com.silverbp.android.sync.protocol.SyncRecordSource

/** Every LAN path requires an authenticated peer and explicit care consent. */
object LanSyncAdapters {
    fun buildSource(peerId: String): SyncRecordSource = ServiceLocator.careGrantRepository.source(peerId)
    fun buildSink(peerId: String): SyncRecordSink = ServiceLocator.careGrantRepository.sink(peerId)
}
