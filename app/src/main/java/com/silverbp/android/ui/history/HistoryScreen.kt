package com.silverbp.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun HistoryScreen(
    onEdit: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    vm: HistoryViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var deleteTarget by remember { mutableStateOf<BpReading?>(null) }
    val scope = rememberCoroutineScope()
    val deletedMsg = stringResource(R.string.reading_deleted)
    val undoLabel = stringResource(R.string.delete_reading_undo)
    val restoreFailed = stringResource(R.string.bp_session_history_restore_failed)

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
            Text(stringResource(R.string.no_readings))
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
                key = { idx -> "group-${state.grouped[idx].date}" },
            ) { groupIdx ->
                val group = state.grouped[groupIdx]
                DaySectionCard(
                    group = group,
                    guideline = state.guideline,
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
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.delete_reading_confirm_title)) },
            text = {
                Text(
                    "${target.systolic} / ${target.diastolic} (${fmt.format(target.timestamp)})\n\n" +
                        stringResource(R.string.delete_reading_confirm_message),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val deletion = vm.delete(target.id)
                    deleteTarget = null
                    scope.launch {
                        deletion.join()
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed && !vm.restore(target)) {
                            snackbarHostState.showSnackbar(restoreFailed)
                        }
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
 * Filter (date range + sort) trigger for the BP history list. Rendered in the
 * Coach hub's TopAppBar while the 紀錄 sub-tab is active; shares the same
 * [HistoryViewModel] instance as [HistoryScreen] so changes apply immediately.
 */
@Composable
fun HistoryFilterAction(vm: HistoryViewModel) {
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
private fun DaySectionCard(
    group: DayGroup,
    guideline: HypertensionGuideline,
    onEdit: (BpReading) -> Unit,
    onLongPress: (BpReading) -> Unit,
) {
    val dateFmt = DateTimeFormatter.ofPattern(stringResource(R.string.history_date_format), Locale.getDefault())
    val today = remember { LocalDate.now() }
    val dateLabel = when (group.date) {
        today -> stringResource(R.string.range_today)
        else -> group.date.format(dateFmt)
    }

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        DaySectionHeader(
            title = dateLabel,
            count = group.readings.size,
            meanText = stringResource(R.string.history_day_mean, group.meanSystolic, group.meanDiastolic),
        )
        ReadingGroup {
            group.readings.forEachIndexed { index, reading ->
                if (index > 0) ReadingDivider()
                BpReadingRow(
                    reading = reading,
                    showDetails = false,
                    showNote = false,
                    guideline = guideline,
                    onClick = { onEdit(reading) },
                    onLongClick = { onLongPress(reading) },
                )
            }
        }
    }
}

/** Day-group header: day title on the left, mean + "N 筆" count on the right. */
@Composable
private fun DaySectionHeader(title: String, count: Int, meanText: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = AppSpacing.tight, top = AppSpacing.tight, bottom = AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                meanText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            stringResource(R.string.history_readings_count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
