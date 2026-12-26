package com.silverbp.android.ui.care

import androidx.lifecycle.viewModelScope
import com.silverbp.android.care.CareDashboardSelection
import com.silverbp.android.care.CareDashboardState
import com.silverbp.android.care.DashboardFixture
import com.silverbp.android.sync.care.CareDataType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CareDashboardViewModelTest {
    private lateinit var vm: CareDashboardViewModel
    private lateinit var fixture: DashboardFixture

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun TestScope.start(grantId: String? = null) = run {
        fixture = DashboardFixture { testScheduler.currentTime }
        fixture.put("a", 1_250)
        fixture.put("b", 10 * 86_400_000L)
        vm = CareDashboardViewModel(grantId, fixture.repository, StandardTestDispatcher(testScheduler))
        vm.state.launchIn(backgroundScope).also { runCurrent() }
    }

    private fun TestScope.ready(): CareDashboardState.Ready {
        runCurrent()
        return vm.state.value as CareDashboardState.Ready
    }

    @Test fun filterAndMemberChangesResetThePageAndPreserveTheOverviewChoice() = runTest {
        start()
        assertEquals(2, ready().members.size)
        vm.showAttentionOnly(true)
        assertEquals("a", ready().visibleMembers.single().grant.id)
        vm.selectMember("a")
        assertEquals(42, ready().page!!.totalCount)
        vm.selectPage(2)
        assertEquals(2, ready().page!!.records.size)
        vm.selectPage(3)
        vm.selectType(CareDataType.Diet)
        assertEquals(2, ready().selection.pageIndex)
        assertNull(ready().selection.type)
        vm.selectType(CareDataType.Weight)
        assertEquals(CareDashboardSelection("a", CareDataType.Weight, attentionOnly = true), ready().selection)
        assertTrue(ready().page!!.records.all { it.type == CareDataType.Weight })
        vm.selectPage(1)
        assertEquals(1, ready().page!!.records.size)
        vm.selectType(null)
        assertEquals(0, ready().selection.pageIndex)
        vm.selectMember(null)
        assertEquals(CareDashboardSelection(attentionOnly = true), ready().selection)
        assertNull(ready().page)
        vm.showAttentionOnly(false)
        vm.selectMember("b")
        assertTrue(ready().page!!.records.all { it.memberId == "member-b" })
    }

    @Test fun expiryClearsDeepLinkedMemberAndCannotReopenItFromStaleActions() = runTest {
        start("a")
        vm.selectType(CareDataType.BloodPressure)
        assertEquals(CareDataType.BloodPressure, ready().selection.type)
        vm.selectPage(1)
        assertEquals(1, ready().page!!.pageIndex)
        advanceTimeBy(1_250)
        assertEquals(CareDashboardSelection(accessLost = true), ready().selection)
        assertNull(ready().page)
        assertEquals("b", ready().members.single().grant.id)
        vm.selectPage(0)
        vm.selectMember("a")
        assertNull(ready().selected)
        assertNull(ready().page)
    }

    @Test fun revocationResetsSelectionAndShowsOnlyOtherMembersImmediately() = runTest {
        start("b")
        vm.selectPage(1)
        assertEquals(1, ready().selection.pageIndex)
        fixture.grants.revoke("b")
        assertEquals(CareDashboardSelection(accessLost = true), ready().selection)
        assertEquals("a", ready().members.single().grant.id)
        assertNull(ready().page)
        assertEquals(0L, testScheduler.currentTime)
        vm.selectMember("a")
        assertEquals(CareDashboardSelection("a"), ready().selection)
    }

    @Test fun offscreenRevocationCannotReplayRecordsWhenResubscribing() = runTest {
        val subscription = start("a")
        assertEquals(20, ready().page!!.records.size)
        subscription.cancel()
        runCurrent()
        assertEquals(CareDashboardState.Loading, vm.state.value)
        fixture.grants.revoke("a")
        val seen = mutableListOf<CareDashboardState>()
        vm.state.onEach { seen += it }.launchIn(backgroundScope)
        assertNull(ready().page)
        assertTrue(seen.filterIsInstance<CareDashboardState.Ready>().all { state ->
            state.members.none { it.grant.id == "a" } && state.page == null
        })
    }

    @Test fun clampedPageRemainsResetEvenIfTheSnapshotGrowsAgain() = runTest {
        start("a")
        vm.selectPage(2)
        assertEquals(2, ready().page!!.pageIndex)
        fixture.put("a", 1_250, count = 2)
        assertEquals(0, ready().page!!.pageIndex)
        fixture.put("a", 1_250, count = 62)
        assertEquals(0, ready().selection.pageIndex)
        assertEquals(62, ready().page!!.totalCount)
    }

    @Test fun aFailedReadClearsTheLastPageAndRetryChecksConsentAgain() = runTest {
        start("a")
        assertEquals(42, ready().page!!.totalCount)
        fixture.beforeRead = { error("Read failed") }
        fixture.put("a", 1_250, count = 10)
        runCurrent()
        assertEquals(CareDashboardState.Error, vm.state.value)
        fixture.beforeRead = {}
        fixture.grants.revoke("a")
        vm.retry()
        assertNull(ready().page)
        assertEquals("b", ready().members.single().grant.id)
    }
}
