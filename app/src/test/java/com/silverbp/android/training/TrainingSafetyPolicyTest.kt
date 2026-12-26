package com.silverbp.android.training

import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.Phase
import com.silverbp.android.coach.TaskIntensity
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.DatabaseUnavailableException
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.UserSettings
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingSafetyPolicyTest {
    private val now = Instant.parse("2026-12-25T08:00:00Z")
    private val day = now.minus(24, ChronoUnit.HOURS)
    private val normal = reading(120, 79)

    private fun reading(systolic: Int, diastolic: Int, at: Instant = now) =
        BpReading(systolic = systolic, diastolic = diastolic, timestamp = at, memberId = "owner")

    private fun gate(vararg readings: BpReading) = TrainingSafetyPolicy.evaluate(
        readings.toList(), now, ownerId = "owner",
    )

    @Test fun requiresValidRecentOwnerReadingWithin24HoursInclusive() {
        assertEquals(TrainingSafety.Allow, gate(normal.copy(timestamp = day)))
        assertEquals(TrainingSafety.Allow, gate(normal, reading(190, 92).copy(memberId = "relative")))
        for (bad in listOf(
            normal.copy(timestamp = day.minusMillis(1)),
            normal.copy(timestamp = now.plusMillis(1)),
            normal.copy(memberId = "relative"),
            normal.copy(systolic = 0),
            normal.copy(systolic = 80, diastolic = 82),
            normal.copy(confidence = Double.NaN),
            normal.copy(measurementSessionId = "unfinished"),
        )) assertEquals(TrainingSafety.MeasureFirst, gate(bad))
        assertEquals(TrainingSafety.MeasureFirst, gate())
    }

    @Test fun eitherAxisEnforcesExactBoundaryForEveryStartModality() {
        assertEquals(TrainingSafety.Allow, gate(reading(139, 89)))
        for (light in listOf(reading(140, 89), reading(139, 90), reading(159, 99))) {
            val status = gate(light)
            assertEquals(TrainingSafety.Caution, status)
            assertFalse(status.canProgress)
            assertTrue(status.canSchedule)
            assertTrue(status.canStart(ActivityKind.Walking))
            assertFalse(status.canStart(ActivityKind.BriskWalking))
            assertFalse(status.canStart(ActivityKind.Cycling))
            assertFalse(status.canStart(ActivityKind.Running))
            assertFalse(status.canStart(null))
            assertEquals(TaskIntensity.Light, status.intensityCap)
        }
        for (review in listOf(reading(160, 99), reading(159, 100), reading(179, 109))) {
            assertEquals(TrainingSafety.Review, gate(review))
            assertFalse(gate(review).canProgress)
            assertFalse(gate(review).canSchedule)
            assertFalse(gate(review).canStart(ActivityKind.Walking))
        }
        for (blocked in listOf(reading(180, 89, day), reading(150, 110, day), reading(190, 112))) {
            val status = gate(blocked, normal)
            assertEquals(TrainingSafety.Block, status)
            assertFalse(status.canSchedule)
            assertFalse(status.canProgress)
            assertFalse(status.canStart(null))
            assertTrue(ActivityKind.entries.none { status.canStart(it) })
        }
    }

    @Test fun recoveryAndSevenDayMeanUseBoundedWindows() {
        val prior = now.minus(48, ChronoUnit.HOURS)
        val week = now.minus(7, ChronoUnit.DAYS)
        assertEquals(TrainingSafety.Review, gate(normal, reading(180, 95, prior)))
        assertEquals(TrainingSafety.Allow, gate(normal, reading(180, 95, prior.minusMillis(1))))
        assertEquals(TrainingSafety.Review, gate(normal, reading(200, 96, week)))
        assertEquals(TrainingSafety.Allow, gate(normal, reading(200, 96, week.minusMillis(1))))
        assertEquals(TrainingSafety.Review, gate(
            normal, reading(160, 99, now.minusSeconds(3600)),
            reading(155, 105, now.minusSeconds(7200)), reading(168, 92, now.minusSeconds(10800)),
        ))
    }

    @Test fun postGroupNeverAuthorizesAStartButStillCountsForAdverseSigns() {
        val post = reading(127, 82).copy(measurementSessionId = "group", sessionEndedAt = now)
        val sibling = reading(121, 82).copy(measurementSessionId = "group", sessionEndedAt = now)
        fun status(vararg rows: BpReading) = TrainingSafetyPolicy.evaluate(
            rows.toList(), now, postReadingIds = setOf(post.id.toString()),
        )
        assertEquals(TrainingSafety.MeasureFirst, status(post, sibling))
        assertEquals(TrainingSafety.Block, status(post, sibling.copy(systolic = 181)))
        assertEquals(TrainingSafety.Caution, status(normal, post.copy(
            systolic = 205, timestamp = now.minus(3, ChronoUnit.DAYS),
        )))
    }

    @Test fun emergencyAndRestrictionsTakePrecedenceEvenWithoutBP() {
        assertEquals(TrainingSafety.Emergency, TrainingSafetyPolicy.evaluate(emptyList(), now, emergency = true))
        assertEquals(TrainingSafety.Restricted, TrainingSafetyPolicy.evaluate(listOf(normal), now, restricted = true))
        assertEquals(TrainingSafety.Recovery, TrainingSafetyPolicy.evaluate(listOf(normal), now, needsRest = true))
        assertEquals(TrainingSafety.LightRecovery, TrainingSafetyPolicy.evaluate(listOf(normal), now, tired = true))
    }

    @Test fun selfRatedAdvancedNeverBypassesBlocksOrAllowsMissingData() {
        val advanced = UserSettings(experienceLevel = ExperienceLevel.Advanced.raw)
        val phase = CoachEngine.startingPhaseFor(advanced)
        val blocked = listOf(reading(180, 90))
        assertEquals(Phase.Hold, phase)
        assertEquals(TaskIntensity.Rest, CoachEngine.computeWorkoutIntensity(blocked, null, phase, now))
        assertEquals(TaskIntensity.Rest, CoachEngine.computeWorkoutIntensity(emptyList(), null, Phase.Ramp, now))
        assertEquals(TaskIntensity.Rest, CoachEngine.computeWorkoutIntensity(
            listOf(reading(140, 100)), null, Phase.Ramp, now,
        ))
    }

    @Test fun confirmationRechecksLatestSafetyOnStartsAndResumes() = runTest {
        var latest = normal
        val coordinator = WorkoutStartCoordinator({ flowOf(Unit) }) { gate(latest) }
        val preview = coordinator.observe().first()
        assertEquals(TrainingSafety.Allow, preview)
        latest = reading(180, 90)
        val never: (WorkoutStartCoordinator.Clearance) -> Unit = { error("Restricted workout started") }
        for (kind in listOf(null, ActivityKind.Walking, ActivityKind.Running)) {
            assertEquals(TrainingSafety.Block, coordinator.authorize(kind, preview, never))
            assertEquals(TrainingSafety.Block, coordinator.authorize(kind, TrainingSafety.Block, never))
        }
        latest = reading(140, 90)
        coordinator.authorize(ActivityKind.Walking, preview, never)
        coordinator.authorize(ActivityKind.Running, TrainingSafety.Caution, never)
        var started = false
        coordinator.authorize(ActivityKind.Walking, TrainingSafety.Caution) {
            assertEquals(ActivityKind.Walking, it.activity)
            started = true
        }
        assertTrue(started)
    }

    @Test fun failedAndInvalidatedDatabaseReadsPromptMeasurementAndNeverStart() = runTest {
        for (failure in listOf(IllegalStateException("read failed"), DatabaseUnavailableException())) {
            val coordinator = WorkoutStartCoordinator({ flowOf(Unit) }) { throw failure }
            assertEquals(TrainingSafety.MeasureFirst, coordinator.observe().first())
            assertEquals(TrainingSafety.MeasureFirst, coordinator.authorize(ActivityKind.Walking, TrainingSafety.Allow) {
                error("Workout started on a failed read")
            })
        }
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotTreatedAsClearance() = runTest {
        WorkoutStartCoordinator({ flowOf(Unit) }) { throw CancellationException() }.current()
        Unit
    }
}
