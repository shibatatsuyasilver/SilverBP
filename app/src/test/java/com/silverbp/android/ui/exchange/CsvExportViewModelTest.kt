package com.silverbp.android.ui.exchange

import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.Member
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.exchange.CsvMeasurement
import com.silverbp.android.exchange.CsvOptionalColumn
import com.silverbp.android.exchange.CsvRecord
import com.silverbp.android.exchange.CsvStore
import com.silverbp.android.exchange.CsvType
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
class CsvExportViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = Clock.fixed(Instant.parse("2026-03-10T16:30:00Z"), ZoneId.of("Asia/Taipei"))
    private val owner = Member(isOwner = true)
    private val other = Member(displayName = "家人")
    private val active = MutableStateFlow(listOf(owner, other) to owner.id.toString())
    private val requests = mutableListOf<Triple<String, Set<CsvType>, HealthDateWindow>>()
    private var cancelRead = false
    private val store = object : CsvStore {
        override suspend fun read(memberId: String, types: Set<CsvType>, window: HealthDateWindow): List<CsvRecord> {
            requests += Triple(memberId, types, window)
            if (cancelRead) throw CancellationException()
            return listOf(CsvRecord(other.id.toString(), clock.instant(), CsvMeasurement.Weight(70.0), "註記"))
        }

        override suspend fun insert(memberId: String, records: List<CsvRecord>, acknowledged: Set<Int>) {
            error("Export is read-only")
        }
    }
    private lateinit var vm: CsvExportViewModel
    private val state get() = vm.state.value

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = CsvExportViewModel(store, active, clock, dispatcher)
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun requiresAnActiveMemberAndTypeAndKeepsPrivateFieldsOptIn() = runTest {
        active.value = emptyList<Member>() to ""
        runCurrent()
        assertFalse(vm.chooseDestination())
        active.value = listOf(owner, other) to owner.id.toString()
        runCurrent()
        assertEquals(owner.id.toString(), state.memberId)
        assertTrue(state.canSave)
        assertFalse(CsvOptionalColumn.Note in state.columns)
        assertFalse(CsvOptionalColumn.MemberName in state.columns)
        vm.toggleType(CsvType.Bp)
        assertFalse(vm.chooseDestination())
        vm.toggleType(CsvType.Weight)
        vm.toggleColumn(CsvOptionalColumn.Note)
        vm.toggleColumn(CsvOptionalColumn.MemberName)
        vm.selectMember(other.id.toString())
        assertFalse(CsvOptionalColumn.Note in state.columns)
        assertFalse(CsvOptionalColumn.MemberName in state.columns)
        assertTrue(vm.chooseDestination())
        vm.cancelPicker()
        vm.save { error("Unexpected save after cancellation") }
        runCurrent()
        assertEquals(ExportStatus.Idle, state.status)
        assertTrue(requests.isEmpty())
    }

    @Test fun freezeSelectionUntilSaveAndIgnoreDoubleTaps() = runTest {
        runCurrent()
        val day = LocalDate.now(clock)
        val range = HealthDateRange.Custom(day, day)
        vm.selectMember(other.id.toString())
        vm.toggleType(CsvType.Weight)
        vm.toggleColumn(CsvOptionalColumn.Note)
        vm.selectRange(range)
        assertTrue(vm.chooseDestination())
        assertFalse(vm.chooseDestination())
        assertFalse(state.canSave)
        vm.selectMember(owner.id.toString())
        vm.selectRange(HealthDateRange.All)
        vm.toggleColumn(CsvOptionalColumn.MemberName)
        assertEquals(other.id.toString(), state.memberId)
        val output = ByteArrayOutputStream()
        vm.save { output }
        vm.save { error("Duplicate write") }
        assertEquals(ExportStatus.Writing, state.status)
        runCurrent()
        val types = setOf(CsvType.Bp, CsvType.Weight)
        assertEquals(Triple(other.id.toString(), types, range.window(day, clock.zone)), requests.single())
        assertEquals(ExportStatus.Saved(1), state.status)
        val text = output.toByteArray().toString(Charsets.UTF_8)
        assertTrue(text.contains("註記"))
        assertFalse(text.contains(other.displayName))
        vm.toggleType(CsvType.Glucose)
        assertEquals(ExportStatus.Idle, state.status)
    }

    @Test fun memberRemovedWhilePickerIsOpenPreventsWrongMemberExport() = runTest {
        runCurrent()
        assertTrue(vm.chooseDestination())
        active.value = listOf(other) to other.id.toString()
        runCurrent()
        vm.save { error("Unexpected export") }
        runCurrent()
        assertTrue(requests.isEmpty())
        assertEquals(ExportStatus.Failed, state.status)
        assertFalse(state.canSave)
        vm.selectMember(other.id.toString())
        assertTrue(state.canSave)
    }

    @Test fun failureSupportsRetryAndEmptyExportReportsZero() = runTest {
        runCurrent()
        assertTrue(vm.chooseDestination())
        vm.save { throw IOException() }
        runCurrent()
        assertEquals(ExportStatus.Failed, state.status)
        assertTrue(state.canSave)
        assertTrue(vm.chooseDestination())
        vm.save { ByteArrayOutputStream() }
        runCurrent()
        assertEquals(ExportStatus.Saved(0), state.status)
    }

    @Test fun cancelledReadReleasesTheScreenAndDoesNotOpenTheDocument() = runTest {
        runCurrent()
        cancelRead = true
        assertTrue(vm.chooseDestination())
        var opened = false
        vm.save {
            opened = true
            ByteArrayOutputStream()
        }
        runCurrent()
        assertFalse(opened)
        assertFalse(state.busy)
        assertEquals(ExportStatus.Failed, state.status)
        cancelRead = false
        assertTrue(vm.chooseDestination())
        vm.save { ByteArrayOutputStream() }
        runCurrent()
        assertEquals(ExportStatus.Saved(0), state.status)
    }
}
