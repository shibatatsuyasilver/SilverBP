package com.silverbp.android.ui.exchange

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.core.Member
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exchange.CsvDuplicate
import com.silverbp.android.exchange.CsvError
import com.silverbp.android.exchange.CsvField
import com.silverbp.android.exchange.CsvFileTooLargeException
import com.silverbp.android.exchange.CsvMapping
import com.silverbp.android.exchange.CsvPreviewStaleException
import com.silverbp.android.exchange.CsvRecord
import com.silverbp.android.exchange.CsvRow
import com.silverbp.android.exchange.CsvStore
import com.silverbp.android.exchange.CsvTable
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.exchange.HealthCsvImporter
import com.silverbp.android.exchange.ImportDuplicateDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId

enum class CsvFilter { All, New, Duplicates, Errors }
enum class CsvTask { Read, Preview, Import, Report }

data class CsvPreviewRow(val row: CsvRow, val duplicate: CsvDuplicate?) {
    val status = when {
        row.error != null -> CsvFilter.Errors
        duplicate != null -> CsvFilter.Duplicates
        else -> CsvFilter.New
    }
}

/** Index once off the main thread. Changing filters or selections never reparses the file. */
class CsvPreview(val rows: List<CsvPreviewRow>, val otherTypes: Int) {
    val totalCount = rows.size + otherTypes
    private val groups = rows.groupBy { it.status }
    val byNumber = rows.associateBy { it.row.number }
    fun filtered(filter: CsvFilter) = if (filter == CsvFilter.All) rows else groups[filter].orEmpty()
    val errors = filtered(CsvFilter.Errors).map { it.row }
    val newCount = filtered(CsvFilter.New).size
    val duplicateCount = filtered(CsvFilter.Duplicates).size
}

data class CsvReview(
    val preview: CsvPreview,
    val filter: CsvFilter = CsvFilter.All,
    val skippedNew: Set<Int> = emptySet(),
    val selectedDuplicates: Set<Int> = emptySet(),
) {
    val selectedCount get() = preview.newCount - skippedNew.size + selectedDuplicates.size
    val visible get() = preview.filtered(filter)

    fun includes(item: CsvPreviewRow) = when (item.status) {
        CsvFilter.New -> item.row.number !in skippedNew
        CsvFilter.Duplicates -> item.row.number in selectedDuplicates
        else -> false
    }
}

data class CsvImportResult(val imported: Int, val skipped: Int, val errors: List<CsvRow>)

data class CsvImportState(
    val members: List<Member> = emptyList(),
    val memberId: String? = null,
    val headers: List<String> = emptyList(),
    val mapping: CsvMapping = CsvMapping(CsvType.Bp),
    val review: CsvReview? = null,
    val result: CsvImportResult? = null,
    val task: CsvTask? = null,
    @param:StringRes val message: Int? = null,
) {
    val member get() = members.find { it.id.toString() == memberId }
    val editing get() = task == null && review == null && result == null
    val canPreview get() = editing && member != null && headers.isNotEmpty() && mapping.complete
    val errors get() = review?.preview?.errors ?: result?.errors.orEmpty()
}

class CsvImportViewModel(
    private val store: CsvStore = ServiceLocator.csvStore,
    members: Flow<Pair<List<Member>, String>> = csvMembers(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    private val mutable = MutableStateFlow(CsvImportState())
    val state = mutable.asStateFlow()
    private val current get() = state.value
    // Kept only on this navigation entry. No CSV content in saved state or cache.
    private var table: CsvTable? = null

    init {
        viewModelScope.launch {
            members.catch { emit(emptyList<Member>() to "") }.collect { (active, defaultId) ->
                if (current.result != null) return@collect
                // Never silently reassign a file or pending preview to a different member.
                val id = current.memberId ?: defaultId.takeIf { it.isNotEmpty() }
                val missing = active.none { it.id.toString() == id }
                mutable.value = current.copy(
                    members = active,
                    memberId = id,
                    review = if (missing) null else current.review,
                    message = when {
                        missing -> R.string.csv_member_unavailable
                        current.message == R.string.csv_member_unavailable -> null
                        else -> current.message
                    },
                )
            }
        }
    }

    fun pickerUnavailable() {
        mutable.value = current.copy(message = R.string.csv_picker_failed)
    }

    fun selectMember(id: String) {
        if (current.editing && current.members.any { it.id.toString() == id }) {
            mutable.value = current.copy(memberId = id, message = null)
        }
    }

    fun selectType(type: CsvType) {
        if (!current.editing || current.mapping.type == type) return
        mutable.value = current.copy(mapping = HealthCsvImporter.autoMap(current.headers, type), message = null)
    }

    fun setMapping(mapping: CsvMapping) {
        if (!current.editing || mapping.type != current.mapping.type) return
        if (mapping.columns.values.any { it !in current.headers.indices }) return
        mutable.value = current.copy(mapping = mapping, message = null)
    }

    fun assign(field: CsvField, column: Int?) {
        val columns = current.mapping.columns.toMutableMap()
        if (column == null) {
            columns.remove(field)
        } else {
            if (field == CsvField.DateTime) {
                columns.remove(CsvField.Date)
                columns.remove(CsvField.Time)
            } else if (field == CsvField.Date || field == CsvField.Time) {
                columns.remove(CsvField.DateTime)
            }
            columns[field] = column
        }
        val updated = current.mapping.copy(columns = columns)
        if (field == CsvField.Weight || field == CsvField.Glucose) {
            setMapping(HealthCsvImporter.withHeaderUnits(updated, current.headers))
        } else {
            setMapping(updated)
        }
    }

    fun load(open: () -> InputStream) {
        if (!current.editing) return
        val type = current.mapping.type
        table = null
        mutable.value = current.copy(headers = emptyList(), mapping = CsvMapping(type))
        runTask(CsvTask.Read, R.string.csv_read_failed) {
            val file = withContext(dispatcher) { open().use(HealthCsvImporter::read) }
            table = file
            mutable.value = current.copy(
                headers = file.headers,
                mapping = HealthCsvImporter.autoMap(file.headers, type),
            )
        }
    }

    fun preview() {
        if (!current.canPreview) return
        val file = table ?: return
        val memberId = current.memberId ?: return
        val mapping = current.mapping
        runTask(CsvTask.Preview, R.string.csv_preview_failed) {
            val preview = withContext(dispatcher) {
                val parsed = HealthCsvImporter.parse(file, mapping, memberId, zone)
                val records = parsed.mapNotNull { it.record }
                val existing = if (records.isEmpty()) emptyList() else store.read(
                    memberId, setOf(mapping.type), ImportDuplicateDetector.window(records),
                )
                val detector = ImportDuplicateDetector(existing)
                CsvPreview(
                    parsed.map { CsvPreviewRow(it, it.record?.let(detector::checkAndAdd)) },
                    otherTypes = file.rows.size - parsed.size,
                )
            }
            if (current.member != null) mutable.value = current.copy(review = CsvReview(preview))
        }
    }

    fun editMapping() {
        if (current.task == null && current.review != null) {
            mutable.value = current.copy(review = null, message = null)
        }
    }

    private fun editSelection(change: CsvReview.() -> CsvReview) {
        val review = current.review ?: return
        if (current.task == null) mutable.value = current.copy(review = review.change(), message = null)
    }

    fun filter(filter: CsvFilter) = editSelection { copy(filter = filter) }
    fun skipDuplicates() = editSelection { copy(selectedDuplicates = emptySet()) }
    fun selectNew() = editSelection { copy(skippedNew = emptySet()) }

    fun toggle(number: Int) = editSelection {
        fun Set<Int>.toggle() = if (number in this) this - number else this + number
        when (preview.byNumber[number]?.status) {
            CsvFilter.New -> copy(skippedNew = skippedNew.toggle())
            CsvFilter.Duplicates -> copy(selectedDuplicates = selectedDuplicates.toggle())
            else -> this
        }
    }

    fun confirmImport() {
        val review = current.review ?: return
        val memberId = current.memberId ?: return
        if (current.task != null || current.member == null || review.selectedCount == 0) return
        runTask(CsvTask.Import, R.string.csv_insert_failed) {
            val result = withContext(dispatcher) {
                val selected = mutableListOf<CsvRecord>()
                val acknowledged = mutableSetOf<Int>()
                for (item in review.preview.rows) {
                    if (!review.includes(item)) continue
                    if (item.duplicate == CsvDuplicate.Existing) acknowledged.add(selected.size)
                    selected.add(requireNotNull(item.row.record))
                }
                store.insert(memberId, selected, acknowledged)
                val errors = review.preview.errors
                CsvImportResult(selected.size, review.preview.totalCount - selected.size - errors.size, errors)
            }
            table = null
            mutable.value = current.copy(headers = emptyList(), review = null, result = result)
        }
    }

    fun saveErrors(
        rowLabel: String,
        errorLabel: String,
        messages: Map<CsvError, String>,
        open: () -> OutputStream,
    ) {
        val errors = current.errors
        if (current.task != null || errors.isEmpty()) return
        runTask(CsvTask.Report, R.string.csv_report_failed) {
            withContext(dispatcher) {
                val report = HealthCsvImporter.errorReport(errors, rowLabel, errorLabel, messages::getValue)
                open().use { it.write(report) }
            }
            mutable.value = current.copy(message = R.string.csv_report_saved)
        }
    }

    private fun runTask(task: CsvTask, @StringRes failure: Int, action: suspend () -> Unit) {
        mutable.value = current.copy(task = task, message = null)
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                mutable.value = current.copy(message = failure)
                throw cancelled
            } catch (_: CsvFileTooLargeException) {
                mutable.value = current.copy(message = R.string.csv_too_large)
            } catch (_: CsvPreviewStaleException) {
                mutable.value = current.copy(review = null, message = R.string.csv_stale)
            } catch (_: Exception) {
                // SAF providers and parsing exceptions may include private data in their messages.
                mutable.value = current.copy(message = failure)
            } finally {
                mutable.value = current.copy(task = null)
            }
        }
    }
}
