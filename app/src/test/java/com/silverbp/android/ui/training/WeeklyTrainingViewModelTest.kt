package com.silverbp.android.ui.training

import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.LoadAdjustment
import com.silverbp.android.training.ScheduleAction
import com.silverbp.android.training.TrainingAlternative
import com.silverbp.android.training.TrainingAnalytics
import com.silverbp.android.training.TrainingFixtures
import com.silverbp.android.training.TrainingHistory
import com.silverbp.android.training.TrainingIntent
import com.silverbp.android.training.TrainingPreview
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WeeklyOverview
import com.silverbp.android.training.WeeklyPlan
import com.silverbp.android.training.WeeklyTrainingData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeeklyTrainingViewModelTest {
    private val today = TrainingFixtures.today
    private val snapshot = TrainingAnalytics.analyze(
        TrainingHistory(), TrainingFixtures.profile, TrainingSafety.Allow, today, TrainingFixtures.zone,
    )
    private val walk = TrainingTaskDetailEntity(
        "walk", "current", "cardio", today.toString(), activityKindRaw = "walking", targetMinutes = 10,
        targetRpeMax = 3, updatedAt = 0,
    )
    private val strength = TrainingTaskDetailEntity(
        "lift", "current", "strength", today.toString(), targetSets = 4, workoutTemplateId = "routine", updatedAt = 0,
    )
    private val plan = WeeklyPlan(
        TrainingWeekEntity("current", "owner", "coach", today.toString(), "Asia/Taipei", 1,
            statusRaw = "accepted", createdAt = 0),
        listOf(walk, strength),
    )
    private val data = FakeWeeklyData()
    private val vm = WeeklyTrainingViewModel(data)

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() {
        vm.stop()
        Dispatchers.resetMain()
    }

    @Test fun coachOffersOnlyTodaysOfficialLaunchesAndReactsToRestrictions() = runTest {
        val tomorrow = strength.copy(taskId = "later", effectiveDate = today.plusDays(1).toString())
        val partial = strength.copy(taskId = "partial", statusRaw = "partial")
        val done = walk.copy(taskId = "done", statusRaw = "completed")
        val moderate = walk.copy(taskId = "moderate", intensityRaw = "moderate", targetRpeMax = 4)
        val held = walk.copy(taskId = "hold", safetyReasonRaw = "hold:Review")
        val all = listOf(walk, strength, tomorrow, partial, done, moderate, held)
        data.model = data.model.copy(active = plan.copy(tasks = all))
        fun offers() = all.filter { vm.state.value.showStart(it) }
        vm.start()
        runCurrent()
        assertEquals(listOf(walk, strength, moderate), offers())
        data.model = data.model.copy(snapshot = snapshot.copy(safety = TrainingSafety.Caution))
        vm.start()
        runCurrent()
        assertEquals(listOf(walk), offers())
        data.model = data.model.copy(snapshot = snapshot.copy(safety = TrainingSafety.MeasureFirst))
        vm.start()
        runCurrent()
        assertTrue(offers().isEmpty())
        vm.generate(false)
        runCurrent()
        assertEquals(0, data.generations)
    }

    @Test fun regenerationKeepsTheOfficialScheduleUntilTheUserConfirmsTheShownDraft() = runTest {
        data.model = data.model.copy(snapshot = snapshot.copy(report = TrainingFixtures.regular()))
        vm.start()
        runCurrent()
        vm.generate(false)
        vm.generate(false)
        runCurrent()
        assertEquals(1, data.generations)
        val draft = checkNotNull(vm.state.value.overview?.draft)
        assertEquals(plan, vm.state.value.overview?.active)
        assertFalse(vm.state.value.showStart(draft.tasks.single()))
        assertTrue(vm.state.value.showStart(strength))
        vm.accept(draft)
        runCurrent()
        assertEquals(draft.week.id, vm.state.value.overview?.active?.week?.id)
        assertTrue(vm.state.value.showStart(draft.tasks.single()))
        assertNull(vm.state.value.overview?.draft)
    }

    @Test fun missingProgressionEvidenceBlocksBothPreviewAcceptanceAndAnEarlyAcceptedIncrease() = runTest {
        data.model = data.model.copy(snapshot = snapshot.copy(report = TrainingFixtures.regular()))
        vm.start()
        runCurrent()
        vm.generate(false)
        runCurrent()
        val preview = checkNotNull(vm.state.value.overview?.draft)
        assertTrue(vm.state.value.canAccept(preview))
        data.model = data.model.copy(snapshot = snapshot)
        vm.start()
        runCurrent()
        assertFalse(vm.state.value.canAccept(preview))
        data.model = data.model.copy(active = plan.copy(cardio = preview.cardio))
        vm.start()
        runCurrent()
        assertFalse(vm.state.value.showStart(walk))
        assertTrue(vm.state.value.showStart(strength))
    }

    @Test fun lightOnlyReviewAllowsSegmentedWalkButNotStrengthOrAnIncrease() = runTest {
        val partial = walk.copy(statusRaw = "partial")
        val draft = plan.copy(week = plan.week.copy(id = "new", statusRaw = "draft"), tasks = listOf(walk))
        val next = draft.copy(cardio = LoadAdjustment(AdjustmentKind.PROGRESS, 5.0))
        data.model = data.model.copy(
            snapshot = snapshot.copy(safety = TrainingSafety.Caution, report = snapshot.report.copy(safetyHold = true)),
            active = plan.copy(tasks = listOf(partial, strength)), draft = draft, next = next,
        )
        vm.start()
        runCurrent()
        val state = vm.state.value
        assertTrue(state.showStart(partial))
        assertFalse(state.showStart(strength))
        assertTrue(state.canAccept(draft))
        assertFalse(state.canAccept(next))
    }

    @Test fun schedulePassesOnlyAnAvailableConfirmedAlternativeAndRejectsStaleWrites() = runTest {
        val moved = walk.copy(effectiveDate = today.plusDays(2).toString())
        data.model = data.model.copy(alternatives = mapOf(walk.taskId to mapOf(ScheduleAction.MOVE to moved)))
        vm.start()
        runCurrent()
        vm.revise(walk.taskId, ScheduleAction.MOVE, moved.copy(targetMinutes = 20))
        runCurrent()
        assertNull(data.edit)
        data.model = data.model.copy(alternatives = emptyMap())
        vm.revise(walk.taskId, ScheduleAction.MOVE, moved)
        runCurrent()
        assertEquals(moved, data.edit)
        assertTrue(vm.state.value.error)
        assertEquals(plan, vm.state.value.overview?.active)
    }

    @Test fun adjustmentsOnlyPublishTheSpecificPreviewTheUserConfirmed() = runTest {
        vm.start()
        runCurrent()
        vm.preview(null, data.model)
        runCurrent()
        assertTrue(vm.state.value.noMatch)
        val intent = TrainingIntent(maxSessionMinutes = 10)
        vm.preview(intent, data.model)
        runCurrent()
        val first = checkNotNull(vm.state.value.preview)
        assertFalse(vm.state.value.noMatch)
        assertEquals(plan, data.model.active)
        vm.discardPreview()
        vm.preview(intent, data.model)
        runCurrent()
        vm.applyPreview(first)
        runCurrent()
        assertNull(data.applied)
        val second = checkNotNull(vm.state.value.preview)
        vm.applyPreview(second)
        runCurrent()
        assertTrue(data.applied === second)
        assertNull(vm.state.value.preview)
    }

    @Test fun aNewSafetyHoldDropsThePreviewAndDiscardsLateModelResponses() = runTest {
        val expected = data.model
        val intent = TrainingIntent(gentle = true)
        vm.start()
        runCurrent()
        vm.preview(intent, expected)
        runCurrent()
        val preview = checkNotNull(vm.state.value.preview)
        data.model = data.model.copy(snapshot = snapshot.copy(safety = TrainingSafety.Block))
        vm.start()
        runCurrent()
        vm.applyPreview(preview)
        vm.preview(intent, expected)
        runCurrent()
        assertNull(vm.state.value.preview)
        assertNull(data.applied)
        assertFalse(vm.state.value.canGenerate)
    }

    @Test fun lateInterpretationCannotReplaceAPreviewAlreadyUnderReview() = runTest {
        vm.start()
        runCurrent()
        val request = TrainingIntent(maxSessionMinutes = 15)
        val fallback = Interpretation(RecognitionBackend.AICore, false)
        vm.preview(request, data.model, fallback)
        runCurrent()
        val first = checkNotNull(vm.state.value.preview)
        vm.preview(TrainingIntent(gentle = true), data.model, fallback.copy(verified = true))
        runCurrent()
        assertTrue(first === vm.state.value.preview)
        assertEquals(fallback, vm.state.value.interpretation)
        vm.discardPreview()
        vm.preview(request, data.model, fallback.copy(safetyOverride = TrainingSafety.Block))
        runCurrent()
        assertNull(vm.state.value.preview)
        assertTrue(vm.state.value.noMatch)
        assertEquals(TrainingSafety.Block, vm.state.value.interpretation?.safetyOverride)
    }

    @Test fun modelCanOnlyRankOfferedEditsOfTheSameRevision() = runTest {
        val moved = walk.copy(effectiveDate = today.plusDays(2).toString())
        val choice = TrainingAlternative(ScheduleAction.MOVE, walk.taskId, moved)
        val before = data.model.copy(rankedAlternatives = listOf(choice))
        data.model = before
        vm.start()
        runCurrent()
        vm.applyAlternative(choice.copy(preview = moved.copy(targetMinutes = 20)), before)
        runCurrent()
        assertNull(data.chosen)
        data.model = before.copy(active = plan.copy(week = plan.week.copy(id = "updated")))
        vm.start()
        runCurrent()
        vm.applyAlternative(choice, before)
        runCurrent()
        assertNull(data.chosen)
        vm.applyAlternative(choice, data.model)
        runCurrent()
        assertEquals(choice, data.chosen)
    }

    @Test fun reviewCanPreviewAndAcceptACutWithoutReplacingTheCurrentWeek() = runTest {
        vm.start()
        runCurrent()
        vm.generate(true, AdjustmentKind.DELOAD)
        runCurrent()
        val preview = checkNotNull(vm.state.value.overview?.next)
        assertEquals(AdjustmentKind.DELOAD, preview.cardio.kind)
        assertFalse(preview.accepted)
        vm.accept(preview)
        runCurrent()
        assertTrue(vm.state.value.overview?.next?.accepted == true)
        assertEquals(plan, vm.state.value.overview?.active)
    }

    @Test fun coachConfirmsOnlyTheDisplayedPendingLevel() = runTest {
        data.model = data.model.copy(snapshot = snapshot.copy(
            profile = snapshot.profile.copy(pendingStrengthLevel = "intermediate"),
        ))
        vm.start()
        runCurrent()
        vm.respond(false, true, "advanced")
        runCurrent()
        assertNull(data.response)
        vm.respond(false, true, "intermediate")
        runCurrent()
        assertEquals(false to "intermediate", data.response)
    }

    @Test fun safetyHoldRevokesProgressionPreviewAndLevelConfirmationAndReadFailureClearsTasks() = runTest {
        data.model = data.model.copy(snapshot = snapshot.copy(report = TrainingFixtures.regular()))
        vm.start()
        runCurrent()
        vm.generate(true)
        runCurrent()
        val next = checkNotNull(vm.state.value.overview?.next)
        data.model = data.model.copy(snapshot = snapshot.copy(
            safety = TrainingSafety.Review, profile = snapshot.profile.copy(pendingCardioLevel = "intermediate"),
        ))
        vm.start()
        runCurrent()
        assertFalse(vm.state.value.canAccept(next))
        vm.accept(next)
        vm.respond(true, true, "intermediate")
        runCurrent()
        assertFalse(data.model.next!!.accepted)
        assertNull(data.response)
        data.fail = true
        vm.start()
        runCurrent()
        assertTrue(vm.state.value.error)
        assertTrue(vm.state.value.todayTasks.isEmpty())
    }

    private inner class FakeWeeklyData : WeeklyTrainingData {
        var model = WeeklyOverview(snapshot, active = plan)
        var generations = 0
        var fail = false
        var edit: TrainingTaskDetailEntity? = null
        var applied: TrainingPreview? = null
        var chosen: TrainingAlternative? = null
        var response: Pair<Boolean, String?>? = null

        override fun changes() = flowOf(Unit)
        override suspend fun load() = model.also { check(!fail) }

        override suspend fun generate(nextWeek: Boolean, preference: AdjustmentKind?): Boolean {
            val monday = if (nextWeek) today.plusWeeks(1) else today
            val id = "draft-${++generations}"
            val draft = WeeklyPlan(
                plan.week.copy(id = id, weekStartLocalDate = monday.toString(), statusRaw = "draft", revision = 2),
                listOf(walk.copy(taskId = "new", trainingWeekId = id, effectiveDate = monday.toString())),
                cardio = preference?.let { LoadAdjustment(it) } ?: model.snapshot.report.cardio.adjustment,
            )
            model = if (nextWeek) model.copy(next = draft) else model.copy(draft = draft)
            return true
        }

        override suspend fun accept(weekId: String): Boolean {
            val draft = listOfNotNull(model.next, model.draft).single { it.week.id == weekId }
            val accepted = draft.copy(week = draft.week.copy(statusRaw = "accepted"))
            model = if (draft == model.next) model.copy(next = accepted) else model.copy(active = accepted, draft = null)
            return true
        }

        override suspend fun revise(taskId: String, action: ScheduleAction, expected: TrainingTaskDetailEntity?): Boolean {
            edit = expected
            return model.alternatives[taskId]?.get(action) == expected
        }

        override suspend fun preview(intent: TrainingIntent, expected: WeeklyOverview): TrainingPreview {
            val draft = plan.copy(week = plan.week.copy(id = "custom", statusRaw = "draft"), tasks = listOf(walk))
            return TrainingPreview(draft, intent, plan, expected)
        }

        override suspend fun applyPreview(preview: TrainingPreview): Boolean {
            applied = preview
            return true
        }

        override suspend fun applyAlternative(alternative: TrainingAlternative, expected: WeeklyOverview): Boolean {
            chosen = alternative
            return true
        }

        override suspend fun respond(cardio: Boolean, accept: Boolean, expected: String?): Boolean {
            if (accept) response = cardio to expected
            return true
        }
    }
}
