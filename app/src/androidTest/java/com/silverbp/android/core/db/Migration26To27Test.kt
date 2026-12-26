package com.silverbp.android.core.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration26To27Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SilverBpDatabase::class.java)

    @Test
    fun preservesSessionsAndSetsAndKeepsFutureHistoryIndependentOfTemplateEdits() = runBlocking {
        val name = "migration-26-27.db"
        helper.createDatabase(name, 26).use { db ->
            db.execSQL(
                """INSERT INTO strength_workout_session
                    (id,startedAt,endedAt,note,difficultyRaw,createdAt,updatedAt,hlcUpdatedAt)
                    VALUES ('old',1,2,'existing','too_easy',1,2,'3')""",
            )
            db.execSQL(
                """INSERT INTO set_log
                    (id,workoutSessionId,exerciseId,setNumber,reps,weightKg,isCompleted,skipped,notes,createdAt,hlcUpdatedAt)
                    VALUES ('set1','old','a',1,5,NULL,1,0,'',1,'4')""",
            )
        }
        helper.runMigrationsAndValidate(name, 27, true, MIGRATION_26_27).use { db ->
            db.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        }
        val db = Room.databaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java, name)
            .addMigrations(*ALL_MIGRATIONS).build()
        try {
            val templates = db.workoutTemplateDao()
            val workouts = db.strengthWorkoutDao()
            val original = StrengthWorkoutSessionEntity("old", 1, 2, "existing", "too_easy", 1, 2, "3")
            val originalSet = SetLogEntity("set1", "old", "a", 1, 5, null, true, false, "", 1, "4")
            assertEquals(original, workouts.sessionById("old"))
            assertEquals(listOf(originalSet), workouts.setsForSession("old"))
            assertTrue(templates.allTemplates().isEmpty())
            assertTrue(templates.allItems().isEmpty())

            db.exerciseLibraryDao().upsert(ExerciseCatalogItemEntity("a", "A", "upper", "[]", "", false, 1, 1))
            val header = WorkoutTemplateEntity("t", "First", null, 60, 10, 10, null)
            val item = WorkoutTemplateItemEntity("i", "t", "a", 0, 3, 10, null, null, null)
            templates.replace(header, listOf(item))
            try {
                templates.replace(header.copy(name = "Invalid"), listOf(item, item.copy(id = "duplicate")))
                fail("An invalid replacement should roll back the header and items together")
            } catch (_: SQLiteConstraintException) {
                assertEquals(WorkoutTemplateWithItems(header, listOf(item)), templates.get("t"))
            }

            val session = original.copy(
                id = "new", startedAt = 20, endedAt = 30, templateId = "t", templateNameSnapshot = "First",
                plannedSetsTotal = 3, plannedExercisesCount = 1, plannedSnapshotJson = "[]",
            )
            val logged = originalSet.copy(id = "set2", workoutSessionId = session.id, reps = 8)
            workouts.insertSessionWithSets(session, listOf(logged))
            assertEquals(30L, templates.get("t")?.template?.lastUsedAt)
            assertEquals(listOf(logged), workouts.lastCompletedSets("t", listOf("a")))
            assertEquals(listOf("new", "old"), workouts.sessionsWithSets(1, 21).map { it.session.id })
            assertEquals(listOf(originalSet), workouts.sessionsWithSets(1, 20).single().sets)

            templates.delete("t")
            assertNull(templates.get("t"))
            assertTrue(templates.allItems().isEmpty())
            val history = workouts.observeTemplateHistory("t").first().single()
            assertEquals(session, history.session)
            assertEquals(listOf(logged), history.sets)
        } finally {
            db.close()
        }
    }
}
