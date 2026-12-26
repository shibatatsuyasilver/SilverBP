package com.silverbp.android.ui.exercise

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.analytics.WorkoutBpComparison
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpStats
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.drawChartLine
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

@Composable
internal fun WorkoutBpInsightsScreen(
    onBack: () -> Unit,
    onMeasureBp: () -> Unit,
    vm: WorkoutBpInsightsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.bpworkout_insights_title),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(AppSpacing.touchTarget)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                WorkoutBpInsightsState.Loading -> Text(
                    stringResource(R.string.loading_readings),
                    modifier = Modifier.align(Alignment.Center),
                )
                WorkoutBpInsightsState.Error -> StandardCard(Modifier.padding(AppSpacing.screenH)) {
                    Text(stringResource(R.string.bpworkout_insights_error))
                    ExpressiveSecondaryButton(stringResource(R.string.retry), vm::retry)
                }
                is WorkoutBpInsightsState.Ready ->
                    WorkoutBpReport(current, vm::setRange, vm::setKind) { editing = it.key }
            }
        }
    }
    // Keep the selected workout across navigation to BP capture and refresh its data on return.
    editing?.let { key ->
        val report = (state as? WorkoutBpInsightsState.Ready)?.insights
        report?.comparisons?.firstOrNull { it.key == key }?.let {
            SavedWorkoutBpPairingSheet(it.workout, onMeasureBp, onDismiss = { editing = null })
        }
    }
}

private val WorkoutBpComparison.key get() = "${workout.sessionType}:${workout.id}"

@Composable
private fun WorkoutBpReport(
    state: WorkoutBpInsightsState.Ready,
    onRange: (ExerciseRange) -> Unit,
    onKind: (String?) -> Unit,
    onEdit: (WorkoutBpComparison) -> Unit,
) {
    val report = state.insights
    val stats = report.totals
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val date = remember(locale, zone) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale).withZone(zone)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        item { WorkoutFilters(state.range, state.kindRaw, onRange, onKind) }
        if (stats.totalCount == 0) {
            item {
                StandardCard(title = stringResource(R.string.bpworkout_insights_empty)) {
                    PairingHint()
                }
            }
        } else {
            item { WorkoutKpis(stats) }
            item {
                Text(
                    stringResource(R.string.bpworkout_insights_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (report.trend.size > 1) {
                item { DeltaTrend(report.trend, stats, date) }
            } else if (report.trend.size == 1) {
                item { Text(stringResource(R.string.bpworkout_insights_trend_hint)) }
            }
            if (state.kindRaw == null) {
                item {
                    StandardCard(title = stringResource(R.string.bpworkout_insights_by_kind)) {
                        report.byKind.entries.forEachIndexed { index, (kind, group) ->
                            if (index > 0) HorizontalDivider()
                            Text(workoutLabel(kind), style = MaterialTheme.typography.titleMedium)
                            Text(pairCount(group), style = MaterialTheme.typography.bodyMedium)
                            if (group.pairedCount > 0) {
                                Text(averageDelta(group), style = MaterialTheme.typography.titleMedium)
                                AverageReadings(group)
                            }
                        }
                    }
                }
            }
            item {
                Text(stringResource(R.string.bpworkout_insights_workouts), style = MaterialTheme.typography.titleLarge)
            }
            items(report.comparisons, key = { it.key }) { comparison ->
                val workout = comparison.workout
                StandardCard(title = workoutLabel(workout.kindRaw)) {
                    Text(date.format(workout.startedAt), style = MaterialTheme.typography.bodyMedium)
                    WorkoutBpComparisonContent(comparison, onEdit = { onEdit(comparison) })
                }
            }
        }
    }
}

@Composable
private fun workoutLabel(raw: String?): String = stringResource(
    when (raw) {
        null -> R.string.bpworkout_insights_all_types
        "strength" -> R.string.hub_pick_strength
        else -> labelResForKind(ActivityKind.fromRaw(raw))
    },
)

@Composable
private fun WorkoutFilters(
    range: ExerciseRange,
    kindRaw: String?,
    onRange: (ExerciseRange) -> Unit,
    onKind: (String?) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            ExerciseRange.entries.forEach { period ->
                val label = when (period) {
                    ExerciseRange.Last7 -> R.string.exercise_range_7d
                    ExerciseRange.Last30 -> R.string.exercise_range_30d
                    ExerciseRange.Last90 -> R.string.exercise_range_90d
                    ExerciseRange.All -> R.string.exercise_range_all
                }
                ExpressiveFilterChip(stringResource(label), period == range, { onRange(period) })
            }
        }
        Box {
            ExpressiveSecondaryButton(
                text = workoutLabel(kindRaw),
                icon = Icons.Filled.ArrowDropDown,
                onClick = { expanded = true },
                fillWidth = true,
            )
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val kinds = listOf(null, "strength") + ActivityKind.entries.map { it.raw }
                kinds.forEach { kind ->
                    DropdownMenuItem(
                        modifier = Modifier.heightIn(min = AppSpacing.touchTarget).semantics { selected = kindRaw == kind },
                        leadingIcon = { RadioButton(selected = kindRaw == kind, onClick = null) },
                        text = { Text(workoutLabel(kind)) },
                        onClick = {
                            expanded = false
                            onKind(kind)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun pairCount(stats: WorkoutBpStats) =
    stringResource(R.string.bpworkout_insights_paired, stats.pairedCount, stats.totalCount)

@Composable
private fun averageDelta(stats: WorkoutBpStats): String {
    // Tiny negative differences should round to zero without a misleading minus sign.
    fun rounded(value: Double?) = requireNotNull(value).let { if (abs(it) < 0.05) 0.0 else it }
    return stringResource(
        R.string.bpworkout_insights_delta,
        rounded(stats.averageDeltaSystolic), rounded(stats.averageDeltaDiastolic),
    )
}

@Composable
private fun AverageReadings(stats: WorkoutBpStats) {
    Text(
        stringResource(
            R.string.bpworkout_insights_before,
            requireNotNull(stats.averagePreSystolic), requireNotNull(stats.averagePreDiastolic),
        ),
    )
    Text(
        stringResource(
            R.string.bpworkout_insights_after,
            requireNotNull(stats.averagePostSystolic), requireNotNull(stats.averagePostDiastolic),
        ),
    )
}

@Composable
private fun PairingHint() {
    Text(stringResource(R.string.bpworkout_insights_how, WorkoutBpComparisonEngine.WINDOW_MINUTES))
}

@Composable
private fun WorkoutKpis(stats: WorkoutBpStats) {
    HeroCard {
        HeroLabel(pairCount(stats))
        if (stats.pairedCount > 0) {
            Text(stringResource(R.string.bpworkout_insights_difference), style = MaterialTheme.typography.bodyMedium)
            Text(averageDelta(stats), style = MaterialTheme.typography.headlineLarge)
            AverageReadings(stats)
            Text(
                stringResource(
                    R.string.bpworkout_insights_offsets,
                    requireNotNull(stats.averagePreOffsetMinutes), requireNotNull(stats.averagePostOffsetMinutes),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            PairingHint()
        }
        if (stats.pairedCount < stats.totalCount) {
            Text(
                stringResource(
                    R.string.bpworkout_insights_partial, stats.preOnlyCount, stats.postOnlyCount, stats.unpairedCount,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun DeltaLegend(color: Color, label: String, dashed: Boolean) {
    val surface = MaterialTheme.colorScheme.surface
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        Canvas(Modifier.size(32.dp, 16.dp)) {
            val inset = 5.dp.toPx()
            drawChartLine(listOf(Offset(inset, center.y), Offset(size.width - inset, center.y)), color, surface, dashed)
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun DeltaTrend(points: List<WorkoutBpComparison>, stats: WorkoutBpStats, date: DateTimeFormatter) {
    val colors = LocalSilverBpColors.current
    val theme = MaterialTheme.colorScheme
    val bounds = listOfNotNull(
        stats.minDeltaSystolic, stats.maxDeltaSystolic, stats.minDeltaDiastolic, stats.maxDeltaDiastolic,
    )
    // Round out to multiples of five and leave room for the curves between markers.
    val limit = ((bounds.maxOf { abs(it) } + 3) / 4).coerceAtLeast(1) * 5
    val range = stringResource(
        R.string.bpworkout_insights_ranges,
        requireNotNull(stats.minDeltaSystolic), requireNotNull(stats.maxDeltaSystolic),
        requireNotNull(stats.minDeltaDiastolic), requireNotNull(stats.maxDeltaDiastolic),
    )
    val period = stringResource(
        R.string.bpworkout_insights_period,
        date.format(points.first().workout.startedAt), date.format(points.last().workout.startedAt),
    )
    StandardCard(title = stringResource(R.string.bpworkout_insights_trend)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
            DeltaLegend(colors.systolic, stringResource(R.string.chart_legend_systolic), dashed = false)
            DeltaLegend(colors.diastolic, stringResource(R.string.chart_legend_diastolic), dashed = true)
        }
        val label = MaterialTheme.typography.labelMedium
        val height = 180.dp
        val measurer = rememberTextMeasurer()
        val shortDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(date.locale).withZone(date.zone)
        val ticks = (points.indices step (points.size / 24).coerceAtLeast(1))
            .plus(points.lastIndex).distinct().associateWith {
                measurer.measure(shortDate.format(points[it].workout.startedAt), label.copy(color = theme.onSurfaceVariant))
            }
        val firstWidth = ticks.getValue(0).size.width
        val lastWidth = ticks.getValue(points.lastIndex).size.width
        val minWidth = with(LocalDensity.current) { (firstWidth + lastWidth).toDp() + AppSpacing.itemGap }
        val tickHeight = with(LocalDensity.current) { ticks.values.maxOf { it.size.height }.toDp() }
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            Column(
                Modifier.height(height),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                listOf(limit, 0, -limit).forEach { Text(it.toString(), style = label) }
            }
            // One equally spaced point per workout, with a fixed scale while scrolling a long series.
            Canvas(
                Modifier.weight(1f).height(height + tickHeight).horizontalScroll(rememberScrollState())
                    .widthIn(min = maxOf(minWidth, 18.dp * points.size.coerceAtMost(400)))
                    .semantics { contentDescription = period },
            ) {
                val zero = height.toPx() / 2f
                val halfHeight = zero - label.lineHeight.toPx() / 2f
                listOf(-1, 0, 1).forEach { tick ->
                    val y = zero + tick * halfHeight
                    drawLine(
                        if (tick == 0) theme.outline else theme.outlineVariant,
                        Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx(),
                    )
                }
                val plotWidth = size.width - (firstWidth + lastWidth) / 2f
                fun x(index: Int) = firstWidth / 2f + plotWidth * index / points.lastIndex
                var nextLeft = 0f
                val gap = AppSpacing.tight.toPx()
                ticks.forEach { (index, tick) ->
                    val left = x(index) - tick.size.width / 2f
                    val end = left + tick.size.width + gap
                    if (index == points.lastIndex || (left >= nextLeft && end <= size.width - lastWidth)) {
                        drawText(tick, topLeft = Offset(left, height.toPx()))
                        nextLeft = end
                    }
                }
                fun series(delta: (WorkoutBpComparison) -> Int?) = points.mapIndexed { index, item ->
                    Offset(x(index), zero - requireNotNull(delta(item)) * halfHeight / limit)
                }
                drawChartLine(series { it.deltaSystolic }, colors.systolic, theme.surface)
                drawChartLine(series { it.deltaDiastolic }, colors.diastolic, theme.surface, dashed = true)
            }
        }
        Text(range, style = MaterialTheme.typography.bodyMedium)
    }
}
