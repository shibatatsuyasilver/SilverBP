package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingCompletionMatcherTest {
    private val day = TrainingFixtures.today
    private val zone = TrainingFixtures.zone
    private val now = day.atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
    private val week = TrainingWeekEntity(
        "w", "owner", "coach", day.toString(), zone.id, 1, statusRaw = "accepted", createdAt = 0,
    )
    private val walk = TrainingTaskDetailEntity(
        "walk", week.id, "cardio", day.toString(), activityKindRaw = "walking", targetMinutes = 30, updatedAt = 0,
    )
    private val lift = TrainingTaskDetailEntity(
        "lift", week.id, "strength", day.toString(), targetSets = 5, updatedAt = 0,
        exercisePlanJson = PlannedWorkoutSnapshot.encode(listOf(
            PlannedStrengthExercise(exerciseId = "press", plannedSets = 2),
            PlannedStrengthExercise(exerciseId = "squat", plannedSets = 3, orderIndex = 1),
        )),
    )

    @Test fun segmentedWalkUsesActiveTimeOnceAndEditsOrDeletionWithdrawStaleCredit() {
        val first = TrainingFixtures.cardio(day, 15).copy(hcRecordId = "import")
        val duplicate = first.copy(id = UUID.randomUUID(), updatedAt = first.updatedAt.minusSeconds(5))
        val wrong = first.copy(id = UUID.randomUUID(), hcRecordId = null, kind = ActivityKind.Running)
        val rest = first.copy(id = UUID.randomUUID(), hcRecordId = null, activeDurationMillis = 0)
        val last = first.copy(id = UUID.randomUUID(), hcRecordId = null, activeDurationMillis = 9 * 60_000)
        val history = TrainingHistory(
            taskDetails = listOf(walk, walk.copy(taskId = "second")),
            cardio = listOf(first, duplicate, wrong, rest, last),
        )
        val initial = TrainingCompletionMatcher.match(history, emptyList(), zone, now)
        assertEquals(listOf("completed", "planned"), initial.tasks.map { it.statusRaw })
        assertEquals(2, initial.links.size)
        assertEquals(setOf(walk.taskId), initial.links.map { it.taskId }.toSet())
        assertEquals(24.0, initial.links.sumOf { it.matchedMinutes ?: 0.0 }, 0.0)
        val review = history.copy(taskDetails = initial.tasks)
        assertEquals(initial, TrainingCompletionMatcher.match(review, initial.links, zone, now + 1))
        val short = review.copy(cardio = listOf(first, last.copy(activeDurationMillis = 8 * 60_000)))
        val partial = TrainingCompletionMatcher.match(short, initial.links, zone, now + 2)
        assertEquals("partial", partial.tasks.first().statusRaw)
        val deleted = TrainingCompletionMatcher.match(
            review.copy(cardio = emptyList()), initial.links, zone, now + 3,
        )
        assertTrue(deleted.links.isEmpty())
        assertTrue(deleted.tasks.all { it.statusRaw == "planned" })
    }

    @Test fun editingTheWorkoutDateReallocatesItsLinkAndChangingActivityWithdrawsIt() {
        val session = TrainingFixtures.cardio(day)
        val tomorrow = walk.copy(taskId = "tomorrow", effectiveDate = day.plusDays(1).toString())
        val history = TrainingHistory(cardio = listOf(session), taskDetails = listOf(walk, tomorrow))
        val before = TrainingCompletionMatcher.match(history, emptyList(), zone, now)
        val edited = TrainingFixtures.cardio(day.plusDays(1)).copy(id = session.id)
        val later = now + 86_400_000L
        val moved = TrainingCompletionMatcher.match(
            history.copy(cardio = listOf(edited), taskDetails = before.tasks), before.links, zone, later,
        )
        assertEquals(listOf("planned", "completed"), moved.tasks.map { it.statusRaw })
        assertEquals(before.links.single().id, moved.links.single().id)
        assertEquals(tomorrow.taskId, moved.links.single().taskId)
        val changed = TrainingCompletionMatcher.match(
            history.copy(cardio = listOf(edited.copy(kind = ActivityKind.Running)), taskDetails = moved.tasks),
            moved.links, zone, later,
        )
        assertTrue(changed.links.isEmpty())
        assertTrue(changed.tasks.all { it.statusRaw == "planned" })
    }

    @Test fun malformedRoutineCannotBeCompletedByAnUnrelatedStrengthWorkout() {
        val history = TrainingHistory(
            strength = listOf(TrainingFixtures.strength(day)),
            taskDetails = listOf(lift.copy(targetSets = 2, exercisePlanJson = "broken")),
        )
        val result = TrainingCompletionMatcher.match(history, emptyList(), zone, now)
        assertTrue(result.links.isEmpty())
        assertEquals("planned", result.tasks.single().statusRaw)
    }

    @Test fun sameIdAcrossModalitiesAndExtraPressesCannotCoverMissingSquats() {
        val first = TrainingFixtures.cardio(day)
        val workout = TrainingFixtures.strength(day).copy(id = first.id.toString())
        val history = TrainingHistory(
            taskDetails = listOf(lift, walk), cardio = listOf(first), strength = listOf(workout, workout),
        )
        val initial = TrainingCompletionMatcher.match(history, emptyList(), zone, now)
        assertEquals(listOf("partial", "completed"), initial.tasks.map { it.statusRaw })
        assertEquals(2, initial.links.distinctBy { it.id }.size)
        assertEquals(2, initial.links.single { it.taskId == "lift" }.matchedSets)
        val squats = (1..4).map { SetLog("s$it", "squat", it, 5, isCompleted = true, skipped = it > 2) }
        val second = workout.copy(id = "squats", items = listOf(TrainingFixtures.squat to squats))
        val complete = TrainingCompletionMatcher.match(
            history.copy(strength = listOf(second, workout), taskDetails = initial.tasks), initial.links, zone, now,
        )
        assertEquals(4, complete.links.sumOf { it.matchedSets ?: 0 })
        assertEquals(1.0, week.plan(complete.tasks).adherence)
    }

    @Test fun movedDatesSkippedAndSafetyHeldTasksAndFutureDaysHaveDistinctAccounting() {
        val future = walk.copy(taskId = "moved", effectiveDate = day.plusDays(2).toString())
        val tasks = listOf(
            walk, lift.copy(statusRaw = "skipped"), future,
            walk.copy(taskId = "pause", safetyReasonRaw = "hold:Block"),
            walk.copy(taskId = "cancelled", statusRaw = "cancelled"),
        )
        val history = TrainingHistory(
            cardio = listOf(TrainingFixtures.cardio(day, 90)), taskDetails = tasks, officialWeeks = listOf(week),
        )
        val result = TrainingCompletionMatcher.match(history, emptyList(), zone, now)
        val plan = week.plan(result.tasks)
        assertEquals(1, result.links.size)
        assertEquals(2, plan.due(day))
        assertEquals(0.5, plan.adherenceToDate(day))
        assertEquals(1.0 / 3, plan.adherence)
        assertNull(plan.adherenceToDate(day.minusDays(1)))
        val report = TrainingAnalytics.analyze(
            history.copy(taskDetails = result.tasks), TrainingFixtures.profile, TrainingSafety.Allow, day, zone,
        ).report.weeks.last()
        assertEquals(1.0, report.cardioAdherence)
        assertEquals(0.0, report.strengthAdherence)
        assertFalse(report.strengthAdherenceFromTemplates)
    }

    @Test fun startsAcrossMidnightStayOnTheOriginalDayAndFutureOrUnfinishedWorkGetsNoCredit() {
        val late = day.atTime(23, 55).atZone(zone).toInstant()
        val walkHome = TrainingFixtures.cardio(day).copy(startedAt = late, endedAt = late.plusSeconds(1800))
        val history = TrainingHistory(
            cardio = listOf(walkHome), taskDetails = listOf(walk, walk.copy(taskId = "tomorrow",
                effectiveDate = day.plusDays(1).toString())),
        )
        assertTrue(TrainingCompletionMatcher.match(history, emptyList(), zone, now).links.isEmpty())
        val result = TrainingCompletionMatcher.match(history, emptyList(), zone, walkHome.endedAt.toEpochMilli())
        assertEquals("walk", result.links.single().taskId)
    }
}
