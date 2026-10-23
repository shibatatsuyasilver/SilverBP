package com.silverbp.android.core.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Local consent ledger. Never included in owner backups or applied to clinical tables. */
@Entity(tableName = "care_grant", indices = [Index("peerDeviceId"), Index("memberId")])
data class CareGrantEntity(
    @PrimaryKey val id: String,
    val peerDeviceId: String?,
    val memberId: String,
    /** Versioned, immutable scope serialized as CareGrant. Includes expiry and revocation revision. */
    val scopeJson: String,
    val incoming: Boolean,
    val accepted: Boolean,
    /** Anti-replay watermark for this grant, independent of the legacy device watermark. */
    val lastHlc: String,
    /** Read-only received projection. Cleared on revoke, expiry, or unpair. */
    val snapshotJson: String?,
)
