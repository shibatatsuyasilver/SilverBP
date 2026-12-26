package com.silverbp.android.core.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.security.DbCipherMigration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Migration24To25Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val plain = FrameworkSQLiteOpenHelperFactory()
    private val cipher = SupportOpenHelperFactory(UUID.randomUUID().toString().toByteArray())

    private fun helper(factory: SupportSQLiteOpenHelper.Factory) = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SilverBpDatabase::class.java,
        emptyList(),
        factory,
    )

    @get:Rule val plainHelper = helper(plain)
    @get:Rule val cipherHelper = helper(cipher)

    @Test fun migratePlaintext() {
        verifyUpgrade("bp-24-25.db", plainHelper, plain, encrypted = false)
    }

    @Test fun migrateEncrypted() {
        System.loadLibrary("sqlcipher")
        verifyUpgrade("bp-24-25-cipher.db", cipherHelper, cipher, encrypted = true)
    }

    private fun verifyUpgrade(
        name: String,
        helper: MigrationTestHelper,
        factory: SupportSQLiteOpenHelper.Factory,
        encrypted: Boolean,
    ) = runBlocking {
        val ids = List(2) { UUID.randomUUID().toString() }
        helper.createDatabase(name, 24).use { db ->
            // A pair one minute apart must remain two standalone readings.
            ids.forEachIndexed { i, id ->
                db.execSQL(
                    """
                    INSERT INTO bp_reading (
                        id, memberId, systolic, diastolic, pulse, timestamp, arm, posture, partOfDay,
                        beforeMedication, confidence, source, note, irregularHeartbeat,
                        createdAt, updatedAt, hlcUpdatedAt, hcRecordId
                    ) VALUES (?, 'owner', 120, 80, 72, ?, 'left', 'sitting', 'morning',
                        1, 1.0, 'manual', 'old', 0, 1000, 2000, '10', 'mirror')
                    """.trimIndent(),
                    arrayOf<Any>(id, 1000L + i * 60000L),
                )
            }
        }
        helper.runMigrationsAndValidate(name, 25, true, MIGRATION_24_25).use { db ->
            val columns = mutableListOf<String>()
            db.query("PRAGMA index_info(index_bp_reading_memberId_measurementSessionId_measurementSequence)").use {
                while (it.moveToNext()) columns += it.getString(it.getColumnIndexOrThrow("name"))
            }
            assertEquals(listOf("memberId", "measurementSessionId", "measurementSequence"), columns)
        }
        assertEquals(encrypted, DbCipherMigration.looksEncrypted(context.getDatabasePath(name)))

        val db = Room.databaseBuilder(context, SilverBpDatabase::class.java, name)
            .openHelperFactory(factory).addMigrations(MIGRATION_25_26, MIGRATION_26_27).build()
        try {
            val dao = db.bpDao()
            for (id in ids) {
                val old = requireNotNull(dao.findById(id))
                assertEquals("owner", old.memberId)
                assertEquals(120, old.systolic)
                assertEquals(80, old.diastolic)
                assertEquals(72, old.pulse)
                assertEquals("old", old.note)
                assertEquals("mirror", old.hcRecordId)
                assertEquals("10", old.hlcUpdatedAt)
                assertNull(old.measurementSessionId)
                assertNull(old.measurementSequence)
                assertNull(old.sessionTargetCount)
                assertNull(old.sessionIntervalSeconds)
                assertNull(old.sessionEndedAt)
            }
            assertTrue(dao.observeOpenSession("owner").first().isEmpty())

            // Test a session across midnight, inserted in reverse order. A
            // partially synchronized end marker still closes the whole group.
            val session = UUID.randomUUID().toString()
            val row = BpReading(
                memberId = "owner", systolic = 121, diastolic = 77,
                timestamp = Instant.parse("2026-01-01T23:59:30Z"),
                measurementSessionId = session, measurementSequence = 1,
                sessionTargetCount = 3, sessionIntervalSeconds = 60,
            ).toEntity()
            val second = row.copy(
                id = UUID.randomUUID().toString(), measurementSequence = 2,
                timestamp = row.timestamp + 60_000L,
            )
            dao.insert(second)
            dao.insert(row)
            assertEquals(listOf(row, second), dao.observeSession("owner", session).first())
            assertEquals(listOf(row, second), dao.observeOpenSession("owner").first())
            assertTrue(dao.observeSession("other", session).first().isEmpty())
            assertTrue(dao.observeOpenSession("other").first().isEmpty())
            dao.update(second.copy(sessionEndedAt = second.timestamp))
            assertTrue(dao.observeOpenSession("owner").first().isEmpty())
            dao.markMirrored(second.id, "owner", "new-mirror")
            assertEquals(second.timestamp, dao.findById(second.id)?.sessionEndedAt)
            assertEquals(4, dao.count())
        } finally {
            db.close()
        }
    }

    @Test fun finalSaveRollsBackEndMarkerOnFailureAndCanBeRetried() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, SilverBpDatabase::class.java).build()
        try {
            val repo = BpRepository(
                db.bpDao(),
                MemberRepository(db.memberDao()),
                inTransaction = { block -> db.withGatedTransaction { block() } },
            )
            val member = repo.ownerId()
            val first = BpReading(
                memberId = member, systolic = 125, diastolic = 80, timestamp = Instant.now(),
                measurementSessionId = UUID.randomUUID().toString(), measurementSequence = 1,
                sessionTargetCount = 2, sessionIntervalSeconds = 60,
            )
            val last = first.copy(id = UUID.randomUUID(), measurementSequence = 2)
            repo.upsert(first)
            db.openHelper.writableDatabase.execSQL(
                """CREATE TRIGGER fail_last BEFORE INSERT ON bp_reading
                   WHEN NEW.measurementSequence = 2 BEGIN SELECT RAISE(ABORT, 'fail'); END""",
            )
            assertTrue(runCatching { repo.upsert(last) }.isFailure)
            assertNull(repo.observeOpenSession(member).first().single().sessionEndedAt)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_last")
            repo.upsert(last)
            assertTrue(repo.observeOpenSession(member).first().isEmpty())
            val rows = repo.observeAll(member).first()
            assertEquals(2, rows.size)
            assertNotNull(rows.map { it.sessionEndedAt }.distinct().single())
        } finally {
            db.close()
        }
    }
}
