package com.silverbp.android.core.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.training.ScheduleAction
import com.silverbp.android.training.TrainingAnalytics
import com.silverbp.android.training.TrainingRepository
import com.silverbp.android.training.TrainingRoutines
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WeeklyTrainingCoordinator
import com.silverbp.android.training.WorkoutStartCoordinator
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrainingDaoTest {
    private fun withDatabase(test: suspend (SilverBpDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java,
        ).build()
        try {
            test(db)
        } finally {
            db.close()
        }
    }

    @Test
    fun draftsUseLegacySettingsAndOldAnalyticsCannotOverwriteConfirmedChanges() = withDatabase { database ->
        var owner = "owner"
        var settings = UserSettings(experienceLevel = "advanced", weeklyAvailabilityDays = 4)
        val repository = TrainingRepository(database, { owner }, { settings })
        val draft = repository.profile()
        assertEquals(0, draft.assessmentVersion)
        assertFalse(draft.autoProgressionEnabled)
        assertEquals("advanced", draft.cardioSelfLevel)
        assertEquals("beginner", draft.cardioLevel)
        assertEquals(4, draft.availableDaysMask.countOneBits())
        repository.saveProfile(draft.copy(assessmentVersion = 1, gentleMode = true))
        settings = UserSettings()
        val original = repository.profile()
        assertTrue(original.gentleMode)
        assertEquals(4, original.availableDaysMask.countOneBits())
        repository.saveSuggestions(original, original.copy(pendingCardioLevel = "intermediate", cardioLevel = "advanced"))
        assertEquals("beginner", repository.profile().cardioLevel)
        assertEquals("intermediate", repository.profile().pendingCardioLevel)
        repository.saveProfile(repository.profile().copy(cardioLevel = "intermediate", pendingCardioLevel = null))
        repository.saveSuggestions(original, original.copy(pendingCardioLevel = "intermediate"))
        assertNull(repository.profile().pendingCardioLevel)

        val checkin = TrainingCheckinEntity(owner, "2026-04-27", "Asia/Taipei", "tired", fatigueLevel = 6)
        repository.saveCheckin(checkin)
        repository.saveCheckin(checkin.copy(readinessRaw = "rest"))
        assertEquals("rest", repository.checkin(checkin.localDate)?.readinessRaw)
        owner = "other"
        assertNull(repository.checkin(checkin.localDate))
        assertNull(repository.savedProfile())
    }

    @Test
    fun joinsByTypeAndSessionStartAndNeverInventsRpeOrLoadsDeletedFeedback() = withDatabase { database ->
        var owner = "owner"
        val repository = TrainingRepository(database, { owner }, { UserSettings() }, { 900_000L })
        val cardio = ExerciseSession(
            kind = ActivityKind.Walking, startedAt = Instant.ofEpochMilli(100),
            endedAt = Instant.ofEpochMilli(180_100), activeDurationMillis = 60_000, distanceMeters = 10.0,
        ).toEntity()
        val id = cardio.id
        database.exerciseDao().insertSession(cardio)
        val workout = StrengthWorkoutSessionEntity(id, 200, 300_200, "", "too_easy", 1, 2)
        val set = SetLogEntity("set", id, "e", 1, 4, null, true, false, "", 2)
        database.strengthWorkoutDao().insertSessionWithSets(workout, listOf(set))
        val answer = TrainingFeedbackEntity("cardio", id, sessionRpe = 3)
        repository.saveFeedback(answer)
        repository.saveFeedback(answer.copy(sessionRpe = 4))
        repository.saveFeedback(TrainingFeedbackEntity("strength", id, difficultyRaw = "just_right"))
        assertEquals(60_000L, repository.feedback("cardio", id)?.durationUsedMillis)
        assertEquals(4, repository.feedback("cardio", id)?.sessionRpe)
        assertEquals(300_000L, repository.feedback("strength", id)?.durationUsedMillis)
        assertNull(repository.feedback("strength", id)?.sessionRpe)
        assertEquals(1, repository.recentFeedback(180_101, 300_200).size)
        val zone = ZoneId.of("Asia/Taipei")
        val snapshot = repository.history(100, 400_000, zone)
        assertEquals(2, snapshot.feedback.size)
        assertEquals(1, snapshot.strength.single().items.single().second.size)
        assertEquals(1, snapshot.cardio.size)
        assertEquals("cardio", repository.history(100, 200, zone).feedback.single().sessionType)
        assertEquals(300_200L, repository.history(400_000, 500_000, zone).previousStrengthEnd)
        owner = "other"
        assertNull(repository.feedback("cardio", id))
        assertTrue(repository.history(100, 400_000, zone).feedback.isEmpty())
        assertTrue(repository.recentFeedback(0, 400_000).isEmpty())
        repository.deleteFeedback("cardio", id)
        owner = "owner"
        database.strengthWorkoutDao().delete(id)
        assertNull(repository.feedback("strength", id))
        assertEquals("cardio", repository.history(100, 400_000, zone).feedback.single().sessionType)
        repository.deleteFeedback("cardio", id)
        assertTrue(repository.recentFeedback(0, 900_000).isEmpty())
    }

    @Test
    fun concurrentReviewsAndRevisionsPreserveOneOfficialPlanAndItsCredits() = withDatabase { database ->
        val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneId.of("Asia/Taipei"))
        val monday = "2026-06-01"
        val repository = TrainingRepository(database, { "owner" }, { UserSettings() }, clock::millis)
        repository.saveProfile(TrainingProfileEntity("owner", assessmentVersion = 1, availableMinutes = 45))
        var state = TrainingSafety.Allow
        val safety = WorkoutStartCoordinator({ flowOf(Unit) }) { state }
        val coordinator = WeeklyTrainingCoordinator(
            database, repository, TrainingAnalytics(repository, safety, clock) { clock.zone },
            safety, { TrainingRoutines(history = it.strength) }, { _, _ -> "coach" }, clock,
        )
        coroutineScope { List(2) { async { coordinator.load() } }.awaitAll() }
        val draft = repository.revisions(monday).single()
        assertEquals("draft", draft.statusRaw)
        state = TrainingSafety.Review
        assertFalse(coordinator.generate(false))
        assertFalse(coordinator.accept(draft.id))
        state = TrainingSafety.Allow
        val accepted = coroutineScope { List(2) { async { coordinator.accept(draft.id) } }.awaitAll() }
        assertEquals(1, accepted.count { it })
        val walk = repository.tasks(draft).single { it.effectiveDate == monday && it.trainingTypeRaw == "cardio" }
        assertEquals(walk, coordinator.startableTask(walk.taskId))
        assertTrue(coordinator.generate(false))
        val preview = checkNotNull(coordinator.load().draft)
        val session = ExerciseSession(
            kind = ActivityKind.Walking, startedAt = clock.instant().minusSeconds(3600),
            endedAt = clock.instant().minusSeconds(1800), activeDurationMillis = 1_800_000L, distanceMeters = 1000.0,
        ).toEntity()
        database.exerciseDao().insertSession(session)
        assertFalse(coordinator.accept(preview.week.id))
        val first = checkNotNull(coordinator.load().active)
        assertEquals(1, first.completed)
        assertEquals(session.id, repository.matches(walk.taskId).single().sessionId)
        val other = first.tasks.first { it.effectiveDate > monday }
        assertTrue(coordinator.revise(other.taskId, ScheduleAction.SKIP))
        assertFalse(coordinator.revise(other.taskId, ScheduleAction.SKIP))
        val after = checkNotNull(coordinator.load().active)
        val completed = after.tasks.single { it.statusRaw == "completed" }
        assertTrue(after.tasks.any { it.statusRaw == "skipped" })
        assertEquals(session.id, repository.matches(completed.taskId).single().sessionId)
        assertTrue(repository.matches(walk.taskId).isEmpty())
        assertEquals("completed", repository.tasks(first.week).single { it.taskId == walk.taskId }.statusRaw)
        assertEquals(listOf("accepted", "superseded", "superseded"), repository.revisions(monday).map { it.statusRaw })
    }

    @Test
    fun oneActiveWeekAndOneMatchPerWorkoutEvenWithoutFeedback() = withDatabase { database ->
        val repository = TrainingRepository(database, { "owner" }, { UserSettings() })
        val week = TrainingWeekEntity(
            "one", "owner", "p", "2026-04-27", "Asia/Taipei", 1, statusRaw = "accepted", createdAt = 1,
        )
        val task = TrainingTaskDetailEntity("t", week.id, "strength", week.weekStartLocalDate, updatedAt = 2)
        repository.saveWeek(week, listOf(task))
        val workout = StrengthWorkoutSessionEntity("s", 100, 200, "", null, 1, 2)
        database.strengthWorkoutDao().insertSession(workout)
        val link = TrainingTaskSessionEntity("t", "strength", "s", matchSourceRaw = "manual", createdAt = 2)
        repository.link(link)
        val next = week.copy(id = "two", revision = 2)
        try {
            repository.saveWeek(next, listOf(task.copy(trainingWeekId = next.id)))
            fail("Duplicate task ids must roll back the whole revision")
        } catch (_: SQLiteConstraintException) {
            assertEquals(week, repository.revisions(week.weekStartLocalDate).single())
        }
        repository.saveWeek(next, listOf(task.copy(taskId = "t2", trainingWeekId = next.id)))
        val revisions = repository.revisions(week.weekStartLocalDate)
        assertEquals(listOf("accepted", "superseded"), revisions.map { it.statusRaw })
        try {
            repository.link(link.copy(id = "second", taskId = "t2"))
            fail("Already allocated workouts cannot be credited twice")
        } catch (_: SQLiteConstraintException) {
            assertEquals(listOf(link), repository.matches("t"))
            assertTrue(repository.matches("t2").isEmpty())
        }
    }
}
