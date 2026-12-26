package com.silverbp.android.ui.measurement

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.Member
import com.silverbp.android.core.Posture
import com.silverbp.android.core.measurement.BpSessionRepository
import com.silverbp.android.ui.nav.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class BpSessionViewModelTest {
    private val owner = Member(isOwner = true)
    private val memberId = owner.id.toString()
    private val selected = MutableStateFlow(memberId)
    private val start = Instant.parse("2026-01-01T23:59:30Z")
    private val first = BpReading(
        memberId = memberId, systolic = 132, diastolic = 81, timestamp = start,
        arm = Arm.Right, posture = Posture.Standing, beforeMedication = false,
        measurementSessionId = UUID.randomUUID().toString(), measurementSequence = 1,
        sessionTargetCount = 2, sessionIntervalSeconds = 60,
    )
    private val rows = MutableStateFlow(emptyList<BpReading>())
    private var finishCount = 0
    private var failEnd = false
    private var clockReads = 0
    private var offsetSeconds = 0L
    private val repo = BpSessionRepository(
        rows = { member, id -> rows.map { list -> list.filter { it.memberId == member && it.measurementSessionId == id } } },
        openRows = { rows },
        endSession = { _, _ ->
            finishCount++
            if (failEnd) error("Unavailable")
            rows.value = rows.value.map { it.copy(sessionEndedAt = start.plusSeconds(20)) }
        },
    )
    private lateinit var vm: BpSessionViewModel
    private fun handle() = SavedStateHandle(mapOf(Routes.ARG_BP_SESSION_MEMBER to memberId))

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.open(saved: SavedStateHandle = handle()): Job {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        vm = BpSessionViewModel(saved, repo, selected, flowOf(listOf(owner))) {
            clockReads++
            start.plusMillis(testScheduler.currentTime).plusSeconds(offsetSeconds)
        }
        val job = vm.state.launchIn(backgroundScope)
        runCurrent()
        return job
    }

    private fun progress() = vm.state.value as BpSessionState.Progress

    @Test fun preSaveSettingsAndInFlightStepSurviveRecreation() = runTest {
        val saved = handle()
        open(saved)
        assertEquals(BpSessionSettings(), (vm.state.value as BpSessionState.Setup).settings)
        val settings = BpSessionSettings(3, 120, Arm.Right, Posture.Supine, false)
        vm.configure(settings)
        runCurrent()
        assertTrue(vm.prepareReading())
        val step = requireNotNull(vm.pendingStep)
        assertEquals(1, step.sequence)
        assertEquals(memberId, step.memberId)
        val copy = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        open(copy)
        assertEquals(settings, (vm.state.value as BpSessionState.Setup).settings)
        assertEquals(step, vm.pendingStep)
    }

    @Test fun databaseRecoveryAcrossMidnightAndNoTicksOffScreen() = runTest {
        rows.value = listOf(first)
        val subscription = open()
        assertEquals(60, progress().remainingSeconds)
        assertFalse(vm.prepareReading())
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(48, progress().remainingSeconds)
        subscription.cancel()
        runCurrent()
        val readsBeforeBackground = clockReads
        advanceTimeBy(35_000)
        runCurrent()
        assertEquals(readsBeforeBackground, clockReads)
        vm.state.launchIn(backgroundScope)
        runCurrent()
        assertEquals(13, progress().remainingSeconds)
        advanceTimeBy(13_000)
        runCurrent()
        assertTrue(vm.prepareReading())
        val next = requireNotNull(vm.pendingStep)
        assertEquals(2, next.sequence)
        assertEquals(first.measurementSessionId, next.sessionId)
        assertEquals(first.arm, next.arm)
        assertEquals(first.posture, next.posture)
        assertFalse(next.beforeMedication)
    }

    @Test fun highValueBlocksCountdownUntilAcknowledgedEvenWhenIntervalHasElapsed() = runTest {
        rows.value = listOf(first.copy(systolic = 180))
        offsetSeconds = 100
        open()
        assertTrue(vm.state.value is BpSessionState.Crisis)
        assertFalse(vm.prepareReading())
        vm.finishEarly()
        advanceTimeBy(10_000)
        assertEquals(0, finishCount)
        assertEquals(0, clockReads)
        vm.acknowledge(1)
        runCurrent()
        assertEquals(60, progress().remainingSeconds)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(59, progress().remainingSeconds)
    }

    @Test fun acknowledgedFinalReadingShowsSummaryAndKeepsTheBoundStepStable() = runTest {
        rows.value = listOf(first)
        offsetSeconds = 60
        val subscription = open()
        assertTrue(vm.prepareReading())
        val step = vm.pendingStep
        subscription.cancel()
        runCurrent()
        val second = first.copy(id = UUID.randomUUID(), measurementSequence = 2, diastolic = 120,
            timestamp = start.plusSeconds(60))
        rows.value = listOf(first, second).map { it.copy(sessionEndedAt = second.timestamp) }
        assertEquals(step, vm.pendingStep)
        vm.acknowledge(2)
        vm.state.launchIn(backgroundScope)
        runCurrent()
        val summary = vm.state.value as BpSessionState.Summary
        assertTrue(summary.session.isComplete)
        assertEquals(2, summary.session.readings.size)
        assertFalse(vm.prepareReading())
    }

    @Test fun memberChangePreventsContinuationAndEnding() = runTest {
        rows.value = listOf(first)
        offsetSeconds = 70
        open()
        selected.value = UUID.randomUUID().toString()
        runCurrent()
        assertEquals(BpSessionState.MemberChanged(owner), vm.state.value)
        assertFalse(vm.prepareReading())
        vm.finishEarly()
        runCurrent()
        assertEquals(0, finishCount)
        selected.value = memberId
        runCurrent()
        assertTrue(vm.prepareReading())
    }

    @Test fun deletingTheLastRowDoesNotRestartTheOldSessionAndUndoRestoresIt() = runTest {
        rows.value = listOf(first)
        open()
        vm.finishEarly()
        runCurrent()
        val ended = rows.value
        rows.value = emptyList()
        runCurrent()
        assertEquals(BpSessionState.Removed, vm.state.value)
        assertFalse(vm.prepareReading())
        rows.value = ended
        runCurrent()
        val restored = vm.state.value as BpSessionState.Summary
        assertEquals(first.id, restored.session.readings.single().id)
        assertFalse(restored.session.isComplete)
    }

    @Test fun processRecreationAfterFinalCommitRecoversSummaryEvenWithoutOpenRows() = runTest {
        val saved = handle()
        rows.value = listOf(first)
        offsetSeconds = 60
        val observer = open(saved)
        assertTrue(vm.prepareReading())
        val pending = requireNotNull(vm.pendingStep)
        observer.cancel()
        runCurrent()
        val second = first.copy(
            id = UUID.randomUUID(), timestamp = start.plusSeconds(60),
            systolic = 126, diastolic = 77, measurementSequence = 2,
        )
        rows.value = listOf(first, second).map { it.copy(sessionEndedAt = second.timestamp) }
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        open(restored)
        assertEquals(pending, vm.pendingStep)
        val result = vm.state.value as BpSessionState.Summary
        assertEquals(129, result.session.averageSystolic)
        assertEquals(79, result.session.averageDiastolic)
        assertTrue(result.session.isComplete)
    }

    @Test fun finishCanBeRetriedAndDoubleTapKeepsOneOriginalRow() = runTest {
        rows.value = listOf(first)
        open()
        failEnd = true
        vm.finishEarly()
        runCurrent()
        assertEquals(FinishStatus.Failed, vm.finish.value)
        assertEquals(60, progress().remainingSeconds)
        failEnd = false
        vm.finishEarly()
        vm.finishEarly()
        runCurrent()
        assertEquals(2, finishCount)
        val summary = vm.state.value as BpSessionState.Summary
        assertFalse(summary.session.isComplete)
        assertTrue(summary.session.isEnded)
        assertEquals(first.id, summary.session.readings.single().id)
    }
}
