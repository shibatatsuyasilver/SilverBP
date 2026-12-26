package com.silverbp.android.ui.exchange

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.exchange.CsvDuplicate
import com.silverbp.android.exchange.CsvError
import com.silverbp.android.exchange.CsvMeasurement
import com.silverbp.android.exchange.CsvRow
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.theme.AppSpacing
import java.math.MathContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun PreviewSummary(review: CsvReview, target: String) {
    val preview = review.preview
    HeroCard {
        HeroLabel(stringResource(R.string.csv_total, preview.totalCount), icon = Icons.AutoMirrored.Filled.FactCheck)
        Text(target, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.csv_ready, review.selectedCount), style = MaterialTheme.typography.headlineSmall)
        ReadingStatusLabel(stringResource(R.string.csv_new_count, preview.newCount), ReadingStatus.Normal, pill = true)
        ReadingStatusLabel(
            stringResource(R.string.csv_duplicate_count, preview.duplicateCount),
            ReadingStatus.Caution, pill = true, icon = Icons.Filled.ContentCopy,
        )
        ReadingStatusLabel(
            stringResource(R.string.csv_error_count, preview.errors.size), ReadingStatus.High, pill = true,
        )
        if (preview.otherTypes > 0) {
            Text(stringResource(R.string.csv_other_types, preview.otherTypes), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewControls(review: CsvReview, type: CsvType, enabled: Boolean, vm: CsvImportViewModel) {
    StandardCard {
        val rule = when (type) {
            CsvType.Bp -> R.string.csv_match_bp
            CsvType.Glucose -> R.string.csv_match_glucose
            CsvType.Weight -> R.string.csv_match_weight
        }
        Text(stringResource(R.string.csv_check_hint), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(rule), style = MaterialTheme.typography.bodyMedium)
        ExpressiveSecondaryButton(
            stringResource(R.string.csv_select_new), vm::selectNew,
            enabled = enabled && review.skippedNew.isNotEmpty(), fillWidth = true,
        )
        ExpressiveSecondaryButton(
            stringResource(R.string.csv_skip_duplicates), vm::skipDuplicates,
            enabled = enabled && review.selectedDuplicates.isNotEmpty(), fillWidth = true,
        )
        ExpressiveSecondaryButton(
            stringResource(R.string.csv_edit_mapping), vm::editMapping, enabled = enabled, fillWidth = true,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            CsvFilter.entries.forEach { filter ->
                val label = when (filter) {
                    CsvFilter.All -> R.string.range_all
                    CsvFilter.New -> R.string.csv_valid
                    CsvFilter.Duplicates -> R.string.csv_duplicates
                    CsvFilter.Errors -> R.string.csv_errors
                }
                ExpressiveFilterChip(stringResource(label), review.filter == filter, { vm.filter(filter) })
            }
        }
    }
}

@Composable
internal fun ErrorReport(enabled: Boolean, onSave: () -> Unit) {
    StandardCard(title = stringResource(R.string.csv_report)) {
        Text(stringResource(R.string.csv_report_hint), style = MaterialTheme.typography.bodyMedium)
        ExpressiveSecondaryButton(
            stringResource(R.string.csv_save_report), onSave,
            icon = Icons.Filled.FileDownload, enabled = enabled, fillWidth = true,
        )
    }
}

@Composable
internal fun ErrorRow(row: CsvRow) {
    StandardCard {
        ReadingStatusLabel(stringResource(R.string.csv_row_number, row.number), ReadingStatus.High)
        Text(stringResource(requireNotNull(row.error).labelId()), style = MaterialTheme.typography.bodyLarge)
    }
}

private val previewTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX")

@Composable
internal fun MeasurementRow(item: CsvPreviewRow, included: Boolean, enabled: Boolean, toggle: (Int) -> Unit) {
    val record = requireNotNull(item.row.record)
    val duplicate = item.duplicate
    StandardCard {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                .toggleable(included, enabled, role = Role.Checkbox) { toggle(item.row.number) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Checkbox(checked = included, enabled = enabled, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                Text(stringResource(R.string.csv_row_number, item.row.number), style = MaterialTheme.typography.titleSmall)
                if (duplicate == null) ReadingStatusLabel(stringResource(R.string.csv_valid), ReadingStatus.Normal)
                else ReadingStatusLabel(
                    stringResource(
                        if (duplicate == CsvDuplicate.Existing) R.string.csv_existing else R.string.csv_in_file,
                    ),
                    ReadingStatus.Caution, icon = Icons.Filled.ContentCopy,
                )
                Text(previewTime.format(record.timestamp.atZone(ZoneId.systemDefault())))
                Text(record.measurement.description(), style = MaterialTheme.typography.titleMedium)
            }
        }
        if (record.note.isNotEmpty()) PreviewNote(record.note)
    }
}

/** A long multi-line note must not make a single selectable row taller than the screen. */
@Composable
private fun PreviewNote(note: String) {
    var truncated by remember(note) { mutableStateOf(false) }
    var open by remember(note) { mutableStateOf(false) }
    Text(
        text = note,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 5,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { truncated = it.hasVisualOverflow },
    )
    if (truncated) {
        TextButton(onClick = { open = true }) { Text(stringResource(R.string.csv_view_note)) }
    }
    if (open) {
        val lines = remember(note) { note.lines() }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.note)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(lines) { Text(it, style = MaterialTheme.typography.bodyLarge) }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.restore_done)) }
            },
        )
    }
}

@Composable
private fun CsvMeasurement.description(): String {
    fun Double.display() = toBigDecimal(MathContext(12)).stripTrailingZeros().toPlainString()
    return when (this) {
        is CsvMeasurement.Bp -> {
            val heartRate = pulse?.let { " · $it ${stringResource(R.string.bpm)}" }.orEmpty()
            "$systolic/$diastolic ${stringResource(R.string.mmhg)}$heartRate\n${arm.label()} · ${posture.label()}"
        }
        is CsvMeasurement.Glucose ->
            "${displayValue.display()} ${glucoseUnitLabel(displayUnit)} · ${measureContextLabel(context)}"
        is CsvMeasurement.Weight -> "${displayValue.display()} ${displayUnit.label()}"
    }
}

@StringRes
internal fun CsvError.labelId() = when (this) {
    CsvError.MalformedRow -> R.string.csv_error_fields
    CsvError.Type -> R.string.csv_error_type
    CsvError.DateTime -> R.string.csv_error_time
    CsvError.Systolic -> R.string.csv_error_systolic
    CsvError.Diastolic -> R.string.csv_error_diastolic
    CsvError.PressureOrder -> R.string.csv_error_order
    CsvError.Pulse -> R.string.csv_error_pulse
    CsvError.Arm -> R.string.csv_error_arm
    CsvError.Posture -> R.string.csv_error_posture
    CsvError.Glucose -> R.string.csv_error_glucose
    CsvError.Context -> R.string.csv_error_context
    CsvError.Weight -> R.string.csv_error_weight
    CsvError.Unit -> R.string.csv_error_unit
    CsvError.Note -> R.string.csv_error_note
}
