package com.silverbp.android.core.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRATION_22_23: Migration = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Consent is deliberately empty after upgrading. Pairing alone grants no access.
        db.execSQL("CREATE TABLE IF NOT EXISTS `care_grant` (`id` TEXT NOT NULL, `peerDeviceId` TEXT, `memberId` TEXT NOT NULL, `scopeJson` TEXT NOT NULL, `incoming` INTEGER NOT NULL, `accepted` INTEGER NOT NULL, `lastHlc` TEXT NOT NULL, `snapshotJson` TEXT, PRIMARY KEY(`id`))")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_care_grant_peerDeviceId` ON `care_grant` (`peerDeviceId`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_care_grant_memberId` ON `care_grant` (`memberId`)")
    }
}
