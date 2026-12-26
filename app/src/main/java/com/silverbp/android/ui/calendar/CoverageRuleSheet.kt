package com.silverbp.android.ui.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.silverbp.android.R
import com.silverbp.android.analytics.CoveragePlan
import com.silverbp.android.analytics.CoverageSlot
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.CalendarDatePicker
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.theme.AppSpacing
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

private val daily = listOf(CoverageSlot())
private val everyDay = DayOfWeek.values().toSet()

@Composable
internal fun slotLabel(slot: CoverageSlot): String = when {
    slot.context != null -> measureContextLabel(slot.context)
    slot.startMinute == 0 && slot.endMinute == 1440 -> stringResource(R.string.coverage_rule_all_day)
    else -> {
        // Keep 24:00 distinct from 00:00 at the start of the same date.
        fun time(minute: Int) = "%02d:%02d".format(Locale.ROOT, minute / 60, minute % 60)
        stringResource(R.string.coverage_rule_times, time(slot.startMinute), time(slot.endMinute))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CoverageRuleSheet(
    type: ReadingType,
    initial: CoveragePlan,
    today: LocalDate,
    onApply: (CoveragePlan) -> Unit,
    onDismiss: () -> Unit,
) {
    var slots by remember(type, initial) { mutableStateOf(initial.slots) }
    var customBp by remember(type, initial) {
        mutableStateOf(type == ReadingType.Bp && slots != daily && slots != CoverageSlot.MorningEvening)
    }
    var weekdays by remember(type, initial) { mutableStateOf(initial.weekdays) }
    var excluded by remember(type, initial) { mutableStateOf(initial.excludedDates) }
    val locale = LocalConfiguration.current.locales[0]

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraLarge,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = AppSpacing.screenH)) {
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                Text(
                    stringResource(R.string.coverage_rule_title, type.label()),
                    style = MaterialTheme.typography.titleLarge,
                )
                StandardCard {
                    Text(stringResource(R.string.coverage_rule_scope), style = MaterialTheme.typography.bodyLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    ) {
                        ExpressiveFilterChip(
                            label = stringResource(R.string.coverage_rule_daily),
                            selected = slots == daily && !customBp && weekdays == everyDay,
                            onClick = {
                                slots = daily
                                customBp = false
                                weekdays = everyDay
                            },
                        )
                        when (type) {
                            ReadingType.Bp -> {
                                ExpressiveFilterChip(
                                    label = stringResource(R.string.coverage_rule_morning_evening),
                                    selected = !customBp && slots == CoverageSlot.MorningEvening,
                                    onClick = {
                                        slots = CoverageSlot.MorningEvening
                                        customBp = false
                                    },
                                )
                                ExpressiveFilterChip(
                                    label = stringResource(R.string.coverage_rule_custom),
                                    selected = customBp,
                                    onClick = {
                                        if (!customBp && slots == daily) slots = emptyList()
                                        customBp = true
                                    },
                                )
                            }
                            ReadingType.Glucose -> MeasureContext.entries.forEach { context ->
                                val slot = CoverageSlot(context = context)
                                ExpressiveFilterChip(
                                    label = measureContextLabel(context),
                                    selected = slot in slots,
                                    onClick = {
                                        val chosen = if (slot in slots) slots - slot else slots - daily + slot
                                        slots = chosen.ifEmpty { daily }
                                    },
                                )
                            }
                            ReadingType.Weight -> everyDay.forEach { day ->
                                ExpressiveFilterChip(
                                    label = day.getDisplayName(TextStyle.SHORT, locale),
                                    selected = weekdays != everyDay && day in weekdays,
                                    onClick = {
                                        weekdays = when {
                                            weekdays == everyDay -> setOf(day)
                                            day in weekdays -> (weekdays - day).ifEmpty { everyDay }
                                            else -> weekdays + day
                                        }
                                    },
                                )
                            }
                        }
                    }
                    when {
                        type == ReadingType.Bp && customBp -> BpSlots(slots) { slots = it }
                        type == ReadingType.Bp && slots != daily -> Text(slots.map { slotLabel(it) }.joinToString(" • "))
                        type == ReadingType.Glucose -> Text(stringResource(R.string.coverage_rule_context_help))
                        type == ReadingType.Weight -> Text(stringResource(R.string.coverage_rule_weekday_help))
                    }
                }
                StandardCard {
                    Exclusions(excluded, today) { excluded = it }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.itemGap),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.cancel)) }
                Button(
                    onClick = { onApply(CoveragePlan(slots, weekdays, excluded)) },
                    enabled = slots.isNotEmpty(),
                    modifier = Modifier.weight(1f).heightIn(min = AppSpacing.buttonHeight),
                ) { Text(stringResource(R.string.history_search_apply)) }
            }
        }
    }
}

@Composable
private fun Exclusions(dates: Set<LocalDate>, today: LocalDate, onChange: (Set<LocalDate>) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(LocalConfiguration.current.locales[0])
    Text(stringResource(R.string.coverage_rule_exclusions), style = MaterialTheme.typography.titleMedium)
    dates.sorted().forEach { date ->
        val label = date.format(format)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            IconButton(onClick = { onChange(dates - date) }) {
                Icon(Icons.Filled.Close, stringResource(R.string.coverage_rule_include, label))
            }
        }
    }
    OutlinedButton(
        onClick = { picking = true },
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
    ) { Text(stringResource(R.string.coverage_rule_exclude)) }
    if (picking) {
        CalendarDatePicker(today, onDismiss = { picking = false }) {
            onChange(dates + it)
            picking = false
        }
    }
}

@Composable
private fun BpSlots(slots: List<CoverageSlot>, onChange: (List<CoverageSlot>) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    slots.forEachIndexed { index, slot ->
        val label = slotLabel(slot)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = { editing = index },
                modifier = Modifier.weight(1f).heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.coverage_rule_slot_count, label, slot.requiredCount)) }
            IconButton(onClick = { onChange(slots - slot) }) {
                Icon(Icons.Filled.Close, stringResource(R.string.coverage_rule_remove_slot, label))
            }
        }
    }
    OutlinedButton(
        onClick = { editing = slots.size },
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
    ) { Text(stringResource(R.string.coverage_rule_add_slot)) }
    editing?.let { index ->
        val others = slots.filterIndexed { i, _ -> i != index }
        SlotDialog(
            initial = slots.getOrNull(index),
            others = others,
            onDismiss = { editing = null },
            onSave = { slot ->
                onChange((others + slot).sortedBy { it.startMinute })
                editing = null
            },
        )
    }
}

/** The picker uses 00:00 for midnight at either edge of the day. */
internal fun customBpSlot(
    start: Int,
    end: Int,
    count: String,
    others: List<CoverageSlot>,
): CoverageSlot? {
    val required = count.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val endExclusive = if (end == 0) 1440 else end
    if (start !in 0 until endExclusive || endExclusive > 1440) return null
    return CoverageSlot(start, endExclusive, required).takeUnless { slot -> others.any(slot::overlaps) }
}

@Composable
private fun SlotDialog(
    initial: CoverageSlot?,
    others: List<CoverageSlot>,
    onDismiss: () -> Unit,
    onSave: (CoverageSlot) -> Unit,
) {
    val from = initial?.startMinute ?: others.lastOrNull()?.endMinute?.rem(1440) ?: 7 * 60
    val until = initial?.endMinute ?: minOf(from + 2 * 60, 1440)
    val start = rememberTimePickerState(from / 60, from % 60, is24Hour = true)
    val end = rememberTimePickerState(until / 60 % 24, until % 60, is24Hour = true)
    var count by remember { mutableStateOf((initial?.requiredCount ?: 1).toString()) }
    val slot = customBpSlot(start.hour * 60 + start.minute, end.hour * 60 + end.minute, count, others)
    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.coverage_rule_slot)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                Text(stringResource(R.string.coverage_rule_start), style = MaterialTheme.typography.titleMedium)
                TimeInput(state = start)
                Text(stringResource(R.string.coverage_rule_end), style = MaterialTheme.typography.titleMedium)
                TimeInput(state = end)
                Text(stringResource(R.string.coverage_rule_midnight))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    value = count,
                    onValueChange = { count = it },
                    label = { Text(stringResource(R.string.coverage_rule_count)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = (count.toIntOrNull() ?: 0) <= 0,
                )
                if (slot == null) {
                    Text(stringResource(R.string.coverage_rule_invalid), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { slot?.let(onSave) },
                enabled = slot != null,
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
