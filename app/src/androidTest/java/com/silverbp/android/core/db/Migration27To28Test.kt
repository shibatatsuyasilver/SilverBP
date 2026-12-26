package com.silverbp.android.core.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration27To28Test {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SilverBpDatabase::class.java)

    @Test
    fun retainsExistingHistoryAndOnlyCreatesAnUnconfirmedOwnerDraft() {
        val name = "migration-27-28.db"
        helper.createDatabase(name, 27).use { db ->
            db.execSQL(
                """INSERT INTO member (id,displayName,isOwner,hasDiabetes,hasCKD,hasASCVD,guideline,
                   colorIndex,sortOrder,archived,createdAt,updatedAt,hlcUpdatedAt)
                   VALUES ('other','',0,0,0,0,'tw',0,1,0,1,2,'1'),('owner','',1,0,0,0,'tw',1,0,0,3,4,'2')""",
            )
            db.execSQL(
                """INSERT INTO exercise_session (id,activityKind,startedAt,endedAt,activeDurationMillis,
                   distanceMeters,source,note,createdAt,updatedAt,hlcUpdatedAt,caloriesIsEstimate,heartRateIsEstimate)
                   VALUES ('c','walking',100,2100,1000,10,'gps','',1,2,'1',1,1)""",
            )
            db.execSQL(
                """INSERT INTO strength_workout_session
                   (id,startedAt,endedAt,note,difficultyRaw,createdAt,updatedAt,hlcUpdatedAt,templateNameSnapshot)
                   VALUES ('s',100,2000,'','too_hard',1,2,'2','A')""",
            )
            db.execSQL(
                """INSERT INTO set_log (id,workoutSessionId,exerciseId,setNumber,reps,weightKg,isCompleted,
                   skipped,notes,createdAt,hlcUpdatedAt) VALUES ('set','s','a',1,6,NULL,1,0,'',1,'3')""",
            )
            db.execSQL("INSERT INTO coach_plan VALUES ('p',1,2,1,'hold','[]','1')")
            db.execSQL(
                """INSERT INTO coach_task (id,planId,dayOffset,moduleRaw,title,intensityRaw,safetyHold,skipped,
                   movedDayOffset,hlcUpdatedAt) VALUES ('t','p',1,'exercise','','light',0,1,2,'1')""",
            )
            db.execSQL(
                """INSERT INTO bp_reading (id,systolic,diastolic,timestamp,arm,posture,partOfDay,
                   beforeMedication,confidence,source,note,irregularHeartbeat,memberId,createdAt,updatedAt,hlcUpdatedAt)
                   VALUES ('b',121,72,1,'left','sitting','morning',0,1,'manual','',0,'owner',1,2,'1')""",
            )
            db.execSQL("INSERT INTO bp_workout_association VALUES ('a','b','c','cardio','pre',1,'1')")
        }
        helper.runMigrationsAndValidate(name, 28, true, MIGRATION_27_28).use { db ->
            db.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            db.query(
                """SELECT ownerId FROM training_profile WHERE assessmentVersion = 0 AND cardioLevel = 'beginner'
                   AND strengthLevel = 'beginner' AND pendingCardioLevel IS NULL AND pendingStrengthLevel IS NULL
                   AND autoProgressionEnabled = 0""",
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("owner", it.getString(0))
            }
            for (table in listOf("training_profile", "exercise_session", "strength_workout_session",
                "coach_plan", "coach_task", "bp_reading", "bp_workout_association", "set_log")) {
                db.query("SELECT 1 FROM $table").use { assertEquals(table, 1, it.count) }
            }
            for (table in listOf("training_feedback", "training_week", "training_task_detail",
                "training_task_session", "training_checkin")) {
                db.query("SELECT 1 FROM $table").use { assertEquals(table, 0, it.count) }
            }
            db.query(
                """SELECT 1 FROM exercise_session c JOIN bp_workout_association a ON a.sessionId = c.id
                   JOIN bp_reading b ON a.bpReadingId = b.id WHERE activeDurationMillis = 1000 AND distanceMeters = 10
                   AND b.memberId = 'owner' AND b.systolic = 121 AND b.diastolic = 72""",
            ).use { assertTrue(it.moveToFirst()) }
            db.query(
                """SELECT 1 FROM strength_workout_session s JOIN set_log l ON s.id = l.workoutSessionId
                   WHERE difficultyRaw = 'too_hard' AND templateNameSnapshot = 'A' AND weightKg IS NULL AND reps = 6""",
            ).use { assertTrue(it.moveToFirst()) }
            db.query("SELECT 1 FROM coach_task WHERE id = 't' AND skipped = 1 AND movedDayOffset = 2")
                .use { assertTrue(it.moveToFirst()) }
        }
    }
}
