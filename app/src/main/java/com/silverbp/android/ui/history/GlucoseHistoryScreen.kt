package com.silverbp.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.ui.components.formatGlucoseValue
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.theme.AppSpacing
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Member-scoped glucose history, the BP [HistoryScreen] sibling: a date-grouped
 * list of readings (value + unit + timing + status badge) with tap-to-edit and
 * long-press delete (Snackbar undo). Shares one [GlucoseHistoryViewModel] with the
 * DataHub TopAppBar filter action so range/sort changes drive the same list.
 */
@Composable
fun GlucoseHistoryScreen(
    onEdit: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    vm: GlucoseHistoryViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<GlucoseReading?>(null) }
    val scope = rememberCoroutineScope()
    val deletedMsg = stringResource(R.string.reading_deleted)
    val undoLabel = stringResource(R.string.delete_reading_undo)

    val contentModifier = modifier.fillMaxSize()
    when {
        state.isLoading -> Box(contentModifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        state.error -> Box(contentModifier, contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.error_load_failed),
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.grouped.isEmpty() -> Box(contentModifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.glucose_history_empty))
        }
        else -> LazyColumn(
            modifier = contentModifier,
            contentPadding = PaddingValues(
                horizontal = AppSpacing.screenH,
                vertical = AppSpacing.screenV,
            ),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            items(
                count = state.grouped.size,
                key = { idx -> "glucose-group-${state.grouped[idx].date}" },
            ) { groupIdx ->
                val group = state.grouped[groupIdx]
                GlucoseDaySectionCard(
                    group = group,
                    unit = state.unit,
                    onEdit = { reading -> onEdit(reading.id.toString()) },
                    onLongPress = { reading -> deleteTarget = reading },
                )
            }
        }
    }

    deleteTarget?.let { target ->
        val fmt = remember {
            DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
                .withZone(java.time.ZoneId.systemDefault())
        }
        val valueLabel = "${formatGlucoseValue(target.valueMgdl, state.unit)} ${glucoseUnitLabel(state.unit)}"
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.glucose_delete_confirm_title)) },
            text = {
                Text(
                    "$valueLabel (${fmt.format(target.timestamp)})\n\n" +
                        stringResource(R.string.glucose_delete_confirm_body),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(target.id)
                    deleteTarget = null
                    scope.launch {
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed) vm.restore(target)
                    }
                }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * Filter (date range + sort) trigger for the glucose history list. Rendered in the
 * DataHub TopAppBar while the 紀錄 sub-tab is active on the 血糖 measurement type;
 * shares the same [GlucoseHistoryViewModel] instance as [GlucoseHistoryScreen].
 */
@Composable
fun GlucoseHistoryFilterAction(vm: GlucoseHistoryViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showFilterMenu by remember { mutableStateOf(false) }
    Box {
        RangeFilterButton(state.range, state.sort) { showFilterMenu = true }
        HistoryFilterMenu(
            expanded = showFilterMenu,
            onDismiss = { showFilterMenu = false },
            currentRange = state.range,
            currentSort = state.sort,
            onRange = vm::setRange,
            onSort = vm::setSort,
        )
    }
}

@Composable
private fun GlucoseDaySectionCard(
    group: GlucoseDayGroup,
    unit: GlucoseUnit,
    onEdit: (GlucoseReading) -> Unit,
    onLongPress: (GlucoseReading) -> Unit,
) {
    val dateFmt = DateTimeFormatter.ofPattern(stringResource(R.string.history_date_format), Locale.getDefault())
    val unitLabel = glucoseUnitLabel(unit)
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(group.date.format(dateFmt), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.glucose_value_unit, formatGlucoseValue(group.meanMgdl, unit), unitLabel),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.history_readings_count, group.readings.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ReadingGroup {
            group.readings.forEachIndexed { index, reading ->
                if (index > 0) ReadingDivider()
                GlucoseReadingRow(
                    reading = reading,
                    showNote = false,
                    unit = unit,
                    unitLabel = unitLabel,
                    onClick = { onEdit(reading) },
                    onLongClick = { onLongPress(reading) },
                )
            }
        }
    }
}
