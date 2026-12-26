package com.silverbp.android.ui.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.GlucoseCategory
import com.silverbp.android.core.GlucoseClassifier
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.formatGlucoseValue
import com.silverbp.android.ui.components.glucoseCategoryLabel
import com.silverbp.android.ui.components.glucoseColorFor
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.insights.charts.ReadingPlot
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

/**
 * Member-scoped glucose insights, the BP [InsightsScreen] sibling. Range chips
 * (7/30/90/All) drive a glucose trend chart (values over time, points coloured by
 * the reading's category) plus headline stats (fasting / after-meal means, low
 * events) and a timing-distribution chart. Single-member only this phase (see
 * [GlucoseInsightsViewModel]).
 */
@Composable
fun GlucoseInsightsScreen(
    modifier: Modifier = Modifier,
    vm: GlucoseInsightsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Spacer(Modifier.height(AppSpacing.itemGap))
        GlucoseStatsCards(state)

        ChartCard(stringResource(R.string.glucose_trend_title), unit = glucoseUnitLabel(state.unit)) {
            GlucoseTrendChart(
                readings = state.readings,
                unit = state.unit,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ChartCard(stringResource(R.string.glucose_context_distribution_title)) {
            ContextDistributionBars(
                distribution = state.contextDistribution,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Medical disclaimer (mirrors the BP flow; glucose is not a medical device).
        Text(
            stringResource(R.string.glucose_disclaimer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = AppSpacing.screenH),
        )
        Spacer(Modifier.height(AppSpacing.fabClearance))
    }
}

@Composable
private fun GlucoseStatsCards(state: GlucoseInsightsUiState) {
    val unitLabel = glucoseUnitLabel(state.unit)
    InsightSummary(
        InsightStat(
            label = stringResource(R.string.glucose_avg_fasting),
            value = state.fastingMeanMgdl?.let { formatGlucoseValue(it, state.unit) } ?: "—",
            caption = state.fastingMeanMgdl?.let { unitLabel },
        ),
        InsightStat(
            label = stringResource(R.string.glucose_avg_post_meal),
            value = state.afterMealMeanMgdl?.let { formatGlucoseValue(it, state.unit) } ?: "—",
            caption = state.afterMealMeanMgdl?.let { unitLabel },
        ),
        InsightStat(stringResource(R.string.glucose_low_events), state.lowEventCount.toString()),
    )
}

/**
 * Glucose trend: a smooth value-over-time line with each reading drawn as a
 * category-coloured point. The x-axis spans the range-filtered readings in time
 * order, and the y-axis auto-scales to the data.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlucoseTrendChart(
    readings: List<GlucoseReading>,
    unit: GlucoseUnit,
    modifier: Modifier = Modifier,
) {
    if (readings.size < 2) {
        EmptyGlucoseChart(stringResource(R.string.glucose_insights_empty), modifier.height(220.dp))
        return
    }
    val classifier = GlucoseClassifier()
    // Plot values in the user's preferred unit so the y-axis ticks read naturally.
    val values = readings.map { it.valueIn(unit) }
    val categories = readings.map { classifier.classify(it.valueMgdl, it.measureContext) }
    val pointColors = categories.map { glucoseColorFor(it) }
    val padding = if (unit == GlucoseUnit.Mmol) 1.0 else 20.0
    val yMin = (values.min() - padding).coerceAtLeast(0.0)
    val yMax = values.max() + padding

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            GlucoseCategory.entries.filter { it in categories }.forEach { cat ->
                ReadingStatusLabel(glucoseCategoryLabel(cat), statusFor(cat), pill = true)
            }
        }
        ReadingPlot(
            values = values,
            first = readings.first().timestamp,
            last = readings.last().timestamp,
            unit = glucoseUnitLabel(unit),
            minimum = yMin,
            maximum = yMax,
            formatTick = { value ->
                val mgdl = if (unit == GlucoseUnit.Mmol) value * GlucoseUnit.MMOL_TO_MGDL else value
                formatGlucoseValue(mgdl, unit)
            },
            height = 180.dp,
            markerColors = pointColors,
        )
    }
}

/**
 * Timing distribution: one labelled horizontal bar per [MeasureContext] present,
 * width proportional to its share. Simpler than a donut and reads clearly on the
 * five contexts; counts always shown beside the label (never colour-only).
 */
@Composable
private fun ContextDistributionBars(
    distribution: Map<MeasureContext, Int>,
    modifier: Modifier = Modifier,
) {
    val total = distribution.values.sum()
    if (total == 0) {
        EmptyGlucoseChart(stringResource(R.string.glucose_insights_empty), modifier.height(120.dp))
        return
    }
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        MeasureContext.entries.forEach { context ->
            val n = distribution[context] ?: 0
            if (n == 0) return@forEach
            val fraction = n.toFloat() / total
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                Text(
                    measureContextLabel(context),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Box(modifier = Modifier.weight(1.6f).height(12.dp).clip(PillShape).background(trackColor)) {
                    Box(Modifier.fillMaxWidth(fraction).height(12.dp).background(barColor, PillShape))
                }
                Text(
                    "$n (${(fraction * 100).toInt()}%)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun EmptyGlucoseChart(label: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
