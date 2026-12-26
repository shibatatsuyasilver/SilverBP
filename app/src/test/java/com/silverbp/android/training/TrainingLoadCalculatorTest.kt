package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.exercise.ExerciseSessionLiveStore
import com.silverbp.android.exercise.GpsSample
import com.silverbp.android.strength.BodyPart
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal object TrainingFixtures {
    val today: LocalDate = LocalDate.of(2026, 6, 1) // Monday
    val zone: ZoneId = ZoneId.of("Asia/Taipei")
    val profile = TrainingProfileEntity(
        "owner", assessmentVersion = 1, autoProgressionEnabled = true, cardioExperienceMonths = 12,
        strengthExperienceMonths = 12, availableMinutes = 45, recentDaysPerWeek = 3,
    )
    val weeks = (12L downTo 1L).map { today.minusWeeks(it) }
    val dates = weeks.flatMap { listOf(it.plusDays(1), it.plusDays(3), it.plusDays(5)) }
    val adherence = weeks.associateWith { 0.85 }

    fun cardio(date: LocalDate, minutes: Int = 30): ExerciseSession {
        val start = date.atTime(9, 0).atZone(zone).toInstant()
        return ExerciseSession(
            id = UUID(0L, start.epochSecond), kind = ActivityKind.Walking, startedAt = start,
            endedAt = start.plusSeconds((minutes + 20) * 60L), activeDurationMillis = minutes * 60_000L,
            distanceMeters = 1000.0, createdAt = start, updatedAt = start,
        )
    }

    val press = ExerciseCatalogItem("press", "Press", BodyPart.UpperBody, listOf("chest", "arms"), "")
    val squat = ExerciseCatalogItem("squat", "Squat", BodyPart.LowerBody, listOf("legs"), "")
    fun strength(date: LocalDate): StrengthWorkoutSession {
        val start = date.atTime(17, 0).atZone(zone).toInstant().toEpochMilli()
        val sets = (1..3).map { SetLog("$date-$it", "press", it, 10, 40.0, true) }
        return StrengthWorkoutSession(
            "$date", start, start + 45 * 60_000L, items = listOf(press to sets),
            plannedSetsTotal = 3, templateId = "template",
        )
    }

    fun report(
        settings: TrainingProfileEntity = profile,
        cardio: List<ExerciseSession> = emptyList(),
        strength: List<StrengthWorkoutSession> = emptyList(),
        feedback: List<TrainingFeedbackEntity> = emptyList(),
        checkins: List<TrainingCheckinEntity> = emptyList(),
        safetyClear: Boolean = true,
        cardioAdherence: Map<LocalDate, Double> = emptyMap(),
        strengthAdherence: Map<LocalDate, Double> = emptyMap(),
        previousEnd: Long? = null,
    ) = TrainingLoadCalculator.analyze(
        today, zone, settings, cardio, strength, feedback, checkins,
        if (safetyClear) TrainingSafety.Allow else TrainingSafety.Block, cardioAdherence,
        strengthAdherence, previousCardioEnd = previousEnd,
    )

    val walks = dates.map { cardio(it) }
    val responses = walks.map { TrainingFeedbackEntity("cardio", it.id.toString(), sessionRpe = 3) }
    fun regular(
        settings: TrainingProfileEntity = profile,
        feedback: List<TrainingFeedbackEntity> = responses,
        adherenceRates: Map<LocalDate, Double> = adherence,
        checkins: List<TrainingCheckinEntity> = emptyList(),
        safetyClear: Boolean = true,
    ) = report(settings, walks, feedback = feedback, cardioAdherence = adherenceRates,
        checkins = checkins, safetyClear = safetyClear)
}

class TrainingLoadCalculatorTest {
    @Test fun pauseAndTwentyMinutesOnBothSummariesDoNotInflateActualRpeLoad() = with(TrainingFixtures) {
        val start = today.atTime(9, 0).atZone(zone).toInstant()
        val stop = start.plusSeconds(1200)
        val saved = stop.plusSeconds(1200)
        val tracker = ExerciseSessionLiveStore()
        tracker.start(ActivityKind.Walking, start, stepBaseline = null)
        fun sample(seconds: Long) {
            val time = start.plusSeconds(seconds).toEpochMilli()
            tracker.appendSample(GpsSample(time, 0.0, 0.0, 1f, 1f, null), time)
        }
        sample(30)
        sample(60)
        tracker.pause()
        sample(90)
        tracker.snapshotAndFinish(stop)
        val walk = checkNotNull(tracker.snapshotAndFinish(saved)).first
        val weights = StrengthWorkoutLiveStore()
        weights.start(press, start.toEpochMilli())
        weights.logSet(press.id, SetLog("set", press.id, 1, 10, 40.0, true))
        weights.snapshotAndFinish(stop.toEpochMilli())
        val workout = checkNotNull(weights.snapshotAndFinish(saved.toEpochMilli()))
        val week = report(
            cardio = listOf(walk),
            strength = listOf(workout),
            feedback = listOf(
                TrainingFeedbackEntity("cardio", walk.id.toString(), sessionRpe = 3),
                TrainingFeedbackEntity("strength", workout.id, sessionRpe = 4),
            ),
        ).weeks.last()
        assertEquals(stop, walk.endedAt)
        assertEquals(stop.toEpochMilli(), workout.endedAt)
        assertEquals(1.0, week.cardioMinutes, 0.0)
        assertEquals(83.0, week.loadAu)
    }

    @Test fun activeMinutesExcludePausesAndFractionsAreSummedBeforeRounding() = with(TrainingFixtures) {
        val walk = cardio(today, 40)
        val short = walk.copy(id = UUID(1L, 1L), activeDurationMillis = 30_000, distanceMeters = 0.0)
        val feedback = TrainingFeedbackEntity("cardio", walk.id.toString(), sessionRpe = 4,
            durationUsedMillis = 60 * 60_000)
        val week = report(
            cardio = listOf(walk, short, short.copy(id = UUID(1L, 2L))), feedback = listOf(feedback),
        ).weeks.last()
        assertEquals(41.0, week.cardioMinutes, 0.0)
        assertEquals(3, week.cardioSessions)
        assertEquals(1, week.rpeSessions)
        assertEquals(160.0, week.loadAu)
        assertEquals(4.0, week.averageRpe)
        assertEquals(1.0 / 3, week.rpeCoverage, 0.0)
    }

    @Test fun missingOrInvalidEffortStaysUnknownAndZeroIsReportedRest() {
        assertEquals(120.0, TrainingLoadCalculator.sessionLoad(30 * 60_000, 4))
        assertEquals(0.0, TrainingLoadCalculator.sessionLoad(30 * 60_000, 0))
        assertNull(TrainingLoadCalculator.sessionLoad(30 * 60_000, null))
        assertNull(TrainingLoadCalculator.sessionLoad(30 * 60_000, 11))
        assertNull(TrainingLoadCalculator.sessionLoad(0, 5))
    }

    @Test fun importsAndInvalidRecordsCannotInflateMinutesOrMileage() = with(TrainingFixtures) {
        val walk = cardio(today).copy(hcRecordId = "external")
        val machine = walk.copy(
            id = UUID(1, 1), hcRecordId = null, kind = ActivityKind.StairClimber,
            distanceUnitRaw = "floors", floors = 10,
        )
        val week = report(cardio = listOf(
            walk, walk, walk.copy(id = UUID(1, 2)), machine,
            machine.copy(id = UUID(1, 3), activeDurationMillis = -10),
            machine.copy(id = UUID(1, 4), activeDurationMillis = 51 * 60_000),
            cardio(today.plusDays(1)),
        )).weeks.last()
        assertEquals(2, week.sessions)
        assertEquals(60.0, week.cardioMinutes, 0.0)
        assertEquals(1000.0, week.distanceMeters, 0.0)
        assertEquals(0.0, week.distanceByKind[ActivityKind.StairClimber])
        assertNull(week.loadAu)
    }

    @Test fun localStartDayOwnsCrossMidnightAndKeepsModalitiesSeparate() = with(TrainingFixtures) {
        val beforeMidnight = today.atStartOfDay(zone).toInstant().minusSeconds(1)
        val walk = cardio(today).copy(startedAt = beforeMidnight, endedAt = beforeMidnight.plusSeconds(1800))
        val workout = strength(today.minusDays(1)).copy(id = walk.id.toString())
        val report = report(
            cardio = listOf(walk), strength = listOf(workout),
            feedback = listOf(TrainingFeedbackEntity("strength", workout.id, sessionRpe = 5)),
        )
        assertEquals(0, report.weeks.last().sessions)
        val week = report.weeks.dropLast(1).last()
        assertEquals(2, week.sessions)
        assertEquals(1, week.trainingDays)
        assertEquals(1, week.rpeSessions)
        assertEquals(225.0, week.loadAu)
    }

    @Test fun effectiveSetsExcludeSkippedUnfinishedAndZeroRepSetsWhileBodyweightCountsRepsOnly() = with(TrainingFixtures) {
        val workout = strength(today)
        val full = workout.items.single().second
        val mixed = workout.copy(items = listOf(
            press to full + listOf(
                full.first().copy(id = "skipped", skipped = true),
                full.first().copy(id = "incomplete", isCompleted = false),
                full.first().copy(id = "empty", reps = 0),
            ),
            squat to listOf(SetLog("bodyweight", "squat", 1, 15, null, true)),
        ), difficulty = DifficultyFeedback.JustRight)
        val week = report(strength = listOf(mixed, mixed)).weeks.last()
        assertEquals(1, week.strengthSessions)
        assertEquals(4, week.effectiveSets)
        assertEquals(1200.0, week.tonnageKg)
        assertEquals(1, week.exercises.first().skippedSets)
        assertEquals(15, week.exercises.last().reps)
        assertNull(week.exercises.last().tonnageKg)
        assertEquals(mapOf("chest" to 3, "arms" to 3, "legs" to 1), week.muscleGroups)
        assertNull(week.loadAu)
        assertNull(week.averageRpe)
        assertNull(report(strength = listOf(mixed.copy(items = mixed.items.takeLast(1)))).weeks.last().tonnageKg)
    }

    @Test fun sevenDaysCompareToFourNonOverlappingWeeks() = with(TrainingFixtures) {
        val loads = listOf(500, 550, 600, 550, 660)
        val workouts = loads.mapIndexed { index, au -> cardio(today.minusDays(34 - 7L * index), au / 5) }
        val ratings = workouts.map { TrainingFeedbackEntity("cardio", it.id.toString(), sessionRpe = 5) }
        val full = report(cardio = workouts, feedback = ratings)
        assertEquals(1.20, full.loadAcwr)
        assertEquals(1.20, full.cardio.volumeAcwr)
        assertEquals(20.0, full.cardio.weeklyChangePercent)
        assertNull(report(cardio = workouts.takeLast(2), feedback = ratings).loadAcwr)
        assertNull(report(cardio = workouts, feedback = ratings.drop(1)).loadAcwr)
        assertNull(TrainingLoadCalculator.acwr(660.0, List(4) { 0.0 }))
        assertNull(TrainingLoadCalculator.acwr(660.0, List(3) { 550.0 }))
        assertNull(TrainingLoadCalculator.changePercent(100.0, 0.0))
        assertEquals(20.0, TrainingLoadCalculator.changePercent(1440.0, 1200.0))
    }

    @Test fun templateCompletionRequiresPlannedWorkoutsOnSeparateDaysAndYieldsToAFormalSchedule() = with(TrainingFixtures) {
        val workouts = dates.map { strength(it) }
        val ratings = workouts.map { TrainingFeedbackEntity("strength", it.id, sessionRpe = 4) }
        val full = report(strength = workouts, feedback = ratings)
        assertTrue(full.weeks.first().strengthAdherenceFromTemplates)
        assertEquals(1.0, full.weeks.first().strengthAdherence)
        assertEquals(AdjustmentKind.PROGRESS, full.strength.adjustment.kind)
        val formal = report(strength = workouts, feedback = ratings, strengthAdherence = weeks.associateWith { 0.50 })
        assertFalse(formal.weeks.first().strengthAdherenceFromTemplates)
        assertEquals(0.50, formal.weeks.first().strengthAdherence)
        assertEquals(AdjustmentKind.DELOAD, formal.strength.adjustment.kind)
        val missing = workouts.dropLast(1) + workouts.last().copy(plannedSetsTotal = null)
        val partial = report(strength = missing, feedback = ratings)
        assertNull(partial.weeks.dropLast(1).last().strengthAdherence)
        assertEquals(AdjustmentKind.MAINTAIN, partial.strength.adjustment.kind)
        val oneDay = report(strength = listOf(strength(today), strength(today).copy(id = "another")))
        assertNull(oneDay.weeks.last().strengthAdherence)
        val plan = PlannedWorkoutSnapshot.encode(listOf(
            PlannedStrengthExercise(exerciseId = "press", plannedSets = 1),
            PlannedStrengthExercise(exerciseId = "squat", plannedSets = 2, orderIndex = 1),
        ))
        val skippedSquats = report(strength = workouts.map { it.copy(plannedSnapshotJson = plan) })
        assertEquals(1.0 / 3, skippedSquats.weeks.first().strengthAdherence)
    }
}
