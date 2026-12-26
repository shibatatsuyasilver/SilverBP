package com.silverbp.android.ui.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.analytics.CoverageStatus
import com.silverbp.android.analytics.MeasurementDayCoverage
import com.silverbp.android.analytics.SlotCoverage
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.history.BpReadingRow
import com.silverbp.android.ui.history.GlucoseReadingRow
import com.silverbp.android.ui.history.ReadingGroup
import com.silverbp.android.ui.history.WeightReadingRow
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalDate

@Composable
internal fun MeasurementDaySheet(
    day: MeasurementDayCoverage,
    memberName: String,
    type: ReadingType,
    today: LocalDate,
    guideline: HypertensionGuideline,
    glucoseUnit: GlucoseUnit,
    onAdd: () -> Unit,
    onEdit: (ReadingType, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val rows = day.readings
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraLarge,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            item {
                Text(
                    stringResource(R.string.calendar_day_title, dateLabel(day.date), memberName),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            item {
                StandardCard {
                    CoverageBadge(day.status, stringResource(R.string.calendar_day_check, type.label(), day.status.label()))
                    day.slots.forEach { SlotProgress(it) }
                }
            }
            if (day.date <= today) {
                item {
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.calendar_add, type.label()),
                        onClick = onAdd,
                        icon = Icons.Filled.Add,
                        fillWidth = true,
                    )
                }
            }
            item {
                Text(stringResource(R.string.calendar_day_records), style = MaterialTheme.typography.titleMedium)
                if (rows.bp.isEmpty() && rows.glucose.isEmpty() && rows.weight.isEmpty()) {
                    Text(stringResource(R.string.calendar_empty_day), style = MaterialTheme.typography.bodyLarge)
                }
            }
            // History's own rows retain the same units, context labels and edit actions.
            items(rows.bp) { row ->
                ReadingGroup {
                    BpReadingRow(
                        reading = row, showDetails = true, showNote = true, guideline = guideline,
                        onClick = { onEdit(ReadingType.Bp, row.id.toString()) },
                    )
                }
            }
            items(rows.glucose) { row ->
                ReadingGroup {
                    GlucoseReadingRow(
                        reading = row, showNote = true, unit = glucoseUnit, unitLabel = glucoseUnitLabel(glucoseUnit),
                        onClick = { onEdit(ReadingType.Glucose, row.id.toString()) },
                    )
                }
            }
            items(rows.weight) { row ->
                ReadingGroup {
                    WeightReadingRow(
                        reading = row, unit = row.displayUnit, showNote = true,
                        onClick = { onEdit(ReadingType.Weight, row.id.toString()) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MissingSlotsSheet(
    memberName: String,
    type: ReadingType,
    days: List<MeasurementDayCoverage>,
    onSelect: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val gaps = days.filter { it.missingSlots.isNotEmpty() }.asReversed()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraLarge,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            item {
                Text(
                    stringResource(R.string.calendar_gaps_title, memberName, type.label()),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (gaps.isEmpty()) Text(stringResource(R.string.calendar_no_gaps))
            }
            items(gaps, key = { it.date.toEpochDay() }) { day ->
                StandardCard(
                    title = dateLabel(day.date),
                    titleTrailing = { Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = null) },
                    onClick = { onSelect(day.date) },
                ) {
                    day.missingSlots.forEach { SlotProgress(it) }
                }
            }
        }
    }
}

@Composable
private fun SlotProgress(progress: SlotCoverage) {
    val status = when {
        progress.completed -> R.string.calendar_complete
        progress.due -> R.string.calendar_slot_missing
        else -> R.string.calendar_not_due
    }
    CoverageBadge(
        status = when {
            progress.completed -> CoverageStatus.Complete
            progress.due -> CoverageStatus.NoRecord
            else -> CoverageStatus.NotDue
        },
        text = stringResource(
            R.string.calendar_slot_actual, slotLabel(progress.slot), progress.count,
            progress.slot.requiredCount, stringResource(status),
        ),
    )
}
