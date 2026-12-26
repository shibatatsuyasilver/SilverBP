package com.silverbp.android.core.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration22To23Test {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SilverBpDatabase::class.java)

    @Test fun migrationPreservesClinicalDataAndCreatesEmptyConsentLedger() = runBlocking {
        val name = "migration-22-23.db"
        helper.createDatabase(name, 22).apply {
            execSQL("INSERT INTO medication (id, name, dose, kind, hlcUpdatedAt, memberId) VALUES ('m', 'Existing', '1 tablet', 'medication', '0', 'owner')")
            close()
        }
        helper.runMigrationsAndValidate(name, 23, true, MIGRATION_22_23).use { db ->
            db.query("SELECT name FROM medication WHERE id = 'm'").use { assertTrue(it.moveToFirst()); assertEquals("Existing", it.getString(0)) }
            db.query("SELECT COUNT(*) FROM care_grant").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
            db.query("PRAGMA index_list(care_grant)").use { cursor ->
                val names = mutableSetOf<String>()
                while (cursor.moveToNext()) names += cursor.getString(cursor.getColumnIndexOrThrow("name"))
                assertTrue(names.containsAll(listOf("index_care_grant_peerDeviceId", "index_care_grant_memberId")))
            }
        }
        // Reopen the migrated database with the current Room implementation.
        val db = Room.databaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java, name)
            .addMigrations(MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27).build()
        try {
            val row = CareGrantEntity("g", null, "owner", "{}", false, false, "0", null)
            db.careGrantDao().upsert(row)
            assertEquals(row, db.careGrantDao().find("g"))
            db.careGrantDao().upsert(row.copy(accepted = true))
            assertEquals(1, db.careGrantDao().getAll().size)
            assertTrue(db.careGrantDao().find("g")!!.accepted)
        } finally { db.close() }
    }
}
