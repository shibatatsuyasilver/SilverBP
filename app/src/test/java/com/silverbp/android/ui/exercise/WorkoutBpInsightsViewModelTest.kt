package com.silverbp.android.ui.exercise

import androidx.lifecycle.viewModelScope
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.exercise.ActivityKind
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkoutBpInsightsViewModelTest {
    private lateinit var vm: WorkoutBpInsightsViewModel
    private val zone = ZoneId.of("America/Los_Angeles")
    private val day = MutableStateFlow(LocalDate.of(2026, 3, 13))
    private val boundary = day.value.minusDays(6).atStartOfDay(zone).toInstant()
    private val walk = WorkoutBpSession("walk", "cardio", ActivityKind.Walking, boundary, boundary.plusSeconds(900))
    private val strength = WorkoutBpSession(
        "gym", "strength", null, boundary.minusSeconds(3600), boundary.minusSeconds(1800),
    )
    private val pre = BpReading(systolic = 123, diastolic = 76, memberId = "self", timestamp = boundary.minusSeconds(60))
    private val post = pre.copy(id = java.util.UUID.randomUUID(), systolic = 120, timestamp = walk.endedAt)
    private val before = BpWorkoutAssociationEntity("a", pre.id.toString(), walk.id, "cardio", "pre", 1)
    private val after = BpWorkoutAssociationEntity("b", post.id.toString(), walk.id, "cardio", "post", 2)

    private fun engine(vararg links: BpWorkoutAssociationEntity) =
        WorkoutBpComparisonEngine("self", listOf(pre, post), links.toList())

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.start(engines: Flow<WorkoutBpComparisonEngine>) {
        vm = WorkoutBpInsightsViewModel(
            workouts = flowOf(listOf(strength, walk)),
            engines = engines,
            days = day,
            zone = { zone },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        vm.state.launchIn(backgroundScope)
        runCurrent()
    }

    private fun TestScope.report() = run {
        runCurrent()
        (vm.state.value as WorkoutBpInsightsState.Ready).insights
    }

    @Test fun rollingWindowUsesLocalWorkoutDateEvenWhenPreReadingIsOnPreviousDay() = runTest {
        start(flowOf(engine(before, after)))
        assertEquals(2, report().totals.totalCount)
        vm.setRange(ExerciseRange.Last7)
        assertEquals(walk, report().comparisons.single().workout)
        assertEquals(1, report().totals.pairedCount)
        day.value = day.value.plusDays(1)
        assertTrue(report().comparisons.isEmpty())
        vm.setKind("strength")
        vm.setRange(ExerciseRange.All)
        assertEquals(strength, report().comparisons.single().workout)
        vm.setKind(ActivityKind.Walking.raw)
        assertEquals(walk, report().comparisons.single().workout)
    }

    @Test fun associationChangesRefreshTheListCountsAndTrendTogether() = runTest {
        val snapshots = MutableStateFlow(engine(before))
        start(snapshots)
        vm.setKind(ActivityKind.Walking.raw)
        assertEquals(1, report().totals.preOnlyCount)
        assertTrue(report().trend.isEmpty())
        snapshots.value = engine(before, after)
        assertEquals(-3, report().trend.single().deltaSystolic)
        assertEquals(1, report().totals.pairedCount)
        snapshots.value = engine(after)
        assertEquals(1, report().totals.postOnlyCount)
        assertTrue(report().trend.isEmpty())
    }

    @Test fun failedReadCanBeRetried() = runTest {
        var attempts = 0
        start(flow {
            if (++attempts == 1) error("unavailable")
            emit(engine())
        })
        assertEquals(WorkoutBpInsightsState.Error, vm.state.value)
        vm.retry()
        assertEquals(2, report().totals.unpairedCount)
    }
}
