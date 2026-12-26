package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CareGrantDao {
    @Query("SELECT * FROM care_grant ORDER BY id")
    fun observeAll(): Flow<List<CareGrantEntity>>

    // A consent or watermark change invalidates this flow without materializing any payload.
    @Query("""
        SELECT id, peerDeviceId, memberId, scopeJson, incoming, accepted, lastHlc, NULL AS snapshotJson
        FROM care_grant ORDER BY id
    """)
    fun observeMetadata(): Flow<List<CareGrantEntity>>

    @Query("SELECT * FROM care_grant ORDER BY id")
    suspend fun getAll(): List<CareGrantEntity>

    @Query("SELECT * FROM care_grant WHERE id = :id")
    suspend fun find(id: String): CareGrantEntity?

    @Query("SELECT * FROM care_grant WHERE peerDeviceId = :peerId ORDER BY id")
    suspend fun forPeer(peerId: String): List<CareGrantEntity>

    @Upsert
    suspend fun upsert(grant: CareGrantEntity)

    @Query("DELETE FROM care_grant")
    suspend fun clear()
}
