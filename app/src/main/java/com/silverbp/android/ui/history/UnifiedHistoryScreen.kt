package com.silverbp.android.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseClassifier
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.categoryLabel
import com.silverbp.android.ui.components.classify
import com.silverbp.android.ui.components.colorFor
import com.silverbp.android.ui.components.formatGlucoseValue
import com.silverbp.android.ui.components.glucoseCategoryLabel
import com.silverbp.android.ui.components.glucoseColorFor
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.MetricAccent
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shared search header and daily timeline. Keep the input mounted during reloads and empty results. */
@Composable
fun UnifiedHistoryScreen(
    onEditBp: (String) -> Unit,
    onEditGlucose: (String) -> Unit,
    onEditWeight: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    selectedMemberId: String,
    onOpenCalendar: (ReadingType, LocalDate?) -> Unit,
    modifier: Modifier = Modifier,
    vm: UnifiedHistoryViewModel = viewModel(),
    listState: LazyListState = rememberLazyListState(),
    focusSearch: Boolean = false,
    onSearchFocused: () -> Unit = {},
) {
    val result by vm.state.collectAsStateWithLifecycle()
    val state = result.forMember(selectedMemberId)
    val keyword by vm.search.keyword.collectAsStateWithLifecycle()
    var deleteBpTarget by remember(state.memberId) { mutableStateOf<BpReading?>(null) }
    var deleteGlucoseTarget by remember(state.memberId) { mutableStateOf<GlucoseReading?>(null) }
    var deleteWeightTarget by remember(state.memberId) { mutableStateOf<WeightReading?>(null) }
    val scope = rememberCoroutineScope()
    val deletedMsg = stringResource(R.string.reading_deleted)
    val undoLabel = stringResource(R.string.delete_reading_undo)

    val filtered = state.hasFilters(keyword)
    // Compare results in the unit used to enter the bounds. Otherwise retain the captured unit.
    val weightFilterUnit = state.weightUnit.takeIf { state.criteria.weightKg.isActive }
    LazyColumn(
        modifier = modifier.fillMaxSize().imePadding(),
        state = listState,
        contentPadding = PaddingValues(
            horizontal = AppSpacing.screenH,
            vertical = AppSpacing.screenV,
        ),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        item(key = "search") {
            ReadingSearchBar(state, keyword, vm.search, focusSearch, onSearchFocused) {
                onOpenCalendar(state.criteria.types.singleOrNull() ?: ReadingType.Bp, null)
            }
        }
        when {
            state.isLoading -> item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.error -> item {
                Text(stringResource(R.string.error_load_failed), color = MaterialTheme.colorScheme.error)
            }
            state.grouped.isEmpty() -> item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    if (filtered) {
                        Text(stringResource(R.string.history_search_empty))
                        TextButton(onClick = vm.search::relax) {
                            Text(stringResource(R.string.history_search_relax))
                        }
                        TextButton(onClick = vm.search::clearAll) {
                            Text(stringResource(R.string.history_search_clear_filters))
                        }
                    } else {
                        Text(stringResource(R.string.combined_history_empty))
                    }
                }
            }
            else -> items(
                count = state.grouped.size,
                key = { idx -> "combined-group-${state.grouped[idx].date}" },
            ) { groupIdx ->
                val group = state.grouped[groupIdx]
                CombinedDaySectionCard(
                    group = group,
                    onOpenDay = {
                        val type = when {
                            group.bpReadings.isNotEmpty() -> ReadingType.Bp
                            group.glucoseReadings.isNotEmpty() -> ReadingType.Glucose
                            else -> ReadingType.Weight
                        }
                        onOpenCalendar(type, group.date)
                    },
                    guideline = state.guideline,
                    glucoseUnit = state.glucoseUnit,
                    weightFilterUnit = weightFilterUnit,
                    showDetails = filtered,
                    showNotes = keyword.isNotBlank(),
                    onEditBp = { reading -> onEditBp(reading.id.toString()) },
                    onLongPressBp = { reading -> deleteBpTarget = reading },
                    onEditGlucose = { reading -> onEditGlucose(reading.id.toString()) },
                    onLongPressGlucose = { reading -> deleteGlucoseTarget = reading },
                    onEditWeight = { reading -> onEditWeight(reading.id.toString()) },
                    onLongPressWeight = { reading -> deleteWeightTarget = reading },
                )
            }
        }
    }

    deleteBpTarget?.let { target ->
        val fmt = remember {
            DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
                .withZone(java.time.ZoneId.systemDefault())
        }
        AlertDialog(
            onDismissRequest = { deleteBpTarget = null },
            title = { Text(stringResource(R.string.delete_reading_confirm_title)) },
            text = {
                Text(
                    "${target.systolic} / ${target.diastolic} (${fmt.format(target.timestamp)})\n\n" +
                        stringResource(R.string.delete_reading_confirm_message),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteBp(target.id)
                    deleteBpTarget = null
                    scope.launch {
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed) vm.restoreBp(target)
                    }
                }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteBpTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    deleteGlucoseTarget?.let { target ->
        val fmt = remember {
            DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
                .withZone(java.time.ZoneId.systemDefault())
        }
        val valueLabel = "${formatGlucoseValue(target.valueMgdl, state.glucoseUnit)} ${glucoseUnitLabel(state.glucoseUnit)}"
        AlertDialog(
            onDismissRequest = { deleteGlucoseTarget = null },
            title = { Text(stringResource(R.string.glucose_delete_confirm_title)) },
            text = {
                Text(
                    "$valueLabel (${fmt.format(target.timestamp)})\n\n" +
                        stringResource(R.string.glucose_delete_confirm_body),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteGlucose(target.id)
                    deleteGlucoseTarget = null
                    scope.launch {
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed) vm.restoreGlucose(target)
                    }
                }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteGlucoseTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    deleteWeightTarget?.let { target ->
        val fmt = remember {
            DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
                .withZone(java.time.ZoneId.systemDefault())
        }
        val unit = weightFilterUnit ?: target.displayUnit
        val valueLabel = "${formatWeightValue(target.valueIn(unit))} ${unit.label()}"
        AlertDialog(
            onDismissRequest = { deleteWeightTarget = null },
            title = { Text(stringResource(R.string.delete_reading_confirm_title)) },
            text = {
                Text(
                    "$valueLabel (${fmt.format(target.timestamp)})\n\n" +
                        stringResource(R.string.delete_reading_confirm_message),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteWeight(target.id)
                    deleteWeightTarget = null
                    scope.launch {
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed) vm.restoreWeight(target)
                    }
                }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteWeightTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** Keep the existing app-bar date and sort shortcuts. */
@Composable
fun UnifiedHistoryFilterAction(vm: UnifiedHistoryViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    var showFilterMenu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { showFilterMenu = true }) {
            Icon(
                Icons.Filled.FilterList,
                contentDescription = stringResource(R.string.a11y_filter_readings),
            )
        }
        HistoryFilterMenu(
            expanded = showFilterMenu,
            onDismiss = { showFilterMenu = false },
            currentRange = state.range,
            currentSort = state.sort,
            onRange = vm.search::setRange,
            onSort = vm.search::setSort,
        )
    }
}

@Composable
private fun CombinedDaySectionCard(
    group: CombinedDayGroup,
    onOpenDay: () -> Unit,
    guideline: HypertensionGuideline,
    glucoseUnit: GlucoseUnit,
    weightFilterUnit: WeightUnit?,
    showDetails: Boolean,
    showNotes: Boolean,
    onEditBp: (BpReading) -> Unit,
    onLongPressBp: (BpReading) -> Unit,
    onEditGlucose: (GlucoseReading) -> Unit,
    onLongPressGlucose: (GlucoseReading) -> Unit,
    onEditWeight: (WeightReading) -> Unit,
    onLongPressWeight: (WeightReading) -> Unit,
) {
    // Day header: 今天 / 昨天 / formatted date · N 筆, mirroring the iOS timeline's
    // RecordDaySectionHeader. Relative-day resolution is presentation-only (compares
    // the group's date to today); the grouping/merge itself is untouched.
    val dateFmt = DateTimeFormatter.ofPattern(stringResource(R.string.history_date_format), Locale.getDefault())
    val today = LocalDate.now()
    val dateLabel = when (group.date) {
        today -> stringResource(R.string.range_today)
        today.minusDays(1) -> stringResource(R.string.combined_history_yesterday)
        else -> group.date.format(dateFmt)
    }
    val totalCount = group.bpReadings.size + group.glucoseReadings.size + group.weightReadings.size
    val unitLabel = glucoseUnitLabel(glucoseUnit)

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        DaySectionHeader(title = dateLabel, count = totalCount, onOpenDay = onOpenDay)

        // Blood-pressure rows (each its own surface card, matching iOS).
        group.bpReadings.forEach { reading ->
            BpReadingRow(
                reading = reading,
                showNote = showNotes,
                guideline = guideline,
                showDetails = showDetails,
                onClick = { onEditBp(reading) },
                onLongClick = { onLongPressBp(reading) },
            )
        }

        // Blood-glucose rows.
        group.glucoseReadings.forEach { reading ->
            GlucoseReadingRow(
                reading = reading,
                showNote = showNotes,
                unit = glucoseUnit,
                unitLabel = unitLabel,
                onClick = { onEditGlucose(reading) },
                onLongClick = { onLongPressGlucose(reading) },
            )
        }

        // Body-weight rows (no BMI band — owner decision).
        group.weightReadings.forEach { reading ->
            WeightReadingRow(
                reading = reading,
                unit = weightFilterUnit ?: reading.displayUnit,
                showNote = showNotes,
                onClick = { onEditWeight(reading) },
                onLongClick = { onLongPressWeight(reading) },
            )
        }
    }
}

/** Day-group header: relative/absolute day title on the left, "N 筆" count on the right. */
@Composable
private fun DaySectionHeader(title: String, count: Int, onOpenDay: () -> Unit) {
    val action = stringResource(R.string.calendar_open_day)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = AppSpacing.touchTarget)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onOpenDay)
            .padding(start = AppSpacing.tight, top = AppSpacing.tight, bottom = AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            stringResource(R.string.history_readings_count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(AppSpacing.itemGap))
        Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The shared visual chrome for one timeline record, styled as a surface card to
 * match the iOS MergedTimelineRow: a leading tinted type-icon tile, a small type
 * label, the big value + unit, a category dot + label, and a trailing time +
 * chevron. Callers supply the pre-classified colour/label and pre-formatted text;
 * this composable owns no data or behaviour beyond the click wiring it is handed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimelineRecordRow(
    icon: ImageVector,
    tint: Color,
    typeLabel: String,
    valueText: String,
    unitText: String,
    categoryText: String? = null,
    categoryColor: Color? = null,
    contextText: String?,
    timeText: String,
    details: String? = null,
    note: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = AppSpacing.touchTarget + 26.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .semantics(mergeDescendants = true) { role = Role.Button }
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // LEADING: the metric's fixed accent icon tile (never varies by
            // category) — same idiom and ~20% alpha fill as the Today MetricCard.
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(tint.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(26.dp),
                )
            }

            Spacer(Modifier.size(AppSpacing.itemGap + AppSpacing.tight))

            // MIDDLE: type label, value + unit, category dot + label.
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    typeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        valueText,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (unitText.isNotEmpty()) {
                        Spacer(Modifier.size(AppSpacing.tight))
                        Text(
                            unitText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                }
                // Category dot + label — omitted for types with no band (weight).
                if (categoryText != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(categoryColor ?: MaterialTheme.colorScheme.onSurfaceVariant),
                        )
                        Spacer(Modifier.size(AppSpacing.tight + 2.dp))
                        Text(
                            categoryText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (contextText != null) {
                            Text(
                                " · $contextText",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (details != null) {
                    Text(details, style = MaterialTheme.typography.bodyMedium)
                }
                if (!note.isNullOrBlank()) {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.size(AppSpacing.itemGap))

            // TRAILING: time then chevron, inline at the row's end (mockup idiom).
            Text(
                timeText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(AppSpacing.tight))
            Icon(
                Icons.AutoMirrored.Filled.NavigateNext,
                contentDescription = stringResource(R.string.a11y_view_reading_details),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun BpReadingRow(
    reading: BpReading,
    showDetails: Boolean,
    showNote: Boolean,
    guideline: HypertensionGuideline,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val cat = classify(reading.systolic, reading.diastolic, guideline)
    val color = colorFor(cat)
    val fmt = remember {
        DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
            .withZone(java.time.ZoneId.systemDefault())
    }
    val pulseText = reading.pulse?.let { stringResource(R.string.history_reading_pulse, it) }
    TimelineRecordRow(
        icon = Icons.Filled.Favorite,
        tint = MetricAccent.Bp,
        typeLabel = stringResource(R.string.combined_section_bp),
        valueText = "${reading.systolic} / ${reading.diastolic}",
        unitText = "",
        categoryText = categoryLabel(cat),
        categoryColor = color,
        contextText = pulseText,
        details = if (showDetails) {
            listOfNotNull(
                reading.arm.label(),
                reading.posture.label(),
                medicationLabel(reading.beforeMedication),
                if (reading.irregularHeartbeat) stringResource(R.string.irregular_heartbeat) else null,
            ).joinToString(" · ")
        } else null,
        timeText = fmt.format(reading.timestamp),
        note = if (showNote) reading.note else null,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

@Composable
internal fun GlucoseReadingRow(
    reading: GlucoseReading,
    showNote: Boolean,
    unit: GlucoseUnit,
    unitLabel: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val classifier = remember { GlucoseClassifier() }
    val cat = classifier.classify(reading.valueMgdl, reading.measureContext)
    val color = glucoseColorFor(cat)
    val fmt = remember {
        DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
            .withZone(java.time.ZoneId.systemDefault())
    }
    TimelineRecordRow(
        icon = Icons.Filled.WaterDrop,
        tint = MetricAccent.Glucose,
        typeLabel = stringResource(R.string.combined_section_glucose),
        valueText = formatGlucoseValue(reading.valueMgdl, unit),
        unitText = unitLabel,
        categoryText = glucoseCategoryLabel(cat),
        categoryColor = color,
        contextText = measureContextLabel(reading.measureContext),
        timeText = fmt.format(reading.timestamp),
        note = if (showNote) reading.note else null,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

@Composable
internal fun WeightReadingRow(
    reading: WeightReading,
    unit: WeightUnit,
    showNote: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    // Weight rows show no BMI band (owner decision): BMI needs the member's height
    // and the standalone weight history never showed it either — just value + time.
    val fmt = remember {
        DateTimeFormatter.ofPattern("HH:mm", Locale.TAIWAN)
            .withZone(java.time.ZoneId.systemDefault())
    }
    TimelineRecordRow(
        icon = Icons.Filled.MonitorWeight,
        tint = MetricAccent.Weight,
        typeLabel = stringResource(R.string.combined_section_weight),
        valueText = formatWeightValue(reading.valueIn(unit)),
        unitText = unit.label(),
        categoryText = null,
        categoryColor = null,
        contextText = null,
        timeText = fmt.format(reading.timestamp),
        note = if (showNote) reading.note else null,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** Weight value to one decimal (already in the reading's display unit). */
private fun formatWeightValue(value: Double): String = "%.1f".format(value)
