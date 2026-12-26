package com.silverbp.android.core.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.coach.MedicationHistoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class Migration25To26Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SilverBpDatabase::class.java)

    @Test
    fun preservesActiveAndStoppedPrescriptionsWithoutInventingDoseHistory() = runBlocking {
        val name = "migration-25-26.db"
        helper.createDatabase(name, 25).use { db ->
            db.execSQL(
                """INSERT INTO medication (id, name, dose, kind, memberId, discontinuedAt, hlcUpdatedAt)
                    VALUES ('a','Active','latest','medication','owner',NULL,'1'),
                           ('b','Stopped','last','supplement','other',3000,'2')""",
            )
            db.execSQL(
                """INSERT INTO medication_schedule (id,medicationId,daysOfWeekMask,hour,minute,enabled,endedAt,hlcUpdatedAt)
                    VALUES ('s','a',127,8,15,1,NULL,'3'),('t','b',127,9,0,0,3000,'4')""",
            )
            db.execSQL(
                """INSERT INTO medication_dose (id,dayStart,medicationId,scheduledHour,scheduledMinute,
                      scheduleId,taken,updatedAt,hlcUpdatedAt)
                    VALUES ('taken',0,'a',8,15,'s',1,1000,'5'),('skipped',0,'b',9,0,NULL,0,2000,'6')""",
            )
            db.execSQL("INSERT INTO tombstone (entityType,pk,hlc,deletedAt) VALUES ('medication','old','7',3000)")
        }
        helper.runMigrationsAndValidate(name, 26, true, MIGRATION_25_26).use { db ->
            db.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            db.query("SELECT permanentDelete FROM tombstone WHERE pk='old'").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }

        val db = Room.databaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java, name)
            .addMigrations(MIGRATION_26_27).build()
        try {
            val a = requireNotNull(db.medicationDao().findById("a"))
            assertEquals(MedicationEntity("a", "Active", "latest", hlcUpdatedAt = "1", memberId = "owner"), a)
            assertEquals(MedicationEntity("b", "Stopped", "last", "supplement", "2", "other", 3000L),
                db.medicationDao().findById("b"))
            assertEquals(2, db.medicationScheduleDao().all().size)
            assertEquals("s", db.medicationScheduleDao().allEnabled().single().id)
            assertEquals(3000L, db.medicationScheduleDao().findById("t")?.endedAt)
            val logs = db.medicationDoseDao().all()
            assertEquals(listOf(
                MedicationDoseEntity("taken", 0L, "a", 8, 15, "s", true, 1000L, "5"),
                MedicationDoseEntity("skipped", 0L, "b", 9, 0, null, false, 2000L, "6"),
            ), logs)
            assertTrue(logs.all { it.revisionId == null })
            assertTrue(db.medicationRevisionDao().all().isEmpty())

            for (id in listOf("owner", "other")) {
                db.memberDao().upsert(MemberEntity(
                    id = id, displayName = id, isOwner = id == "owner", birthYear = null,
                    hasDiabetes = false, hasCKD = false, hasASCVD = false, guideline = "taiwan2022",
                    colorIndex = 0, sortOrder = 0, createdAt = 1, updatedAt = 1,
                ))
            }
            val repo = MedicationHistoryRepository(
                db.medicationDao(), db.medicationScheduleDao(), db.medicationRevisionDao(), db.medicationDoseDao(),
                currentMemberId = { "owner" }, ownerMemberId = { "owner" },
                inTransaction = { block -> db.withGatedTransaction { block() } },
                nowMs = { 120_000_000L }, zone = { ZoneOffset.UTC },
            )
            repo.recordDose(logs.first().copy(id = "new", dayStart = 86_400_000L))
            val timeline = requireNotNull(repo.observeTimeline("owner", a.id).first())
            assertEquals(2, timeline.doses.size)
            assertNull(timeline.revisionFor(timeline.doses.last()))
            val observed = requireNotNull(timeline.revisionFor(timeline.doses.first()))
            assertEquals(MedicationChange.BASELINE, observed.changeType)
            assertNull(observed.startedAt)
            assertEquals(a.dose, observed.dose)
        } finally {
            db.close()
        }
    }
}
