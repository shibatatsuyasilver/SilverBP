package com.silverbp.android.ui.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.TrainingAnalytics
import com.silverbp.android.training.TrainingData
import com.silverbp.android.training.TrainingFixtures
import com.silverbp.android.training.TrainingHistory
import com.silverbp.android.training.TrainingProfileResolver
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSnapshot
import java.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class TrainingViewModelTest {
    private val date = TrainingFixtures.today
    private val zone = TrainingFixtures.zone
    private val clock = Clock.fixed(date.atStartOfDay(zone).toInstant(), zone)
    private val source = FakeData()
    private val vm = TrainingViewModel(source, clock)

    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun tearDown() {
        vm.stop()
        Dispatchers.resetMain()
    }

    // Stop the lifecycle observer before the virtual scheduler advances to its next minute.
    private fun screenTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            vm.stop()
            runCurrent()
        }
    }

    @Test fun questionnaireConfirmsModalitiesSeparatelyAndPreservesManualOverride() = screenTest {
        vm.start()
        runCurrent()
        val answers = source.owner.answerExperience(true, 24).answerExperience(false, 1)
        val manual = TrainingProfileResolver.adjust(answers, true, ExperienceLevel.Intermediate, clock.millis())
        var done = false
        vm.saveProfile(manual.answerExperience(true, 12).copy(breakDays = 56, gentleMode = true)) { done = true }
        runCurrent()
        assertTrue(done)
        assertEquals("intermediate", source.owner.cardioLevel)
        assertEquals("advanced", source.owner.cardioSelfLevel)
        assertEquals("beginner", source.owner.strengthLevel)
        assertTrue(source.owner.gentleMode)
        assertEquals(1, source.owner.assessmentVersion)
        assertEquals(clock.millis(), source.owner.breakReportedAt)
        assertEquals(AdjustmentKind.RESTART, vm.snapshot.value?.report?.cardio?.adjustment?.kind)
    }

    @Test fun pendingChangeRequiresConfirmationAndStaleBannerCannotOverrideNewRestriction() = screenTest {
        source.owner = TrainingFixtures.profile.copy(pendingCardioLevel = "intermediate")
        vm.start()
        runCurrent()
        assertEquals("beginner", vm.snapshot.value?.profile?.cardioLevel)
        source.safety = TrainingSafety.Block
        vm.respond(cardio = true, accept = true)
        runCurrent()
        assertEquals("beginner", source.owner.cardioLevel)
        assertTrue(vm.snapshot.value!!.report.safetyHold)
        source.safety = TrainingSafety.Allow
        vm.respond(cardio = true, accept = true)
        runCurrent()
        assertEquals("intermediate", source.owner.cardioLevel)
        assertNull(source.owner.pendingCardioLevel)
    }

    @Test fun optionalFeedbackCanBeSkippedEditedAndDeletedAndUpdatesLoad() = screenTest {
        val session = source.walk.id.toString()
        val draft = FeedbackDraft("cardio", persist = source::saveFeedback)
        draft.saveFor(session)
        assertNull(source.answer)
        draft.value.value = draft.value.value.copy(sessionRpe = 4)
        draft.saveFor(session)
        assertEquals("cardio:$session", source.answer?.id)
        vm.start()
        runCurrent()
        fun load() = vm.snapshot.value!!.report.weeks.last().loadAu
        assertEquals(120.0, load())
        vm.feedback(source.answer!!.copy(sessionRpe = null, fatigueLevel = 6), false) {}
        runCurrent()
        assertNull(load())
        assertTrue(vm.snapshot.value!!.report.recoveryFlag)
        vm.feedback(source.answer!!, true) {}
        runCurrent()
        assertNull(source.answer)
        assertFalse(vm.snapshot.value!!.report.recoveryFlag)
    }

    @Test fun failedReadRevokesVisibleReportAndSuccessfulRetryRestoresIt() = screenTest {
        vm.start()
        runCurrent()
        source.fail = true
        vm.start()
        runCurrent()
        assertTrue(vm.error.value)
        assertNull(vm.snapshot.value)
        source.fail = false
        vm.retry()
        runCurrent()
        val checkin = TrainingCheckinEntity("owner", date.toString(), zone.id, "pain")
        vm.checkin(checkin) {}
        runCurrent()
        assertEquals(checkin, vm.snapshot.value?.checkin)
        assertTrue(vm.snapshot.value!!.report.safetyHold)
    }

    private inner class FakeData : TrainingData {
        var owner = TrainingProfileEntity("owner")
        val walk = TrainingFixtures.cardio(date)
        var answer: TrainingFeedbackEntity? = null
        var recovery: TrainingCheckinEntity? = null
        var safety = TrainingSafety.Allow
        var fail = false

        override fun changes() = flowOf(Unit)
        override suspend fun load(): TrainingSnapshot {
            check(!fail)
            return TrainingAnalytics.analyze(
                TrainingHistory(cardio = listOf(walk), feedback = listOfNotNull(answer), checkins = listOfNotNull(recovery)),
                owner, safety, date, zone,
            )
        }
        override suspend fun saveProfile(profile: TrainingProfileEntity) { owner = profile }
        override suspend fun saveFeedback(feedback: TrainingFeedbackEntity) { answer = feedback }
        override suspend fun deleteFeedback(type: String, id: String) {
            if (answer?.sessionType == type && answer?.sessionId == id) answer = null
        }
        override suspend fun saveCheckin(checkin: TrainingCheckinEntity) { recovery = checkin }
    }
}
