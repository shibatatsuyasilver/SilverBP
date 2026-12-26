package com.silverbp.android.ui.coach

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.ui.components.CalendarDatePicker
import com.silverbp.android.ui.components.NavListRow
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class MedicationAction(@param:StringRes val label: Int, @param:StringRes val message: Int) {
    Pause(R.string.medication_pause, R.string.medication_pause_message),
    Resume(R.string.medication_resume, R.string.medication_resume_message),
    Discontinue(R.string.medication_discontinue, R.string.medication_discontinue_message),
    PermanentDelete(R.string.medication_delete_permanently, R.string.medication_delete_warning),
}

internal fun MedicationEntity.availableActions(): List<MedicationAction> = buildList {
    if (discontinuedAt == null) {
        add(if (pausedAt == null) MedicationAction.Pause else MedicationAction.Resume)
        add(MedicationAction.Discontinue)
    }
    add(MedicationAction.PermanentDelete)
}

internal fun Long.medicationDate(zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

/** A discontinuation entered for today takes effect at confirmation, keeping earlier doses intact. */
internal fun discontinuationTime(
    day: LocalDate,
    startedAt: Long?,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): Long? {
    val today = now.medicationDate(zone)
    if (day > today || (startedAt != null && day < startedAt.medicationDate(zone))) return null
    if (day == today) return now
    val midnight = day.atStartOfDay(zone).toInstant().toEpochMilli()
    return maxOf(midnight, startedAt ?: midnight)
}

@Composable
internal fun LocalDate.medicationDateText(): String =
    format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LocalConfiguration.current.locales[0]))

@Composable
internal fun MedicationDateField(label: String, day: LocalDate, onChange: (LocalDate) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    NavListRow(
        title = label,
        subtitle = day.medicationDateText(),
        icon = Icons.Filled.DateRange,
        onClick = { picking = true },
    )
    if (picking) {
        CalendarDatePicker(initial = day, onDismiss = { picking = false }) {
            onChange(it)
            picking = false
        }
    }
}

@Composable
internal fun MedicationReasonField(reason: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = reason,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.medication_change_reason)) },
        maxLines = 3,
    )
}

@Composable
internal fun MedicationLifecycleDialog(
    medication: MedicationEntity,
    action: MedicationAction,
    onDismiss: () -> Unit,
    onConfirm: (day: LocalDate, reason: String?) -> Unit,
) {
    var day by remember { mutableStateOf(LocalDate.now()) }
    var reason by remember { mutableStateOf("") }
    val deleting = action == MedicationAction.PermanentDelete
    val valid = action != MedicationAction.Discontinue ||
        discontinuationTime(day, medication.startedAt, System.currentTimeMillis()) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(action.label)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                Text(medication.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(action.message), style = MaterialTheme.typography.bodyLarge)
                if (action == MedicationAction.Discontinue) {
                    MedicationDateField(stringResource(R.string.medication_stop_date), day) { day = it }
                    if (!valid) {
                        Text(stringResource(R.string.medication_stop_date_invalid), color = MaterialTheme.colorScheme.error)
                    }
                }
                if (!deleting) MedicationReasonField(reason) { reason = it }
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                enabled = valid,
                onClick = { onConfirm(day, reason.trim().ifBlank { null }) },
            ) {
                if (deleting) Text(stringResource(action.label), color = MaterialTheme.colorScheme.error)
                else Text(stringResource(action.label))
            }
        },
        dismissButton = {
            TextButton(modifier = Modifier.heightIn(min = AppSpacing.touchTarget), onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun MedicationStatusLabel(medication: MedicationEntity) {
    val label = when {
        medication.discontinuedAt != null -> stringResource(
            R.string.medication_stopped_on, medication.discontinuedAt.medicationDate().medicationDateText(),
        )
        medication.pausedAt != null -> stringResource(
            R.string.medication_paused_on, medication.pausedAt.medicationDate().medicationDateText(),
        )
        else -> stringResource(R.string.medication_active)
    }
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
