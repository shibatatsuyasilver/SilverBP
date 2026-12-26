package com.silverbp.android.coach

import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExerciseAdherenceTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val monday = LocalDate.of(2026, 6, 1)
    private val tuesday = monday.plusDays(1)
    private val start = monday.atStartOfDay(zone).toInstant().toEpochMilli()
    private val mondayTask = CoachTask(
        id = "A", planId = "plan", dayOffset = 0, module = LifestyleModule.Exercise,
        title = "", targetValue = 10.0, targetUnit = "min",
    )

    private fun plan(vararg tasks: CoachTask) = CoachPlan(
        "plan", start, start, 1, Phase.Hold, emptyList(), tasks.toList(),
    )

    private fun session(day: LocalDate, activeMinutes: Int, hour: Int = 8): ExerciseSession {
        val time = day.atTime(hour, 0).atZone(zone).toInstant()
        return ExerciseSession(
            UUID(0, time.epochSecond), ActivityKind.IndoorBike, time, time.plusSeconds(30 * 60),
            activeMinutes * 60_000L, distanceMeters = 0.0,
        )
    }

    @Test fun movedTaskAppearsOnceOnlyWhenDueAndCreditsOnlyItsEffectiveDay() {
        val moved = mondayTask.copy(movedDayOffset = 1)
        val plan = plan(moved, moved)
        assertTrue(plan.tasksOn(monday, zone).isEmpty())
        assertEquals(listOf(moved), plan.tasksOn(tuesday, zone))
        val sessions = listOf(session(monday, 10), session(tuesday, 7))
        assertTrue(plan.cardioCredits(sessions, monday, zone).isEmpty())
        val credit = plan.cardioCredits(sessions, tuesday, zone).single()
        assertEquals(7, credit.achievedMinutes)
        assertFalse(credit.completed)
    }

    @Test fun skippedSafetyRestAndOutOfWeekTasksCannotConsumeCredit() {
        val ordinary = mondayTask.copy(id = "valid")
        val plan = plan(
            mondayTask.copy(skipped = true, movedDayOffset = 1),
            mondayTask.copy(id = "held", safetyHold = true),
            mondayTask.copy(id = "rest", intensity = TaskIntensity.Rest),
            mondayTask.copy(id = "invalid", movedDayOffset = 7),
            ordinary,
        )
        assertTrue(plan.tasksOn(tuesday, zone).isEmpty())
        val credit = plan.cardioCredits(listOf(session(monday, 8)), tuesday, zone).single()
        assertEquals(ordinary, credit.task)
        assertTrue(credit.completed)
    }

    @Test fun collidingTasksCanCombinePartialSessionsButCannotReuseRecordsOrSurplusMinutes() {
        val plan = plan(mondayTask.copy(movedDayOffset = 1), mondayTask.copy(id = "B", dayOffset = 1))
        val earlier = session(tuesday, 4)
        val later = session(tuesday, 12, 9)
        val credits = plan.cardioCredits(listOf(later, earlier, later, earlier), tuesday, zone)
        assertEquals(listOf(16, 0), credits.map { it.achievedMinutes })
        assertEquals(listOf(true, false), credits.map { it.completed })
        val third = session(tuesday, 8, 10)
        assertTrue(plan.cardioCredits(listOf(earlier, later, third), tuesday, zone).all { it.completed })
    }

    @Test fun oneHealthConnectRecordCreditsOnlyOneTaskAndSurfacesTheOther() {
        val next = mondayTask.copy(id = "B", dayOffset = 1, movedDayOffset = 0)
        val plan = plan(next, mondayTask)
        val original = session(monday, 10).copy(hcRecordId = "shared")
        val corrected = original.copy(id = UUID(0, 1), updatedAt = original.updatedAt.plusSeconds(1),
            activeDurationMillis = 8 * 60_000L)
        val credits = plan.cardioCredits(listOf(original, corrected), monday, zone)
        assertEquals(listOf(8, 0), credits.map { it.achievedMinutes })
        assertEquals(next, plan.exerciseForDay(monday, zone, credits))
    }

    @Test fun invalidTimesAndManualTaskMarksCannotManufactureActiveMinutes() {
        val plan = plan(mondayTask.copy(completedAtMillis = start))
        val invalid = listOf(session(monday, 31), session(monday, -1, 9))
        val credit = plan.cardioCredits(invalid, monday, zone).single()
        assertFalse(credit.completed)
        assertEquals(0, credit.achievedMinutes)
    }
}
