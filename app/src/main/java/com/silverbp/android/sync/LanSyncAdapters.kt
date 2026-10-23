package com.silverbp.android.sync

import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.protocol.SyncRecordSink
import com.silverbp.android.sync.protocol.SyncRecordSource

/** Every LAN path requires an authenticated peer and explicit care consent. */
object LanSyncAdapters {
    fun buildSource(peerId: String, authenticatedPublicKey: ByteArray): SyncRecordSource =
        buildSource(peerId, authenticatedPublicKey, ServiceLocator.careGrantRepository)
    fun buildSink(peerId: String, authenticatedPublicKey: ByteArray): SyncRecordSink =
        buildSink(peerId, authenticatedPublicKey, ServiceLocator.careGrantRepository)

    internal fun buildSource(peerId: String, authenticatedPublicKey: ByteArray, grants: CareGrantRepository): SyncRecordSource =
        grants.source(peerId, authenticatedPublicKey)
    internal fun buildSink(peerId: String, authenticatedPublicKey: ByteArray, grants: CareGrantRepository): SyncRecordSink =
        grants.sink(peerId, authenticatedPublicKey)
}
