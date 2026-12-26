package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyPlanLifecycleTest {
    private val day = TrainingFixtures.today
    private val zone = TrainingFixtures.zone
    private val history = TrainingHistory()
    private val current = TrainingAnalytics.analyze(history, TrainingFixtures.profile, TrainingSafety.Allow, day, zone)
    private val generator = WeeklyScheduleGenerator(current, day, history)
    private val empty = WeekRevisions(day, 0, null, null)
    private val schedule = generator.generate()
    private val active = empty.create(current, schedule, null, "coach", 1, accepted = true)

    @Test fun onlyTheCurrentUnchangedDraftCanReplaceTheOfficialRevisionInPlace() {
        val first = WeekRevisions(day, 1, active, null)
        val draft = first.create(current, schedule, null, "coach", 2, accepted = false)
        assertTrue(first.permits("owner", draft))
        val pending = first.copy(revision = 2, draft = draft)
        val confirmed = draft.copy(week = draft.week.copy(statusRaw = "accepted", acceptedAt = 3))
        assertTrue(pending.permits("owner", confirmed))
        assertFalse(pending.permits("other", confirmed))
        assertFalse(pending.permits("owner", confirmed.copy(tasks = confirmed.tasks.drop(1))))
        val official = pending.copy(active = confirmed, draft = null)
        assertFalse(official.permits("owner", confirmed))
        assertFalse(official.permits("owner", active))
        val replacement = pending.create(current, schedule, null, "coach", 4, accepted = false)
        assertFalse(pending.copy(revision = 3, draft = replacement).permits("owner", confirmed))
    }

    @Test fun revisedTasksKeepHistoricalStatusAndTransferEveryCreditExactlyOnce() {
        val done = active.tasks.first().copy(statusRaw = "completed")
        val partial = active.tasks[1].copy(statusRaw = "partial")
        val original = active.copy(tasks = listOf(done, partial) + active.tasks.drop(2))
        val revisions = WeekRevisions(day, 1, original, null)
        val fresh = generator.generate(revisions.fixed(day))
        val draft = revisions.create(current, fresh, null, "coach", 2, accepted = false)
        assertFalse(draft.accepted)
        assertTrue(original.accepted)
        assertEquals(2, draft.week.revision)
        assertEquals(draft, draft.week.plan(draft.tasks))
        assertTrue(draft.sameProposal(fresh))
        assertFalse(draft.sameProposal(fresh.copy(tasks = fresh.tasks - done)))
        val map = checkNotNull(original.transfersTo(draft))
        assertEquals(setOf(done.taskId, partial.taskId), map.keys)
        assertEquals(2, map.values.toSet().size)
        assertTrue(draft.tasks.none { it.taskId in map.keys })
        for (task in listOf(done, partial)) {
            val next = draft.tasks.single { it.taskId == map[task.taskId] }
            assertEquals(task.content(), next.content())
            assertNotEquals(task.trainingWeekId, next.trainingWeekId)
        }
        val lost = draft.copy(tasks = draft.tasks.filterNot { it.statusRaw == "partial" })
        assertNull(original.transfersTo(lost))
        val changed = draft.copy(tasks = draft.tasks.map { if (it.statusRaw == "completed") it.copy(targetMinutes = 1) else it })
        assertNull(original.transfersTo(changed))
    }

    @Test fun fatigueAfterEarlyAcceptanceRechecksOutstandingWorkOnly() {
        val walk = active.tasks.first { it.trainingTypeRaw == "cardio" }
            .copy(targetMinutes = 20, targetRpeMax = 4)
        val tired = current.withPreference(AdjustmentKind.DELOAD)
        assertFalse(active.needsReduction(current, walk))
        assertTrue(active.needsReduction(tired, walk))
        assertTrue(active.needsReduction(tired, walk.copy(statusRaw = "partial")))
        assertFalse(active.needsReduction(tired, walk.copy(statusRaw = "completed")))
        assertFalse(active.needsReduction(tired, walk.copy(effectiveDate = day.minusDays(1).toString())))
        val light = walk.copy(intensityRaw = "light", targetMinutes = 10, targetRpeMax = 3)
        assertFalse(active.needsReduction(tired, light))
        val reduced = active.copy(cardio = tired.report.cardio.adjustment)
        assertFalse(reduced.needsReduction(tired, walk))
    }

    @Test fun advanceProgressionCannotBypassTheNewlyCompletedWeek() {
        val qualified = current.copy(report = TrainingFixtures.regular())
        val planned = active.copy(cardio = qualified.report.cardio.adjustment)
        val walk = planned.tasks.first { it.trainingTypeRaw == "cardio" }
        assertFalse(planned.needsReduction(qualified, walk))
        val missed = TrainingFixtures.adherence + (day.minusWeeks(1) to 0.84)
        val updated = current.copy(report = TrainingFixtures.regular(adherenceRates = missed))
        assertTrue(planned.needsReduction(updated, walk))
        assertTrue(planned.needsReduction(qualified.copy(profile = qualified.profile.copy(autoProgressionEnabled = false)), walk))
    }

    @Test fun manualChoicesCanDeclineProgressButNeverOverrideRecoveryOrSafety() {
        val stable = current.copy(report = TrainingFixtures.regular())
        assertEquals(AdjustmentKind.PROGRESS, stable.report.cardio.adjustment.kind)
        assertEquals(AdjustmentKind.MAINTAIN, stable.withPreference(AdjustmentKind.MAINTAIN).report.cardio.adjustment.kind)
        val reduction = stable.withPreference(AdjustmentKind.DELOAD)
        assertEquals(AdjustmentKind.DELOAD, reduction.report.cardio.adjustment.kind)
        assertEquals(reduction, reduction.withPreference(AdjustmentKind.MAINTAIN))
        val hold = current.copy(report = TrainingFixtures.regular(safetyClear = false))
        assertEquals(hold, hold.withPreference(AdjustmentKind.DELOAD))
        assertEquals(hold, hold.withPreference(AdjustmentKind.MAINTAIN))
    }

    @Test fun olderWarningDuringTheEvidenceWindowStillPreventsProgressOrPromotion() = with(TrainingFixtures) {
        val flag = TrainingCheckinEntity("owner", today.minusDays(9).toString(), zone.id, "pain")
        val report = regular(checkins = listOf(flag))
        assertEquals(AdjustmentKind.MAINTAIN, report.cardio.adjustment.kind)
        assertNull(report.cardio.suggestedLevel)
        val history = TrainingHistory(cardio = walks, feedback = responses, recentBpFlag = true,
            officialWeeks = weeks.map { active.week.copy(id = it.toString(), weekStartLocalDate = it.toString()) },
            taskDetails = weeks.map {
                TrainingTaskDetailEntity(it.toString(), it.toString(), "cardio", it.toString(), "completed", updatedAt = 0)
            })
        fun kind(flagged: Boolean) = TrainingAnalytics.analyze(
            history.copy(recentBpFlag = flagged), profile, TrainingSafety.Allow, today, zone,
        ).report.cardio.adjustment.kind
        assertEquals(AdjustmentKind.PROGRESS, kind(false))
        assertEquals(AdjustmentKind.MAINTAIN, kind(true))
    }

    @Test fun officialWeekWithoutDueStrengthNeverFallsBackToTemplateAdherence() = with(TrainingFixtures) {
        val history = TrainingHistory(
            strength = dates.map(::strength),
            officialWeeks = listOf(active.week.copy(weekStartLocalDate = weeks.last().toString())),
        )
        val report = TrainingAnalytics.analyze(history, profile, TrainingSafety.Allow, today, zone).report
        assertNull(report.weeks.dropLast(1).last().strengthAdherence)
        assertTrue(report.weeks.dropLast(2).last().strengthAdherenceFromTemplates)
    }
}
