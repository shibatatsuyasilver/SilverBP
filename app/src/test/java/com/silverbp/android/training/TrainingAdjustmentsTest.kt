package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.training.TrainingFixtures.today
import com.silverbp.android.training.TrainingFixtures.zone
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingAdjustmentsTest {
    private val history = TrainingHistory()
    private val profile = TrainingFixtures.profile.copy(
        availableDaysMask = 127, availableMinutes = 45, cardioLevel = "advanced", strengthLevel = "advanced",
    )
    private val snapshot = TrainingAnalytics.analyze(history, profile, TrainingSafety.Allow, today, zone)
    private val generator = WeeklyScheduleGenerator(snapshot, today, history)
    private val week = WeekRevisions(today, 0, null, null)
    private val active = week.create(snapshot, generator.generate(), null, "coach", 1, accepted = true)
    private val busy = TrainingIntent(listOf(2, 4, 6), 20)
    private val TrainingTaskDetailEntity.day get() = LocalDate.parse(effectiveDate).dayOfWeek.value
    private val walk = active.tasks.first { it.trainingTypeRaw == "cardio" }
    private val lift = active.tasks.first { it.trainingTypeRaw == "strength" }

    private fun preview(
        intent: TrainingIntent,
        current: TrainingSnapshot = snapshot,
        plan: WeeklyPlan = active,
        expected: WeeklyOverview = WeeklyOverview(current, active = plan),
        routines: TrainingRoutines = TrainingRoutines(),
    ) = WeekRevisions(today, 1, plan, null).preview(intent, expected, current, history, routines, 2)

    @Test fun temporaryLimitsOnlyNarrowExistingDaysAndCombinedBudgets() {
        val restricted = snapshot.copy(profile = profile.copy(
            availableDaysMask = 0b0011111,
            dailyTimeLimitsJson = """{"2":12,"weekly":29}""",
        ))
        val first = checkNotNull(preview(busy, restricted))
        assertTrue(first.before.accepted && !first.plan.accepted)
        assertTrue(first.sameChangeAs(checkNotNull(preview(busy, restricted))))
        assertEquals(busy, first.plan.week.decision()?.limits)
        assertTrue(first.plan.tasks.sumOf { it.targetMinutes!! } <= 29)
        first.plan.tasks.groupBy { it.day }.forEach { (day, tasks) ->
            assertTrue(day == 2 || day == 4)
            assertTrue(tasks.sumOf { it.targetMinutes!! } <= if (day == 2) 12 else 20)
        }
        assertEquals(45, restricted.profile.availableMinutes)
        assertNull(preview(TrainingIntent(listOf(7)), restricted))
        assertNull(preview(TrainingIntent(maxSessionMinutes = 0)))
        val allDays = checkNotNull(preview(TrainingIntent((1..7).toList(), 1440)))
        assertTrue(allDays.plan.tasks.distinctBy { it.day }.size <= 6)
        assertTrue(allDays.plan.tasks.groupBy { it.day }.values.all { tasks -> tasks.sumOf { it.targetMinutes!! } <= 45 })
    }

    @Test fun freshDecisionCannotBeOverriddenByUserOrModelConstraints() {
        for (safety in TrainingSafety.entries.filterNot { it.canSchedule }) {
            val blocked = snapshot.copy(safety = safety)
            assertNull(preview(busy, blocked))
            assertNull(preview(TrainingIntent(action = "swap"), blocked))
            assertTrue(ranked(active, blocked).isEmpty())
        }
        val caution = TrainingAnalytics.analyze(history, profile, TrainingSafety.Caution, today, zone)
        val limited = checkNotNull(preview(busy, caution)).plan
        assertTrue(limited.tasks.isNotEmpty() && limited.tasks.all {
            it.permittedBy(TrainingSafety.Caution) && it.targetMinutes!! <= 10
        })
        val progressive = snapshot.copy(report = TrainingFixtures.regular(profile))
        val gentle = checkNotNull(preview(TrainingIntent(gentle = true), progressive)).plan
        assertEquals(AdjustmentKind.DELOAD, gentle.cardio.kind)
        assertTrue(gentle.tasks.all { it.targetRpeMax!! <= 3 })
        assertTrue(gentle.tasks.filter { it.trainingTypeRaw == "cardio" }.all { it.activityKindRaw == "walking" })
    }

    @Test fun staleResponseChangedSafetyOrChangedRoutineRequiresANewPreview() {
        val first = checkNotNull(preview(busy))
        val replaced = active.copy(week = active.week.copy(id = "different"))
        assertNull(preview(busy, plan = replaced, expected = first.expected))
        val done = active.copy(tasks = active.tasks.map { if (it == walk) it.copy(statusRaw = "completed") else it })
        assertNull(preview(busy, plan = done, expected = first.expected))
        assertNull(preview(busy, snapshot.copy(safety = TrainingSafety.Caution), expected = first.expected))
        assertNull(preview(busy, snapshot.copy(today = today.plusDays(1)), expected = first.expected))
        val changed = checkNotNull(preview(busy, routines = TrainingRoutines(library = emptyList())))
        assertFalse(first.sameChangeAs(changed))
    }

    @Test fun timestampOnlySuggestionWritesAreAllowedButChangesToTasksOrTheProfileRejectStaleEdits() {
        val first = checkNotNull(preview(busy))
        val stamped = snapshot.copy(profile = profile.copy(updatedAt = 31, hlcUpdatedAt = "31-device"))
        assertTrue(first.sameChangeAs(checkNotNull(preview(busy, stamped, expected = first.expected))))
        val changed = stamped.copy(profile = stamped.profile.copy(availableMinutes = 10))
        assertNull(preview(busy, changed, expected = first.expected))
        val updated = active.copy(tasks = active.tasks.map { it.copy(hlcUpdatedAt = "32-device") })
        assertNull(preview(busy, stamped, updated, expected = first.expected))
    }

    @Test fun lockedAndCreditedTasksSurviveChangesAndConflictsRejectThePreview() {
        val locked = walk.copy(manualLocked = true, effectiveDate = today.toString(), targetMinutes = 10)
        val done = lift.copy(statusRaw = "completed", effectiveDate = today.toString())
        val partial = walk.copy(statusRaw = "partial", taskId = "credited", effectiveDate = today.plusDays(2).toString())
        val original = active.copy(tasks = listOf(locked, done, partial))
        assertNull(preview(busy, plan = original))
        assertNull(preview(TrainingIntent(action = "skip", fromDay = 1), plan = original))
        val changed = checkNotNull(preview(TrainingIntent(maxSessionMinutes = 45), plan = original)).plan
        assertEquals(2, original.transfersTo(changed)?.size)
        assertTrue(changed.tasks.any { it.content() == locked.content() })
    }

    @Test fun skipAndSwapRespectStrengthRestAndDoNotBackfillMissingWork() {
        val first = lift.copy(effectiveDate = today.toString())
        val second = lift.copy(taskId = "second", effectiveDate = today.plusDays(3).toString())
        val cardio = walk.copy(effectiveDate = today.plusDays(1).toString())
        val original = active.copy(tasks = listOf(first, second, cardio))
        val unsafe = TrainingIntent(action = "swap", fromDay = 1, toDay = 3)
        assertNull(preview(unsafe, plan = original))
        val changed = checkNotNull(preview(unsafe.copy(toDay = 2), plan = original)).plan
        assertEquals(listOf(2, 4), changed.tasks.filter { it.trainingTypeRaw == "strength" }.map { it.day })
        assertEquals(1, changed.tasks.single { it.trainingTypeRaw == "cardio" }.day)
        val skipped = checkNotNull(preview(TrainingIntent(action = "skip", fromDay = 4), plan = original)).plan
        assertEquals(3, skipped.tasks.size)
        assertEquals("skipped", skipped.tasks.single { it.day == 4 }.statusRaw)
        assertEquals(first.targetSets, skipped.week.strengthTargetSets)
    }

    @Test fun initialDraftSupportsAPreviewAndLaterEditsKeepItsConfirmedLimits() {
        val draft = week.create(snapshot, generator.generate(), null, "coach", 1, accepted = false)
        val initial = WeekRevisions(today, 1, null, draft)
        val first = checkNotNull(initial.preview(
            busy, WeeklyOverview(snapshot, draft = draft), snapshot, history, TrainingRoutines(), 2,
        ))
        val accepted = first.plan.copy(week = first.plan.week.copy(statusRaw = "accepted", acceptedAt = 3))
        val later = checkNotNull(preview(TrainingIntent(action = "skip"), plan = accepted))
        assertEquals(busy, later.plan.week.decision()?.limits)
        assertTrue(later.plan.tasks.all { it.day in busy.availableDays })
        val lighter = checkNotNull(preview(TrainingIntent(gentle = true), plan = accepted))
        assertEquals(busy.copy(gentle = true), lighter.plan.week.decision()?.limits)
        val tighter = snapshot.copy(profile = profile.copy(dailyTimeLimitsJson = """{"2":8,"4":8,"weekly":24}"""))
        val constrained = tighter.constrained(lighter.plan.week.decision()?.limits)
        val edited = WeeklyScheduleGenerator(constrained, today, history).generate()
        assertTrue(edited.tasks.sumOf { it.targetMinutes!! } <= 24)
        edited.tasks.groupBy { it.day }.forEach { (day, tasks) ->
            assertTrue(day in busy.availableDays)
            assertTrue(tasks.sumOf { it.targetMinutes!! } <= if (day == 6) 20 else 8)
        }
        val damaged = snapshot.constrained(TrainingIntent(listOf(33), 12))
        assertTrue(WeeklyScheduleGenerator(damaged, today, history).generate().tasks.isEmpty())
    }

    @Test fun candidatesAreDeterministicFeasibleAndPreferVerifiedCompletionDays() {
        val plan = active.copy(tasks = listOf(walk.copy(effectiveDate = today.toString())))
        val fact = VerifiedInsight("weekday_6", InsightType.WeekdayCompletion, 7, 8, weekday = 6)
        val current = snapshot.copy(report = snapshot.report.copy(trends = TrainingTrends(insights = listOf(fact))))
        val options = ranked(plan, current)
        assertEquals(options, ranked(plan, current))
        assertEquals(listOf("move", "shorten", "walk"), options.map { it.id })
        assertEquals(6, options.first().preview.day)
        for (candidate in options) {
            val revised = WeeklyScheduleGenerator(current, today, history).revise(plan.tasks, walk.taskId, candidate.action)
            assertEquals(candidate.preview, revised?.single())
            assertTrue(generator.feasible(checkNotNull(revised)))
        }
        assertTrue(ranked(plan.copy(tasks = listOf(walk.copy(manualLocked = true))), current).isEmpty())
        assertTrue(ranked(plan.copy(week = plan.week.copy(statusRaw = "draft")), current).isEmpty())
    }

    private fun ranked(plan: WeeklyPlan, current: TrainingSnapshot): List<TrainingAlternative> {
        val planner = WeeklyScheduleGenerator(current, today, history)
        val candidates = plan.tasks.associate { it.taskId to planner.alternatives(plan.tasks, it.taskId) }
        return planner.rankedAlternatives(plan, candidates)
    }
}
