package com.silverbp.android.core.measurement

import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.Posture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BpSessionRepositoryTest {
    private val first = BpReading(
        memberId = "owner", timestamp = Instant.EPOCH, systolic = 140, diastolic = 82,
        arm = Arm.Right, posture = Posture.Supine, beforeMedication = false,
        measurementSessionId = "session", measurementSequence = 1,
        sessionTargetCount = 3, sessionIntervalSeconds = 120,
    )
    private val second = first.copy(
        id = UUID.randomUUID(), timestamp = Instant.EPOCH.plusSeconds(120),
        systolic = 130, diastolic = 80, measurementSequence = 2,
    )
    private val rows = MutableStateFlow(listOf(first, second))
    private var endWrites = 0
    private val repository = BpSessionRepository(
        rows = { member, id -> rows.map { list -> list.filter { it.memberId == member && it.measurementSessionId == id } } },
        openRows = { member -> rows.map { list -> list.filter { it.memberId == member } } },
        endSession = { member, id ->
            assertEquals("owner", member)
            assertEquals("session", id)
            endWrites++
            rows.value = rows.value.map { it.copy(sessionEndedAt = Instant.EPOCH.plusSeconds(160)) }
        },
    )

    @Test fun resumeDerivesNextSequenceAndConditionsFromSurvivingRows() = runTest {
        rows.value = listOf(second)
        val group = requireNotNull(repository.observeOpen("owner").first())
        assertEquals(1, group.readings.size)
        assertEquals(BpSessionStep("session", "owner", 3, 3, 120, Arm.Right, Posture.Supine, false), group.nextStep())
        assertNull(repository.observeOpen("other").first())
        assertNull(repository.observe("owner", "other").first())
    }

    @Test fun earlyFinishRetainsReadingsAndCannotBeRequestedForAnotherMember() = runTest {
        val open = requireNotNull(repository.observeOpen("owner").first())
        assertTrue(runCatching { repository.finishEarly("other", open) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, endWrites)
        repository.finishEarly("owner", open)
        assertNull(repository.observeOpen("owner").first())
        val ended = requireNotNull(repository.observe("owner", "session").first())
        assertEquals(listOf(first.id, second.id), ended.readings.map { it.id })
        assertTrue(ended.isEnded)
        assertFalse(ended.isComplete)
        assertNull(ended.nextStep())
        repository.finishEarly("owner", ended)
        assertEquals(1, endWrites)
    }

    @Test fun liveSummaryRecomputesAfterEditDeleteAndUndoWithoutReopening() = runTest {
        val third = second.copy(id = UUID.randomUUID(), measurementSequence = 3, systolic = 120)
        rows.value = listOf(first, second, third).map { it.copy(sessionEndedAt = Instant.EPOCH.plusSeconds(300)) }
        val events = mutableListOf<BpMeasurementSession?>()
        val observer = launch { repository.observe("owner", "session").take(5).toList(events) }
        runCurrent()
        val edited = rows.value.map { if (it.id == first.id) it.copy(systolic = 125) else it }
        rows.value = edited
        runCurrent()
        rows.value = edited.dropLast(1)
        runCurrent()
        rows.value = edited
        runCurrent()
        rows.value = emptyList()
        observer.join()
        assertEquals(listOf(130, 125, 128, 125, null), events.map { it?.averageSystolic })
        assertEquals(listOf(true, true, false, true, null), events.map { it?.isComplete })
        assertTrue(events.filterNotNull().all { it.isEnded && it.nextStep() == null })
    }

    @Test fun partialEndMarkerFromSyncPreventsResume() = runTest {
        rows.value = listOf(first.copy(sessionEndedAt = Instant.EPOCH.plusSeconds(160)), second)
        assertNull(repository.observeOpen("owner").first())
        assertTrue(requireNotNull(repository.observe("owner", "session").first()).isEnded)
    }
}
