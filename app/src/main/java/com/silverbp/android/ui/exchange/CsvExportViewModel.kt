package com.silverbp.android.ui.exchange

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.core.Member
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exchange.CsvExportOptions
import com.silverbp.android.exchange.CsvOptionalColumn
import com.silverbp.android.exchange.CsvStore
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.exchange.HealthCsvExporter
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ExportStatus {
    data object Idle : ExportStatus
    data class ChoosingDestination(val options: CsvExportOptions) : ExportStatus
    data object Writing : ExportStatus
    data class Saved(val count: Int) : ExportStatus
    data object Failed : ExportStatus
}

data class CsvExportUiState(
    val members: List<Member> = emptyList(),
    val memberId: String? = null,
    val range: HealthDateRange = HealthDateRange.Last30,
    val types: Set<CsvType> = setOf(CsvType.Bp),
    val columns: Set<CsvOptionalColumn> = CsvOptionalColumn.defaults,
    val status: ExportStatus = ExportStatus.Idle,
) {
    val member get() = members.firstOrNull { it.id.toString() == memberId }
    val busy get() = status is ExportStatus.ChoosingDestination || status == ExportStatus.Writing
    val canSave get() = !busy && types.isNotEmpty() && member != null
}

class CsvExportViewModel(
    private val store: CsvStore = ServiceLocator.csvStore,
    members: Flow<Pair<List<Member>, String>> = csvMembers(),
    private val clock: Clock = Clock.systemDefaultZone(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow(CsvExportUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            members.catch {
                _state.update { it.copy(members = emptyList(), status = ExportStatus.Failed) }
            }.collect { (active, current) ->
                _state.update { it.copy(members = active, memberId = it.memberId ?: current.takeIf(String::isNotBlank)) }
            }
        }
    }

    private fun edit(change: CsvExportUiState.() -> CsvExportUiState) {
        _state.update { if (it.busy) it else it.change().copy(status = ExportStatus.Idle) }
    }

    fun selectMember(id: String) = edit {
        if (id == memberId || members.none { it.id.toString() == id }) this
        else copy(memberId = id, columns = columns - CsvOptionalColumn.Note - CsvOptionalColumn.MemberName)
    }

    fun selectRange(range: HealthDateRange) = edit { copy(range = range) }

    fun toggleType(type: CsvType) = edit {
        copy(types = if (type in types) types - type else types + type)
    }

    fun toggleColumn(column: CsvOptionalColumn) = edit {
        copy(columns = if (column in columns) columns - column else columns + column)
    }

    // Freeze the exact member, date window and privacy choices before leaving
    // for SAF. A late result without a matching request cannot trigger a write.
    fun chooseDestination(): Boolean {
        val current = state.value
        if (!current.canSave) return false
        val member = current.member ?: return false
        val options = CsvExportOptions(
            memberId = member.id.toString(),
            memberName = member.displayName,
            types = current.types,
            columns = current.columns,
            window = current.range.window(LocalDate.now(clock), clock.zone),
        )
        return _state.compareAndSet(current, current.copy(status = ExportStatus.ChoosingDestination(options)))
    }

    fun cancelPicker(failed: Boolean = false) {
        _state.update {
            if (it.status !is ExportStatus.ChoosingDestination) it
            else it.copy(status = if (failed) ExportStatus.Failed else ExportStatus.Idle)
        }
    }

    fun save(openDocument: () -> OutputStream?) {
        val current = state.value
        val options = (current.status as? ExportStatus.ChoosingDestination)?.options ?: return
        if (current.member?.displayName != options.memberName) {
            cancelPicker(failed = true)
            return
        }
        if (!_state.compareAndSet(current, current.copy(status = ExportStatus.Writing))) return
        viewModelScope.launch {
            val result = try {
                val count = withContext(io) {
                    val records = store.read(options.memberId, options.types, options.window)
                    checkNotNull(openDocument()).use { HealthCsvExporter.write(it, records, options) }
                }
                ExportStatus.Saved(count)
            } catch (cancelled: CancellationException) {
                // A database swap can cancel a read while this screen survives.
                _state.update { it.copy(status = ExportStatus.Failed) }
                throw cancelled
            } catch (_: Exception) {
                ExportStatus.Failed
            }
            _state.update { it.copy(status = result) }
        }
    }
}
