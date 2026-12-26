package com.silverbp.android.training

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.strength.PlannedStrengthExercise
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.training.TrainingFixtures.today
import com.silverbp.android.training.TrainingFixtures.zone
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyScheduleGeneratorTest {
    private val base = TrainingFixtures.profile.copy(availableDaysMask = 127, availableMinutes = 60)
    private val middle = base.copy(cardioLevel = "intermediate", strengthLevel = "intermediate")
    private val advanced = base.copy(cardioLevel = "advanced", strengthLevel = "advanced")

    private fun generator(
        profile: TrainingProfileEntity = middle,
        report: TrainingReport = TrainingFixtures.report(settings = profile),
        safety: TrainingSafety = TrainingSafety.Allow,
        history: TrainingHistory = TrainingHistory(),
        date: LocalDate = today,
    ) = WeeklyScheduleGenerator(TrainingSnapshot(date, zone, profile, safety, report, null, emptyList()), today, history)

    private val WeeklySchedule.walks get() = tasks.filter { it.trainingTypeRaw == "cardio" }
    private val WeeklySchedule.lifts get() = tasks.filter { it.trainingTypeRaw == "strength" }
    private val WeeklySchedule.minutes get() = walks.sumOf { it.targetMinutes!! }
    private val WeeklySchedule.sets get() = lifts.sumOf { it.targetSets!! }
    private val TrainingTaskDetailEntity.day get() = LocalDate.parse(effectiveDate)

    @Test fun separateLevelsGiveDistinctRepeatableMixedWeeksAndLeaveARestDay() {
        val weeks = listOf(base, middle, advanced).map { profile ->
            val planner = generator(profile)
            val week = planner.generate()
            assertTrue(week == planner.generate())
            assertTrue(planner.feasible(week.tasks))
            assertTrue(week.walks.isNotEmpty() && week.lifts.isNotEmpty())
            assertTrue(week.tasks.distinctBy { it.day }.size in 2..6)
            assertTrue(week.tasks.all { it.targetRpeMax!! <= 6 })
            assertTrue(week.lifts.all {
                val snapshot = PlannedWorkoutSnapshot.decode(it.exercisePlanJson)
                snapshot.size >= 2 && snapshot.sumOf { item -> item.plannedSets } == it.targetSets
            })
            week
        }
        assertTrue(weeks.zipWithNext().all { (a, b) -> a.minutes < b.minutes && a.sets < b.sets })
        val mixed = generator(base.copy(cardioLevel = "advanced")).generate()
        assertTrue(mixed.minutes == weeks.last().minutes && mixed.sets == weeks.first().sets)
    }

    @Test fun dailyAndWeeklyBudgetsIncludeBothModalitiesWarmupsAndRest() {
        val limited = advanced.copy(
            availableDaysMask = 21, availableMinutes = 20,
            dailyTimeLimitsJson = """{"1":12,"3":0,"5":35,"weekly":24}""",
        )
        val planner = generator(limited)
        val week = planner.generate()
        assertTrue("budget" in week.reasons)
        assertTrue(week.walks.isNotEmpty() && week.lifts.isNotEmpty())
        assertTrue(week.tasks.sumOf { it.targetMinutes!! } <= 24)
        for ((date, tasks) in week.tasks.groupBy { it.day }) {
            assertTrue(date.dayOfWeek.value in setOf(1, 5))
            assertTrue(tasks.sumOf { it.targetMinutes!! } <= if (date == today) 12 else 20)
        }
        assertTrue(planner.feasible(week.tasks))
        assertFalse(planner.feasible(generator().generate().tasks))
        for (limits in listOf("""{"weekly":4}""", "{")) {
            val none = generator(base.copy(dailyTimeLimitsJson = limits)).generate()
            assertTrue(none.tasks.isEmpty() && "budget" in none.reasons)
        }
    }

    @Test fun strengthRecoverySpansBothWeekBoundariesAndRevisions() {
        val source = generator().generate().lifts.first()
        val boundary = source.copy(effectiveDate = today.plusWeeks(1).toString())
        val history = TrainingHistory(strength = listOf(TrainingFixtures.strength(today.minusDays(1))),
            taskDetails = listOf(boundary))
        val planner = generator(advanced, history = history)
        val week = planner.generate()
        assertTrue(week.lifts.first().day > today && week.lifts.last().day < today.plusDays(6))
        assertTrue(week.lifts.zipWithNext().all { (a, b) -> b.day > a.day.plusDays(1) })
        assertTrue(planner.feasible(week.tasks))
        val unsafe = listOf(source.copy(effectiveDate = today.toString()))
        assertFalse(planner.feasible(unsafe))
        val first = source.copy(effectiveDate = today.plusDays(1).toString())
        val second = source.copy(taskId = "second", effectiveDate = today.plusDays(3).toString())
        val moved = planner.alternatives(listOf(first, second), first.taskId)[ScheduleAction.MOVE]
        assertTrue(moved?.day == today.plusDays(5))
    }

    @Test fun gentleModeUsesShortEasyWalksAndConservativeStrength() {
        val week = generator(advanced.copy(gentleMode = true, preferredActivitiesJson = """["running"]""")).generate()
        assertTrue("gentle" in week.reasons)
        assertTrue(week.walks.all { it.activityKindRaw == "walking" && it.targetMinutes!! <= 10 })
        assertTrue(week.tasks.all { it.targetRpeMax!! <= 3 })
        assertTrue(week.lifts.isNotEmpty() && week.sets < generator(base).generate().sets)
    }

    @Test fun stableWeeksProgressFrequencyThenDurationThenIntensityWithinCaps() {
        val report = TrainingFixtures.regular(middle)
        val regular = generator(middle, report).generate()
        assertEquals(AdjustmentKind.PROGRESS, regular.cardio.kind)
        assertTrue(regular.walks.size == 4 && regular.minutes in 93..94)
        fun advance(minutes: Int): WeeklySchedule {
            val prior = regular.walks.map {
                it.copy(effectiveDate = it.day.minusWeeks(1).toString(), targetMinutes = minutes, targetRpeMax = 4)
            }
            return generator(middle, report, history = TrainingHistory(taskDetails = prior)).generate()
        }
        val duration = advance(30)
        assertTrue(duration.minutes == 126 && duration.walks.all { it.targetRpeMax == 4 })
        val intensity = advance(40)
        assertTrue(intensity.minutes == 160 && intensity.walks.count { it.targetRpeMax == 5 } == 1)
        assertTrue(intensity.cardio.percent in 2.5..8.0)
    }

    @Test fun oneQualifyingWeekMissingRatingsOrTightBudgetCannotCauseProgression() {
        val weak = TrainingFixtures.adherence + (today.minusWeeks(2) to 0.84)
        val reports = listOf(
            TrainingFixtures.regular(middle, adherenceRates = weak),
            TrainingFixtures.regular(middle, feedback = emptyList()),
        )
        for (report in reports) {
            val week = generator(middle, report).generate()
            assertEquals(AdjustmentKind.MAINTAIN, week.cardio.kind)
            assertTrue(week.minutes <= 90)
        }
        val tight = middle.copy(dailyTimeLimitsJson = """{"weekly":91}""")
        val week = generator(tight, TrainingFixtures.regular(tight)).generate()
        assertEquals(AdjustmentKind.MAINTAIN, week.cardio.kind)
        assertTrue("progress_limited" in week.reasons && week.minutes <= 90)
    }

    @Test fun fatigueHighRpeAndLongBreakActuallyReducePlannedVolume() {
        val tired = TrainingCheckinEntity("owner", today.toString(), zone.id, "tired", fatigueLevel = 6)
        val fatigued = TrainingFixtures.regular(middle, checkins = listOf(tired))
        val high = TrainingFixtures.regular(middle, feedback = TrainingFixtures.responses.map { it.copy(sessionRpe = 8) })
        for (report in listOf(fatigued, high)) {
            val week = generator(middle, report).generate()
            assertEquals(AdjustmentKind.DELOAD, week.cardio.kind)
            assertTrue(week.minutes in 54..72 && week.walks.all { it.targetRpeMax!! <= 4 })
        }
        assertTrue(generator(middle, fatigued).generate().sets.toDouble() / generator().generate().sets in 0.6..0.8)
        val restart = generator(advanced.copy(breakDays = 45)).generate()
        assertEquals(AdjustmentKind.RESTART, restart.adjustment)
        assertTrue(restart.minutes in 1 until generator(base).generate().minutes)
        assertTrue(restart.sets in 1 until generator(base).generate().sets)
        assertTrue(restart.tasks.all { it.targetRpeMax!! <= 3 })
    }

    @Test fun wholeSetsStayWithinTheDeloadRangeEvenForSmallIntroductoryWeeks() {
        val checkin = TrainingCheckinEntity("owner", today.toString(), zone.id, "tired")
        for (profile in listOf(base, middle, advanced, base.copy(gentleMode = true))) {
            val normal = generator(profile).generate()
            val tired = TrainingAnalytics.analyze(
                TrainingHistory(checkins = listOf(checkin)), profile, TrainingSafety.Allow, today, zone,
            )
            val reduced = generator(profile, tired.report).generate()
            assertEquals(AdjustmentKind.DELOAD, reduced.strength.kind)
            assertTrue(reduced.sets.toDouble() / normal.sets in 0.6..0.8)
            assertTrue(reduced.minutes.toDouble() / normal.minutes in 0.6..0.8)
        }
    }

    @Test fun severeAndReviewReadingsPauseEvenWithProgressEvidenceAndLightDaysOnlyOfferEasyWalks() {
        val now = today.atTime(12, 0).atZone(zone).toInstant()
        val report = TrainingFixtures.regular(middle)
        fun safety(sys: Int, dia: Int) = TrainingSafetyPolicy.evaluate(
            listOf(BpReading(systolic = sys, diastolic = dia, timestamp = now, memberId = "owner")), now,
        )
        for (state in listOf(safety(180, 80), safety(130, 110), safety(160, 80), safety(130, 100), TrainingSafety.MeasureFirst)) {
            val week = generator(middle, report, state).generate()
            assertEquals(AdjustmentKind.SAFETY_HOLD, week.adjustment)
            assertTrue(week.tasks.isEmpty() && "safety" in week.reasons)
        }
        for (state in listOf(safety(140, 80), safety(130, 90), TrainingSafety.LightRecovery)) {
            val week = generator(middle, report, state).generate()
            assertTrue(week.adjustment != AdjustmentKind.PROGRESS && "light" in week.reasons)
            assertTrue(week.tasks.isNotEmpty() && week.tasks.all { it.permittedBy(state) })
        }
    }

    @Test fun revisionsPreserveCompletedPartialAndLockedTasksAndOnlyOfferSafeAlternatives() {
        val planner = generator()
        val original = planner.generate()
        val completed = original.walks.first().copy(statusRaw = "completed")
        val partial = original.walks.last().copy(statusRaw = "partial")
        val lift = original.lifts.first().copy(manualLocked = true)
        val fixed = listOf(completed, partial, lift)
        assertTrue(planner.generate(fixed).tasks.containsAll(fixed))
        assertNull(planner.revise(fixed, completed.taskId, ScheduleAction.SKIP))
        assertNull(planner.revise(fixed, partial.taskId, ScheduleAction.MOVE))
        val options = planner.alternatives(fixed, lift.taskId)
        assertTrue(options == planner.alternatives(fixed, lift.taskId))
        assertTrue(options.getValue(ScheduleAction.SHORTEN).targetSets!! < lift.targetSets!!)
        for ((action, replacement) in options) {
            val result = requireNotNull(planner.revise(fixed, lift.taskId, action))
            assertTrue(replacement.manualLocked && result.containsAll(listOf(completed, partial, replacement)))
        }
        val recovery = generator(safety = TrainingSafety.LightRecovery)
        val held = lift.copy(safetyReasonRaw = "hold:LightRecovery")
        val safe = recovery.alternatives(listOf(held), held.taskId)
        assertEquals(setOf(ScheduleAction.WALK, ScheduleAction.SKIP), safe.keys)
        val walk = safe.getValue(ScheduleAction.WALK)
        assertTrue(walk.activityKindRaw == "walking" && walk.exercisePlanJson == null && walk.targetMinutes!! <= 10)
        assertTrue(walk.safetyReasonRaw?.startsWith("hold:") != true)
    }

    @Test fun restartContinuesWithoutCompoundingAndRecentRecoveryPreventsProgression() {
        val intro = advanced.copy(breakDays = 45)
        val first = generator(intro).generate()
        val previous = TrainingWeekEntity(
            id = "last", ownerId = intro.ownerId, coachPlanId = "coach",
            weekStartLocalDate = today.minusWeeks(1).toString(), zoneId = zone.id, revision = 1,
            statusRaw = "accepted", adjustmentRaw = "restart", createdAt = 0,
        )
        val history = TrainingHistory(
            taskDetails = first.tasks.map { it.copy(effectiveDate = it.day.minusWeeks(1).toString()) },
            officialWeeks = listOf(previous),
        )
        val continuing = generator(intro, history = history).generate()
        assertTrue(continuing.minutes == first.minutes && continuing.sets == first.sets)
        for (mode in listOf("deload", "restart")) {
            val after = generator(middle, TrainingFixtures.regular(middle),
                history = history.copy(officialWeeks = listOf(previous.copy(adjustmentRaw = mode)))).generate()
            assertEquals(AdjustmentKind.MAINTAIN, after.cardio.kind)
            assertTrue(after.minutes <= first.minutes)
        }
    }

    @Test fun strengthAdvancesOnlyComparableExercisesWithStableFeedbackAndAdherence() {
        val initial = generator().generate()
        val plan = PlannedWorkoutSnapshot.decode(initial.lifts.first().exercisePlanJson)
        val sessions = TrainingFixtures.weeks.flatMap { monday ->
            listOf(monday.plusDays(1), monday.plusDays(4)).map { date ->
                val items = plan.map { exercise ->
                    StrengthSeed.items.first { it.id == exercise.exerciseId } to List(exercise.plannedSets) { i ->
                        SetLog("$date-${exercise.id}-$i", exercise.exerciseId, i + 1, exercise.plannedReps, null, true)
                    }
                }
                TrainingFixtures.strength(date).copy(items = items)
            }
        }
        val feedback = sessions.map {
            TrainingFeedbackEntity("strength", it.id, sessionRpe = 4)
        }
        val report = TrainingFixtures.report(
            middle, strength = sessions, feedback = feedback, strengthAdherence = TrainingFixtures.adherence,
        )
        val history = TrainingHistory(
            strength = sessions, taskDetails = initial.lifts.map { it.copy(effectiveDate = it.day.minusWeeks(1).toString()) },
        )
        val next = generator(middle, report, history = history).generate()
        assertEquals(AdjustmentKind.PROGRESS, next.strength.kind)
        assertTrue(next.strength.percent in 2.5..5.0 && next.sets == initial.sets)
        val unproven = generator(middle, report, history = history.copy(strength = emptyList())).generate()
        assertEquals(AdjustmentKind.MAINTAIN, unproven.strength.kind)
        assertTrue("progress_limited" in unproven.reasons)
    }

    @Test fun templateRestUsesAvailableSlackAndMissingEligibleExercisesAreExplained() {
        val template = WorkoutTemplate(
            name = "A", defaultRestSeconds = 120,
            exercises = listOf("st_glute_bridge", "st_dead_bug", "st_calf_raise").mapIndexed { index, id ->
                PlannedStrengthExercise(exerciseId = id, plannedSets = 2, orderIndex = index)
            },
        )
        val snapshot = TrainingSnapshot(today, zone, middle, TrainingSafety.Allow, TrainingFixtures.report(middle), null, emptyList())
        fun generate(routines: TrainingRoutines) = WeeklyScheduleGenerator(snapshot, today, TrainingHistory(), routines).generate()
        val plan = generate(TrainingRoutines(templates = listOf(template)))
        assertTrue(plan.lifts.size == 2 && plan.lifts.all { it.workoutTemplateId == template.id && it.targetMinutes == 21 })
        val unavailable = generate(TrainingRoutines(library = emptyList()))
        assertTrue(unavailable.lifts.isEmpty() && "no_routine" in unavailable.reasons)
        val limited = snapshot.copy(profile = middle.copy(availableMinutes = 7, availableDaysMask = 1))
        val noEquipment = WeeklyScheduleGenerator(limited, today, TrainingHistory(), TrainingRoutines(library = emptyList()))
        assertTrue(noEquipment.generate().walks.size == 1)
        assertFalse(noEquipment.feasible(plan.lifts))
    }

    @Test fun midweekRegenerationDoesNotBackfillOrStackWorkAfterExtraTraining() {
        val history = TrainingHistory(cardio = listOf(TrainingFixtures.cardio(today, 60)))
        val limited = base.copy(dailyTimeLimitsJson = """{"weekly":65}""")
        val week = generator(limited, history = history, date = today.plusDays(2)).generate()
        assertTrue(week.walks.isEmpty() && week.tasks.sumOf { it.targetMinutes!! } <= 5)
        val late = generator(base, date = today.plusDays(5)).generate()
        assertTrue(late.tasks.isNotEmpty() && late.tasks.all { it.day > today.plusDays(4) })
    }
}
