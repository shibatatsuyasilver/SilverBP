package com.silverbp.android.ui.exchange

import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.core.Member
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.exchange.CsvDuplicate
import com.silverbp.android.exchange.CsvError
import com.silverbp.android.exchange.CsvField
import com.silverbp.android.exchange.CsvMeasurement
import com.silverbp.android.exchange.CsvPreviewStaleException
import com.silverbp.android.exchange.CsvRecord
import com.silverbp.android.exchange.CsvStore
import com.silverbp.android.exchange.CsvType
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
class CsvImportViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = Member(isOwner = true)
    private val target = Member(displayName = "家人")
    private val targetId = target.id.toString()
    private val active = MutableStateFlow(listOf(owner, target) to owner.id.toString())
    private val time = Instant.parse("2026-02-01T08:00:00Z")
    private val mixed = """
        type,timestamp,sys,dia,weight,note,member_name
        bp,2026-02-01 08:00,122,78,,first,other
        bp,2026-02-01 08:00:30,122,78,,in file,other
        bp,2026-02-01 08:02,120,80,,in db,other
        bp,2026-02-01 08:03,80,120,,private,other
        weight,2026-02-01 08:04,,,70,,other
        bp,2026-02-01 08:05,130,80,,last,other
    """.trimIndent()
    private var existing = listOf(CsvRecord(targetId, time.plusSeconds(120), CsvMeasurement.Bp(120, 80)))
    private var attempts = 0
    private var failure: Exception? = null
    private val writes = mutableListOf<Triple<String, List<CsvRecord>, Set<Int>>>()
    private val store = object : CsvStore {
        override suspend fun read(memberId: String, types: Set<CsvType>, window: HealthDateWindow): List<CsvRecord> =
            existing.filter { it.memberId == memberId && it.type in types && it.timestamp in window }

        override suspend fun insert(memberId: String, records: List<CsvRecord>, acknowledged: Set<Int>) {
            attempts++
            failure?.let { throw it }
            writes.add(Triple(memberId, records, acknowledged))
        }
    }
    private lateinit var vm: CsvImportViewModel
    private val state get() = vm.state.value
    private val review get() = requireNotNull(state.review)

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = CsvImportViewModel(store, active, dispatcher, ZoneOffset.UTC)
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.previewMixedFile() {
        runCurrent()
        assertFalse(state.canPreview)
        vm.selectMember(targetId)
        vm.load { mixed.byteInputStream() }
        assertEquals(CsvTask.Read, state.task)
        runCurrent()
        assertTrue(state.canPreview)
        vm.preview()
        assertEquals(CsvTask.Preview, state.task)
        runCurrent()
        assertNull(state.task)
    }

    @Test fun previewFilteringSelectionBatchActionsAndCancellationNeverWrite() = runTest {
        previewMixedFile()
        assertEquals(6, review.preview.totalCount)
        assertEquals(1, review.preview.otherTypes)
        assertEquals(2, review.preview.newCount)
        assertEquals(2, review.preview.duplicateCount)
        assertEquals(1, state.errors.size)
        assertEquals(listOf(2, 7), review.visible.filter(review::includes).map { it.row.number })
        vm.filter(CsvFilter.Duplicates)
        assertEquals(listOf(CsvDuplicate.InFile, CsvDuplicate.Existing), review.visible.map { it.duplicate })
        vm.toggle(3)
        vm.toggle(4)
        assertEquals(4, review.selectedCount)
        vm.filter(CsvFilter.New)
        vm.toggle(2)
        assertEquals(3, review.selectedCount)
        vm.skipDuplicates()
        assertEquals(1, review.selectedCount)
        vm.selectNew()
        assertEquals(2, review.selectedCount)
        vm.filter(CsvFilter.Errors)
        assertEquals(5, review.visible.single().row.number)
        vm.toggle(5)
        assertFalse(review.includes(review.visible.single()))
        vm.editMapping()
        assertTrue(state.canPreview)
        vm.confirmImport()
        runCurrent()
        assertEquals(0, attempts)
    }

    @Test fun confirmationInsertsOnlySelectedRowsOnceAndAcknowledgesDatabaseDuplicatesBySelectionIndex() = runTest {
        previewMixedFile()
        vm.selectMember(owner.id.toString())
        vm.selectType(CsvType.Weight)
        vm.toggle(2)
        vm.toggle(3)
        vm.toggle(4)
        vm.filter(CsvFilter.Errors)
        vm.confirmImport()
        vm.confirmImport()
        assertEquals(CsvTask.Import, state.task)
        runCurrent()
        val (memberId, records, acknowledged) = writes.single()
        assertEquals(targetId, memberId)
        assertTrue(records.all { it.memberId == targetId && it.type == CsvType.Bp })
        assertEquals(listOf("in file", "in db", "last"), records.map { it.note })
        assertEquals(setOf(1), acknowledged)
        assertEquals(1, attempts)
        assertNull(state.review)
        assertTrue(state.headers.isEmpty())
        val result = requireNotNull(state.result)
        assertEquals(3, result.imported)
        assertEquals(2, result.skipped)
        assertEquals(5, result.errors.single().number)
    }

    @Test fun remappingInfersUnitsButManualOverrideSurvivesUnrelatedColumnChanges() = runTest {
        runCurrent()
        vm.load {
            ("timestamp,Weight(kg),Weight(lb),day,hour,other\n" +
                "2026-02-01 07:00,68,150,2026/02/01,08:00,test").byteInputStream()
        }
        runCurrent()
        assertFalse(state.canPreview)
        vm.selectType(CsvType.Weight)
        assertEquals(WeightUnit.Kg, state.mapping.weightUnit)
        vm.assign(CsvField.Weight, 2)
        assertEquals(WeightUnit.Lb, state.mapping.weightUnit)
        vm.setMapping(state.mapping.copy(weightUnit = WeightUnit.Kg))
        vm.assign(CsvField.Date, 3)
        assertFalse(state.canPreview)
        vm.assign(CsvField.Time, 4)
        assertTrue(state.canPreview)
        vm.assign(CsvField.Note, 4)
        assertFalse(state.canPreview)
        vm.assign(CsvField.Note, 5)
        vm.preview()
        runCurrent()
        val row = requireNotNull(review.visible.single().row.record)
        assertEquals(time, row.timestamp)
        assertEquals(CsvMeasurement.Weight(150.0), row.measurement)
        assertEquals(0, attempts)
    }

    @Test fun failedReadAndFailedCommitCanBeRetriedWithoutLosingSelection() = runTest {
        vm.load { throw IOException() }
        runCurrent()
        assertEquals(R.string.csv_read_failed, state.message)
        assertFalse(state.canPreview)
        previewMixedFile()
        vm.toggle(7)
        failure = IOException()
        vm.confirmImport()
        runCurrent()
        assertEquals(R.string.csv_insert_failed, state.message)
        assertTrue(writes.isEmpty())
        assertEquals(1, review.selectedCount)
        failure = null
        vm.confirmImport()
        runCurrent()
        assertEquals("first", writes.single().second.single().note)
        assertEquals(1, state.result?.imported)
    }

    @Test fun changedDatabaseRequiresAnotherPreviewAndRemovedTargetCannotBeReassignedSilently() = runTest {
        previewMixedFile()
        failure = CsvPreviewStaleException()
        vm.confirmImport()
        runCurrent()
        assertNull(state.review)
        assertEquals(R.string.csv_stale, state.message)
        assertTrue(state.canPreview)
        failure = null
        existing = existing + CsvRecord(targetId, time, CsvMeasurement.Bp(122, 78))
        vm.preview()
        runCurrent()
        assertEquals(1, review.selectedCount)
        assertEquals(3, review.preview.duplicateCount)
        vm.toggle(7)
        vm.confirmImport()
        runCurrent()
        assertEquals(1, attempts)
        active.value = listOf(owner) to owner.id.toString()
        runCurrent()
        assertNull(state.review)
        assertNull(state.member)
        assertFalse(state.canPreview)
        assertEquals(R.string.csv_member_unavailable, state.message)
        vm.confirmImport()
        runCurrent()
        assertTrue(writes.isEmpty())
    }

    @Test fun errorReportBeforeAndAfterConfirmationContainsOnlyRowAndLocalizedReason() = runTest {
        previewMixedFile()
        val messages = mapOf(CsvError.PressureOrder to "請確認血壓順序")
        fun save(): ByteArrayOutputStream = ByteArrayOutputStream().also { output ->
            vm.saveErrors("列", "原因", messages) { output }
        }
        val preview = save()
        assertEquals(CsvTask.Report, state.task)
        runCurrent()
        assertEquals(R.string.csv_report_saved, state.message)
        assertEquals("\uFEFF列,原因\r\n5,請確認血壓順序\r\n", preview.toString("UTF-8"))
        assertEquals(0, attempts)
        vm.confirmImport()
        runCurrent()
        val result = save()
        runCurrent()
        assertEquals(preview.toString("UTF-8"), result.toString("UTF-8"))
        assertEquals(1, attempts)
    }
}
