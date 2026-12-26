package com.silverbp.android.ui.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal fun LocalDate.pickerMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

internal fun dateFromPickerMillis(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

/** Material encodes a calendar date at UTC midnight, regardless of device zone. */
@Composable
internal fun CalendarDatePicker(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = initial.pickerMillis(),
    )
    val colors = DatePickerDefaults.colors(
        containerColor = MaterialTheme.colorScheme.surface,
        weekdayContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        dividerColor = MaterialTheme.colorScheme.outlineVariant,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 0.dp,
        colors = colors,
        confirmButton = {
            Button(
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                shape = PillShape,
                enabled = picker.selectedDateMillis != null,
                onClick = {
                    picker.selectedDateMillis?.let {
                        onPick(dateFromPickerMillis(it))
                    }
                },
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.cancel)) }
        },
    ) {
        DatePicker(
            state = picker,
            colors = colors,
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
    }
}
