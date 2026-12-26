package com.silverbp.android.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.silverbp.android.core.measurement.BpMeasurementSession
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.categoryLabel
import com.silverbp.android.ui.components.classify
import com.silverbp.android.ui.components.formatGlucoseValue
import com.silverbp.android.ui.components.glucoseCategoryLabel
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.MetricAccent
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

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
    val restoreFailed = stringResource(R.string.bp_session_history_restore_failed)

    val filtered = state.hasFilters(keyword)
    // Compare results in the unit used to enter the bounds. Otherwise retain the captured unit.
    val weightFilterUnit = state.weightUnit.takeIf { state.criteria.weightKg.isActive }
    LazyColumn(
        modifier = modifier.fillMaxSize().imePadding(),
        state = listState,
        contentPadding = AppSpacing.tabContentPadding,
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
                            group.bpEntries.isNotEmpty() -> ReadingType.Bp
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
                    observeFullSession = vm::observeFullSession,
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
                    val deletion = vm.deleteBp(target.id)
                    deleteBpTarget = null
                    scope.launch {
                        deletion.join()
                        val res = snackbarHostState.showSnackbar(
                            message = deletedMsg,
                            actionLabel = undoLabel,
                        )
                        if (res == SnackbarResult.ActionPerformed && !vm.restoreBp(target)) {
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
        RangeFilterButton(state.range, state.sort) { showFilterMenu = true }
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
    observeFullSession: (BpMeasurementSession) -> Flow<BpMeasurementSession?>,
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
    val totalCount = group.bpEntries.sumOf { it.session?.readings?.size ?: 1 } +
        group.glucoseReadings.size + group.weightReadings.size
    val unitLabel = glucoseUnitLabel(glucoseUnit)

    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        DaySectionHeader(title = dateLabel, count = totalCount, onOpenDay = onOpenDay)

        ReadingGroup {
            group.bpEntries.forEachIndexed { index, entry ->
                if (index > 0) ReadingDivider()
                val session = entry.session
                if (session != null) {
                    key(session.memberId, session.sessionId) {
                        BpSessionHistoryCard(
                            matches = session,
                            filtered = showDetails,
                            observeFullSession = observeFullSession,
                            guideline = guideline,
                            onEdit = onEditBp,
                            onDelete = onLongPressBp,
                        )
                    }
                } else {
                    BpReadingRow(
                        reading = entry.reading,
                        showNote = showNotes,
                        guideline = guideline,
                        showDetails = showDetails,
                        onClick = { onEditBp(entry.reading) },
                        onLongClick = { onLongPressBp(entry.reading) },
                    )
                }
            }

            group.glucoseReadings.forEachIndexed { index, reading ->
                if (index > 0 || group.bpEntries.isNotEmpty()) ReadingDivider()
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
            group.weightReadings.forEachIndexed { index, reading ->
                if (index > 0 || group.bpEntries.isNotEmpty() || group.glucoseReadings.isNotEmpty()) ReadingDivider()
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

/** One bordered surface per date. Each measurement retains its own edit and delete actions. */
@Composable
internal fun ReadingGroup(content: @Composable () -> Unit) {
    StandardCard(contentPadding = 0.dp, verticalArrangement = Arrangement.Top) { content() }
}

@Composable
internal fun ReadingDivider() {
    HorizontalDivider(modifier = Modifier.padding(horizontal = AppSpacing.compactCardPadding))
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun TimelineRecordRow(
    icon: ImageVector,
    tint: Color,
    typeLabel: String,
    valueText: String,
    unitText: String,
    categoryText: String? = null,
    status: ReadingStatus? = null,
    contextText: String?,
    timeText: String,
    details: String? = null,
    note: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val editLabel = stringResource(R.string.a11y_view_reading_details)
    val deleteLabel = if (onLongClick != null) stringResource(R.string.action_delete) else null
    Row(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(
                role = Role.Button,
                onClickLabel = editLabel,
                onClick = onClick,
                onLongClickLabel = deleteLabel,
                onLongClick = onLongClick,
            )
            .heightIn(min = 84.dp)
            .padding(horizontal = AppSpacing.compactCardPadding, vertical = AppSpacing.sectionGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Box(
            modifier = Modifier.size(42.dp)
                .background(LocalSilverBpColors.current.metricContainer(tint), MaterialTheme.shapes.small),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val scale = LocalDensity.current.fontScale
            val stack = maxWidth < 210.dp * scale || (categoryText?.length ?: 0) > 12 || timeText.length > 5
            val value: @Composable () -> Unit = {
                Text(
                    listOfNotNull(typeLabel, contextText).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                    Text(
                        valueText,
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.alignByBaseline(),
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 27.sp),
                    )
                    if (unitText.isNotEmpty()) {
                        Text(
                            unitText,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                }
            }
            val metadata: @Composable () -> Unit = {
                Text(timeText, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                if (categoryText != null && status != null) {
                    ReadingStatusLabel(categoryText, status, pill = true)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                if (stack) {
                    value()
                    FlowRow(
                        itemVerticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    ) { metadata() }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
                    ) {
                        Column(Modifier.weight(1f)) { value() }
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
                        ) { metadata() }
                    }
                }
                if (details != null) Text(details, style = MaterialTheme.typography.bodyMedium)
                if (!note.isNullOrBlank()) {
                    Text(note, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = null, tint = colors.onSurfaceVariant)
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
    inSession: Boolean = false,
    showDate: Boolean = false,
) {
    val cat = classify(reading.systolic, reading.diastolic, guideline)
    val fmt = remember(showDate) {
        DateTimeFormatter.ofPattern(if (showDate) "yyyy-MM-dd HH:mm" else "HH:mm", Locale.TAIWAN)
            .withZone(java.time.ZoneId.systemDefault())
    }
    val pulseText = reading.pulse?.let { stringResource(R.string.history_reading_pulse, it) }
    TimelineRecordRow(
        icon = Icons.Filled.Favorite,
        tint = MetricAccent.Bp,
        typeLabel = if (inSession && reading.measurementSequence != null) {
            stringResource(R.string.bp_session_history_sequence, reading.measurementSequence)
        } else stringResource(R.string.combined_section_bp),
        valueText = "${reading.systolic} / ${reading.diastolic}",
        unitText = "",
        categoryText = categoryLabel(cat),
        status = statusFor(cat),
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
        status = statusFor(cat),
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
        status = null,
        contextText = null,
        timeText = fmt.format(reading.timestamp),
        note = if (showNote) reading.note else null,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** Weight value to one decimal (already in the reading's display unit). */
private fun formatWeightValue(value: Double): String = "%.1f".format(value)
