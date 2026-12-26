package com.silverbp.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.silverbp.android.R
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun DateRange.label(): String = when (this) {
    is HealthDateRange.Preset -> stringResource(
        when (this) {
            HealthDateRange.Preset.All -> R.string.range_all
            HealthDateRange.Preset.Today -> R.string.range_today
            HealthDateRange.Preset.ThisWeek -> R.string.range_this_week
            HealthDateRange.Preset.ThisMonth -> R.string.range_this_month
            HealthDateRange.Preset.Last30 -> R.string.range_last_30
            HealthDateRange.Preset.Last90 -> R.string.range_last_90
        },
    )
    is HealthDateRange.Custom -> {
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
            .withLocale(LocalConfiguration.current.locales[0])
        stringResource(R.string.range_custom_label, start.format(format), endInclusive.format(format))
    }
}

/** Both Data segments use the same date choices. Only history adds sorting. */
@Composable
internal fun DateRangeMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    currentRange: DateRange,
    onRange: (DateRange) -> Unit,
    trailingItems: @Composable () -> Unit = {},
) {
    var showCustom by rememberSaveable { mutableStateOf(false) }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.history_filter_date), style = MaterialTheme.typography.labelLarge) },
            onClick = {},
            enabled = false,
        )
        HealthDateRange.Preset.entries.forEach { range ->
            DropdownMenuItem(
                modifier = Modifier.semantics { selected = currentRange == range },
                text = { Text(range.label()) },
                leadingIcon = { RadioButton(selected = currentRange == range, onClick = null) },
                onClick = {
                    onRange(range)
                    onDismiss()
                },
            )
        }
        val custom = currentRange as? HealthDateRange.Custom
        DropdownMenuItem(
            modifier = Modifier.semantics { selected = custom != null },
            text = {
                Column {
                    Text(stringResource(R.string.range_custom))
                    if (custom != null) Text(custom.label(), style = MaterialTheme.typography.bodyMedium)
                }
            },
            leadingIcon = { RadioButton(selected = custom != null, onClick = null) },
            onClick = {
                showCustom = true
                onDismiss()
            },
        )
        trailingItems()
    }

    if (showCustom) {
        CustomDateRangeDialog(
            current = currentRange as? HealthDateRange.Custom,
            onDismiss = { showCustom = false },
            onApply = {
                onRange(it)
                showCustom = false
            },
        )
    }
}

@Composable
internal fun HistoryFilterMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    currentRange: DateRange,
    currentSort: SortOrder,
    onRange: (DateRange) -> Unit,
    onSort: (SortOrder) -> Unit,
) {
    DateRangeMenu(expanded, onDismiss, currentRange, onRange) {
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.history_filter_sort), style = MaterialTheme.typography.labelLarge) },
            onClick = {},
            enabled = false,
        )
        listOf(
            SortOrder.Newest to R.string.sort_newest,
            SortOrder.Oldest to R.string.sort_oldest,
        ).forEach { (sort, labelRes) ->
            DropdownMenuItem(
                modifier = Modifier.semantics { selected = currentSort == sort },
                text = { Text(stringResource(labelRes)) },
                leadingIcon = { RadioButton(selected = currentSort == sort, onClick = null) },
                onClick = {
                    onSort(sort)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun CustomDateRangeDialog(
    current: HealthDateRange.Custom?,
    onDismiss: () -> Unit,
    onApply: (HealthDateRange.Custom) -> Unit,
) {
    var start by rememberSaveable { mutableStateOf(current?.start ?: LocalDate.now()) }
    var end by rememberSaveable { mutableStateOf(current?.endInclusive ?: start) }
    var editingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val valid = start <= end

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.range_custom)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                DateButton(stringResource(R.string.range_start), start) { editingStart = true }
                DateButton(stringResource(R.string.range_end), end) { editingStart = false }
                if (!valid) {
                    Text(stringResource(R.string.range_invalid), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onApply(HealthDateRange.Custom(start, end)) }) {
                Text(stringResource(R.string.history_search_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )

    editingStart?.let { isStart ->
        // Material encodes a selected calendar date as UTC midnight, regardless of
        // device zone. Conversion to local query bounds happens only in window().
        val initial = if (isStart) start else end
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { editingStart = null },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedDateMillis != null,
                    onClick = {
                        picker.selectedDateMillis?.let {
                            val picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                            if (isStart) start = picked else end = picked
                            editingStart = null
                        }
                    },
                ) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { editingStart = null }) { Text(stringResource(R.string.cancel)) }
            },
        ) {
            DatePicker(state = picker, modifier = Modifier.verticalScroll(rememberScrollState()))
        }
    }
}

@Composable
private fun DateButton(label: String, date: LocalDate, onClick: () -> Unit) {
    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(LocalConfiguration.current.locales[0])
    OutlinedButton(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
        onClick = onClick,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(date.format(format), style = MaterialTheme.typography.bodyLarge)
        }
    }
}
