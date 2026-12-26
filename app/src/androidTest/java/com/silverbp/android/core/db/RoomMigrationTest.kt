package com.silverbp.android.core.db

import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.coach.CoachRepository
import com.silverbp.android.coach.MedicationHistoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/**
 * Validates every Room migration against the exported schema JSONs (bundled as
 * androidTest assets — see app/build.gradle.kts). Previously the 12 migrations
 * had zero coverage; a version-chain upgrade (v1.0 → later) that silently lost
 * data would not have been caught.
 *
 * Requires a connected device/emulator: `./gradlew :app:connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {

    private val dbName = "migration-test.db"

    private data class MigrationEdge(
        val from: Int,
        val to: Int,
        val migrations: Array<Migration>,
    )

    private val schemaBackedEdges = listOf(
        MigrationEdge(1, 2, arrayOf(MIGRATION_1_2)),
        MigrationEdge(2, 3, arrayOf(MIGRATION_2_3)),
        MigrationEdge(3, 4, arrayOf(MIGRATION_3_4)),
        MigrationEdge(4, 5, arrayOf(MIGRATION_4_5)),
        MigrationEdge(5, 6, arrayOf(MIGRATION_5_6)),
        MigrationEdge(6, 7, arrayOf(MIGRATION_6_7)),
        MigrationEdge(7, 8, arrayOf(MIGRATION_7_8)),
        MigrationEdge(8, 9, arrayOf(MIGRATION_8_9)),
        MigrationEdge(9, 10, arrayOf(MIGRATION_9_10)),
        MigrationEdge(10, 11, arrayOf(MIGRATION_10_11)),
        MigrationEdge(11, 12, arrayOf(MIGRATION_11_12)),
        MigrationEdge(12, 13, arrayOf(MIGRATION_12_13)),
        // TODO: app/schemas/.../SilverBpDatabase/14.json is missing from history.
        // Do not fabricate it; validate 13->15 as a chained edge until a real
        // exported v14 schema is recovered.
        MigrationEdge(13, 15, arrayOf(MIGRATION_13_14, MIGRATION_14_15)),
        MigrationEdge(15, 16, arrayOf(MIGRATION_15_16)),
        MigrationEdge(16, 17, arrayOf(MIGRATION_16_17)),
        MigrationEdge(17, 18, arrayOf(MIGRATION_17_18)),
        MigrationEdge(18, 19, arrayOf(MIGRATION_18_19)),
        MigrationEdge(19, 20, arrayOf(MIGRATION_19_20)),
        MigrationEdge(20, 21, arrayOf(MIGRATION_20_21)),
        MigrationEdge(21, 22, arrayOf(MIGRATION_21_22)),
        MigrationEdge(22, 23, arrayOf(MIGRATION_22_23)),
        MigrationEdge(23, 24, arrayOf(MIGRATION_23_24)),
        MigrationEdge(24, 25, arrayOf(MIGRATION_24_25)),
        MigrationEdge(25, 26, arrayOf(MIGRATION_25_26)),
        MigrationEdge(26, 27, arrayOf(MIGRATION_26_27)),
        MigrationEdge(27, 28, arrayOf(MIGRATION_27_28)),
    )

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        SilverBpDatabase::class.java,
    )

    /** The whole chain applies cleanly and matches the current schema. */
    @Test
    fun migrateAll_1_to_current() {
        helper.createDatabase(dbName, 1).close()
        helper.runMigrationsAndValidate(dbName, SilverBpDatabase.VERSION, true, *ALL_MIGRATIONS).close()
    }

    /** Every schema-backed adjacent edge validates, except missing v14. */
    @Test
    fun migrate_schemaBackedEdges_matchSchemas() {
        for (edge in schemaBackedEdges) {
            val name = "migration-${edge.from}-${edge.to}.db"
            helper.createDatabase(name, edge.from).close()
            helper.runMigrationsAndValidate(name, edge.to, true, *edge.migrations).close()
        }
    }

    @Test
    fun migrate_23_to_24_keepsMedicationActiveAndPreservesSchedulesAndDoses() {
        helper.createDatabase(dbName, 23).use { db ->
            db.execSQL(
                "INSERT INTO medication (id, name, dose, kind, hlcUpdatedAt, memberId) " +
                    "VALUES ('m', 'Existing', '1', 'medication', '1', 'owner')",
            )
            db.execSQL(
                "INSERT INTO medication_schedule (id, medicationId, daysOfWeekMask, hour, minute, enabled, hlcUpdatedAt) " +
                    "VALUES ('s', 'm', 127, 8, 15, 1, '2')",
            )
            db.execSQL(
                "INSERT INTO medication_dose (id, dayStart, medicationId, scheduledHour, scheduledMinute, " +
                    "scheduleId, taken, updatedAt, hlcUpdatedAt) VALUES ('d', 1000, 'm', 8, 15, 's', 1, 2000, '3')",
            )
        }

        helper.runMigrationsAndValidate(dbName, 24, true, MIGRATION_23_24).use { db ->
            db.query(
                """
                SELECT m.discontinuedAt, s.endedAt
                FROM medication m
                JOIN medication_schedule s ON s.medicationId = m.id
                JOIN medication_dose d ON d.medicationId = m.id AND d.scheduleId = s.id
                WHERE m.id = 'm' AND m.memberId = 'owner' AND m.name = 'Existing' AND m.dose = '1'
                  AND m.kind = 'medication' AND m.hlcUpdatedAt = '1'
                  AND s.id = 's' AND s.enabled = 1 AND s.daysOfWeekMask = 127
                  AND s.hour = 8 AND s.minute = 15 AND s.hlcUpdatedAt = '2'
                  AND d.id = 'd' AND d.dayStart = 1000 AND d.scheduledHour = 8 AND d.scheduledMinute = 15
                  AND d.taken = 1 AND d.updatedAt = 2000 AND d.hlcUpdatedAt = '3'
                """.trimIndent(),
            ).use { rows ->
                assertTrue("The medication, schedule and dose should survive unchanged", rows.moveToFirst())
                assertTrue(rows.isNull(0))
                assertTrue(rows.isNull(1))
            }
        }
    }

    @Test
    fun historicalAdherence_isMemberScopedAndCountsOnlyTargetsBeforeRemoval() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java)
            .build()
        try {
            val coach = CoachRepository(
                db.coachPlanDao(), db.sleepDao(), db.dietDao(), db.medicationDoseDao(),
                db.medicationScheduleDao(), db.medicationDao(),
            )
            val zone = ZoneId.of("Asia/Taipei")
            val monday = LocalDate.of(2026, 1, 5)
            val until = monday.plusDays(7).atStartOfDay(zone).toInstant()
            val wednesday = monday.plusDays(2).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            for ((member, taken) in listOf("owner" to 1, "a" to 2, "b" to 0)) {
                val med = MedicationEntity("med-$member", "Item", "", memberId = member)
                val slot = MedicationScheduleEntity("slot-$member", med.id, 127, 8, 0, enabled = true)
                db.medicationDao().upsert(med)
                db.medicationScheduleDao().upsert(slot)
                repeat(taken) { offset ->
                    val day = monday.plusDays(offset.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
                    coach.upsertDose(
                        MedicationDoseEntity("dose-$member-$offset", day, med.id, 8, scheduleId = slot.id,
                            taken = true, updatedAt = day),
                    )
                }
                if (member == "owner") {
                    db.medicationDao().upsert(med.copy(discontinuedAt = wednesday))
                    db.medicationScheduleDao().upsert(slot.discontinued(wednesday, hlc = null))
                }
            }
            assertEquals(1f / 3, coach.medicationAdherence("owner", until, zone), 0.0001f)
            assertEquals(2f / 7, coach.medicationAdherence("a", until, zone), 0.0001f)
            assertEquals(0f, coach.medicationAdherence("b", until, zone), 0f)
            assertTrue(coach.observeMedicationWeeklyProgressPerMed(monday, zone, "owner").first().isEmpty())
            assertEquals(2, coach.observeMedicationWeeklyProgressPerMed(monday, zone, "a").first().single().taken)
        } finally {
            db.close()
        }
    }

    @Test
    fun medicationEditAndRemoval_preserveChildrenWithRoomForeignKeys() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java)
            .build()
        try {
            val meds = db.medicationDao()
            val schedules = db.medicationScheduleDao()
            val doses = db.medicationDoseDao()
            val repository = MedicationHistoryRepository(
                medications = meds,
                schedules = schedules,
                revisions = db.medicationRevisionDao(),
                doses = doses,
                currentMemberId = { "owner" },
                ownerMemberId = { "owner" },
                inTransaction = { block -> db.withGatedTransaction { block() } },
                nowMs = { 3000L },
            )
            val med = MedicationEntity("m", "Original", "1", memberId = "owner")
            val schedule = MedicationScheduleEntity("s", med.id, 127, 8, 15, enabled = true)
            val dose = MedicationDoseEntity("d", 1000L, med.id, 8, 15, schedule.id, taken = true, updatedAt = 2000L)
            repository.saveForCurrentMember(med, listOf(schedule))
            doses.upsertIfScheduled(dose)
            db.openHelper.readableDatabase.query("PRAGMA foreign_keys").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals(1, rows.getInt(0))
            }

            // Check the parent write before a repository save can reinsert the schedule.
            val started = requireNotNull(meds.findById(med.id))
            val edited = started.copy(name = "Edited", dose = "2")
            meds.upsert(edited)
            assertEquals(edited, meds.findById(med.id))
            assertEquals(listOf(schedule), schedules.forMedication(med.id))
            assertEquals(listOf(dose), doses.all())

            val moved = schedule.copy(hour = 9)
            repository.saveForCurrentMember(edited, listOf(moved))
            assertEquals(listOf(moved), schedules.allEnabled())
            assertEquals(listOf(dose), doses.all())

            repository.delete(med.id)
            val history = db.medicationRevisionDao().all()
            assertEquals(3, history.size)
            val removal = history.single { it.changeType == MedicationChange.DISCONTINUE }
            val discontinued = edited.copy(discontinuedAt = 3000L, currentRevisionId = removal.id)
            assertEquals(discontinued, meds.findById(med.id))
            val ended = moved.copy(enabled = false, endedAt = 3000L)
            assertEquals(ended, schedules.findById(schedule.id))
            assertTrue(repository.observeForMember("owner").first().isEmpty())
            assertEquals(listOf(discontinued), repository.observeHistoryForMember("owner").first())
            assertTrue(repository.observeSchedulesForMember("owner").first().isEmpty())
            assertTrue(schedules.allEnabled().isEmpty())
            doses.upsertIfScheduled(dose.copy(taken = false))
            assertEquals(listOf(dose), doses.all())
            assertEquals(1, doses.countTakenInRange("owner", 1000L, 3000L))
            assertEquals(0, doses.countTakenInRange("other", 1000L, 3000L))
            assertEquals(listOf(ended), schedules.forAdherence("owner", 1000L))
            assertTrue(schedules.forAdherence("other", 1000L).isEmpty())
            assertTrue(schedules.forAdherence("owner", 3000L).isEmpty())
            val timeline = requireNotNull(repository.observeTimeline("owner", med.id).first())
            assertEquals(3, timeline.revisions.size)
            assertEquals(listOf(dose), timeline.doses)
            assertTrue(repository.observeTimeline("other", med.id).first() == null)
            assertTrue(repository.permanentlyDelete(med.id, confirmed = true))
            assertTrue(meds.findById(med.id) == null)
            assertTrue(schedules.all().isEmpty())
            assertTrue(doses.all().isEmpty())
            assertTrue(db.medicationRevisionDao().all().isEmpty())
        } finally {
            db.close()
        }
    }

    /** v19 → v20 adds the weight_log table and still matches the v20 schema. */
    @Test
    fun migrate_19_to_20_matchesSchema() {
        helper.createDatabase(dbName, 19).close()
        helper.runMigrationsAndValidate(dbName, 20, true, MIGRATION_19_20).close()
    }

    /** v20 → v21 adds medication_dose.scheduledMinute / scheduleId. */
    @Test
    fun migrate_20_to_21_matchesSchema() {
        helper.createDatabase(dbName, 20).close()
        helper.runMigrationsAndValidate(dbName, 21, true, MIGRATION_20_21).close()
    }

    /**
     * v21 → v22 adds the medication_dose → medication FK and drops orphan doses
     * (rows whose medicationId has no parent) while preserving valid ones.
     */
    @Test
    fun migrate_21_to_22_dropsOrphanMedicationDoses_keepsValid() {
        helper.createDatabase(dbName, 21).apply {
            execSQL(
                "INSERT INTO medication (id, name, dose, kind, hlcUpdatedAt, memberId) " +
                    "VALUES ('m1', 'Amlodipine', '5mg', 'medication', '0', 'owner')",
            )
            // Valid dose: its medicationId points at the seeded medication.
            execSQL(
                "INSERT INTO medication_dose (id, dayStart, medicationId, scheduledHour, " +
                    "scheduledMinute, scheduleId, taken, updatedAt, hlcUpdatedAt) " +
                    "VALUES ('d_valid', 1000, 'm1', 8, 0, NULL, 1, 1000, '0')",
            )
            // Orphan dose: medicationId has no matching medication row.
            execSQL(
                "INSERT INTO medication_dose (id, dayStart, medicationId, scheduledHour, " +
                    "scheduledMinute, scheduleId, taken, updatedAt, hlcUpdatedAt) " +
                    "VALUES ('d_orphan', 1000, 'm_missing', 8, 0, NULL, 1, 1000, '0')",
            )
            close()
        }

        helper.runMigrationsAndValidate(dbName, 22, true, MIGRATION_21_22).use { db ->
            db.query("SELECT id FROM medication_dose WHERE id = 'd_valid'").use { c ->
                assertTrue("valid dose should survive the migration", c.moveToFirst())
                assertEquals("d_valid", c.getString(0))
            }
            db.query("SELECT COUNT(*) FROM medication_dose WHERE id = 'd_orphan'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("orphan dose should be dropped by the migration", 0, c.getInt(0))
            }
        }
    }

    /** v12 → v13 adds hcRecordId (defaulting NULL) and preserves existing rows. */
    @Test
    fun migrate_12_to_13_addsHcRecordId_preservesRows() {
        helper.createDatabase(dbName, 12).apply {
            execSQL(
                "INSERT INTO bp_reading (id, systolic, diastolic, pulse, timestamp, arm, " +
                    "posture, partOfDay, beforeMedication, photoFilename, confidence, source, " +
                    "note, irregularHeartbeat, medicationId, createdAt, updatedAt, hlcUpdatedAt) " +
                    "VALUES ('r1', 120, 80, 70, 1000, 'left', 'sitting', 'morning', 1, NULL, " +
                    "1.0, 'manual', '', 0, NULL, 1000, 1000, '0')",
            )
            close()
        }

        helper.runMigrationsAndValidate(dbName, 13, true, MIGRATION_12_13).use { db ->
            db.query("SELECT id, systolic, hcRecordId FROM bp_reading WHERE id = 'r1'").use { c ->
                assertTrue("seeded row should survive the migration", c.moveToFirst())
                assertEquals("r1", c.getString(0))
                assertEquals(120, c.getInt(1))
                assertTrue("hcRecordId should default to NULL", c.isNull(2))
            }
        }
    }
}
