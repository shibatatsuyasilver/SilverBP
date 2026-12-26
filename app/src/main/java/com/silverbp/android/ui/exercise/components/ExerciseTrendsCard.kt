package com.silverbp.android.ui.exercise.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.ExerciseHomeUiState
import com.silverbp.android.ui.exercise.ExerciseRange
import com.silverbp.android.ui.exercise.charts.ContributionCalendar
import com.silverbp.android.ui.exercise.charts.DailyDistanceStackedBarChart
import com.silverbp.android.ui.exercise.charts.KindDistributionDonut
import com.silverbp.android.ui.exercise.charts.PaceLineChart
import com.silverbp.android.ui.exercise.colorForKind
import com.silverbp.android.ui.exercise.labelResForKind
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun ExerciseTrendsCard(
    state: ExerciseHomeUiState,
    onSelectRange: (ExerciseRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    StandardCard(
        modifier = modifier,
        title = stringResource(R.string.exercise_trends_title),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        RangeChips(state.range, onSelectRange)

        StatsRow(state)

        ChartSection(stringResource(R.string.exercise_trends_distance)) {
            DailyDistanceStackedBarChart(
                daily = state.dailyDistanceByKind,
                modifier = Modifier.fillMaxWidth(),
                emptyLabel = stringResource(R.string.exercise_trends_empty),
            )
            KindLegend()
        }
        ChartSection(stringResource(R.string.exercise_trends_pace)) {
            PaceLineChart(
                seriesByKind = state.paceSeriesByKind,
                modifier = Modifier.fillMaxWidth(),
                emptyLabel = stringResource(R.string.exercise_trends_empty),
            )
        }
        ChartSection(stringResource(R.string.exercise_trends_kind)) {
            KindDistributionDonut(
                counts = state.kindCounts,
                modifier = Modifier.fillMaxWidth(),
                emptyLabel = stringResource(R.string.exercise_trends_empty),
            )
        }
        ChartSection(stringResource(R.string.exercise_trends_heatmap)) {
            ContributionCalendar(
                daily = state.dailyDistanceByKind,
                modifier = Modifier.fillMaxWidth(),
                emptyLabel = stringResource(R.string.exercise_trends_empty),
            )
            KindLegend()
        }
    }
}

@Composable
private fun RangeChips(current: ExerciseRange, onSelect: (ExerciseRange) -> Unit) {
    val pairs = listOf(
        ExerciseRange.Last7 to stringResource(R.string.exercise_range_7d),
        ExerciseRange.Last30 to stringResource(R.string.exercise_range_30d),
        ExerciseRange.Last90 to stringResource(R.string.exercise_range_90d),
        ExerciseRange.All to stringResource(R.string.exercise_range_all),
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        pairs.forEach { (r, label) ->
            ExpressiveFilterChip(
                selected = current == r,
                onClick = { onSelect(r) },
                label = label,
            )
        }
    }
}

@Composable
private fun StatsRow(state: ExerciseHomeUiState) {
    val metrics = listOf(
        stringResource(R.string.exercise_total_distance) to ExerciseMath.formatDistance(state.totalDistanceMeters),
        stringResource(R.string.exercise_total_duration) to ExerciseMath.formatDuration(state.totalDurationMillis),
        stringResource(R.string.exercise_session_count) to state.sessionCount.toString(),
        stringResource(R.string.exercise_week_steps) to state.weekStepCount.toString(),
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.4f) 1 else 2,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        metrics.forEach { (label, value) ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                    .padding(AppSpacing.sectionGap),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun KindLegend() {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ActivityKind.entries.forEach { kind ->
            LegendDot(
                color = colorForKind(kind),
                label = stringResource(labelResForKind(kind)),
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        Spacer(Modifier.size(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ChartSection(title: String, content: @Composable () -> Unit) {
    HorizontalDivider()
    Text(title, style = MaterialTheme.typography.titleMedium)
    content()
}
