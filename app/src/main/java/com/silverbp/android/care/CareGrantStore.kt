package com.silverbp.android.care

import androidx.room.withTransaction
import com.silverbp.android.core.db.CareGrantDao
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CareRecord

/** Storage boundary for running the real consent protocol without Android/Room. */
internal interface CareGrantStore {
    val grants: CareGrantDao
    suspend fun member(id: String): MemberEntity?
    suspend fun ownerId(): String?
    suspend fun peer(id: String): SyncDeviceEntity?
    suspend fun putPeer(peer: SyncDeviceEntity)
    suspend fun removePeer(id: String)
    suspend fun collect(grant: CareGrant, now: Long): List<CareRecord>
    suspend fun <T> withTransaction(block: suspend () -> T): T
}

internal class RoomCareGrantStore(private val db: SilverBpDatabase) : CareGrantStore {
    override val grants = db.careGrantDao()
    private val data = CareDataSource(db)

    override suspend fun member(id: String) = db.memberDao().findById(id)
    override suspend fun ownerId() = db.memberDao().getOwner()?.id
    override suspend fun peer(id: String) = db.syncDao().device(id)
    override suspend fun putPeer(peer: SyncDeviceEntity) = db.syncDao().upsertDevice(peer)
    override suspend fun removePeer(id: String) = db.syncDao().forgetDevice(id)
    override suspend fun collect(grant: CareGrant, now: Long) = data.collect(grant, now)
    override suspend fun <T> withTransaction(block: suspend () -> T): T = db.withTransaction { block() }
}
