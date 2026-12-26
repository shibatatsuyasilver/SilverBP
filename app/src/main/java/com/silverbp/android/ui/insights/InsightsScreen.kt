package com.silverbp.android.ui.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.insights.charts.DaypartCategoryHeatmap
import com.silverbp.android.ui.insights.charts.DistributionDonut
import com.silverbp.android.ui.insights.charts.MultiMemberDistribution
import com.silverbp.android.ui.insights.charts.MultiMemberHeatmap
import com.silverbp.android.ui.insights.charts.MultiMemberScatterChart
import com.silverbp.android.ui.insights.charts.MultiMemberTimeSeriesChart
import com.silverbp.android.ui.insights.charts.ScatterChart
import com.silverbp.android.ui.insights.charts.TimeSeriesChart
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun InsightsScreen(
    onOpenReport: () -> Unit = {},
    modifier: Modifier = Modifier,
    vm: InsightsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Compare on with <2 members selected has nothing to overlay/compare — show
    // the hint instead of every chart (roadmap edge case).
    val compareReady = state.compareMode && state.series.size >= 2

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        CompareToggleRow(state.compareMode, vm::setCompareMode)
        if (state.compareMode) {
            CompareMemberChips(state.activeMembers, state.selectedMemberIds, vm::toggleMember)
        }
        StatsCards(state)

        if (state.compareMode && !compareReady) {
            // Compare on but fewer than two selected — single hint replaces the charts.
            CompareHint()
        } else {
            ChartCard(stringResource(R.string.trend_title), unit = stringResource(R.string.mmhg)) {
                if (compareReady) {
                    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        CompareMetricToggle(state.compareMetric, vm::setCompareMetric)
                        MultiMemberTimeSeriesChart(
                            series = state.series,
                            metric = state.compareMetric,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    TimeSeriesChart(readings = state.readings, modifier = Modifier.fillMaxWidth())
                }
            }
            ChartCard(stringResource(R.string.scatter_title)) {
                if (compareReady) {
                    MultiMemberScatterChart(series = state.series, modifier = Modifier.fillMaxWidth())
                } else {
                    ScatterChart(readings = state.readings, guideline = state.guideline, modifier = Modifier.fillMaxWidth())
                }
            }
            ChartCard(stringResource(R.string.distribution_title)) {
                if (compareReady) {
                    MultiMemberDistribution(series = state.series, modifier = Modifier.fillMaxWidth())
                } else {
                    DistributionDonut(distribution = state.distribution, modifier = Modifier.fillMaxWidth())
                }
            }
            ChartCard(stringResource(R.string.heatmap_title)) {
                if (compareReady) {
                    MultiMemberHeatmap(series = state.series, modifier = Modifier.fillMaxWidth())
                } else {
                    DaypartCategoryHeatmap(counts = state.daypartCategory, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        ExpressiveSecondaryButton(
            text = stringResource(R.string.report_screen_title),
            onClick = onOpenReport,
            icon = Icons.Filled.Description,
            modifier = Modifier.padding(horizontal = AppSpacing.screenH),
            fillWidth = true,
        )
        Spacer(Modifier.height(AppSpacing.fabClearance))
    }
}

@Composable
private fun CompareToggleRow(compareMode: Boolean, onChange: (Boolean) -> Unit) {
    // Whole row is one toggleable unit so TalkBack announces "Compare members,
    // switch, on/off" rather than an unlabeled control (audit M31 class).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = compareMode, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = AppSpacing.touchTarget)
            .padding(horizontal = AppSpacing.screenH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Group, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.size(AppSpacing.itemGap))
        Text(
            stringResource(R.string.compare_members_toggle),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = compareMode, onCheckedChange = null)
    }
}

@Composable
private fun CompareMemberChips(
    members: List<ActiveMember>,
    selected: Set<java.util.UUID>,
    onToggle: (java.util.UUID) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.screenH),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        members.forEach { member ->
            val name = member.name.ifBlank { stringResource(R.string.member_me) }
            ExpressiveFilterChip(
                label = name,
                selected = member.id in selected,
                onClick = { onToggle(member.id) },
                leadingDotColor = member.color,
            )
        }
    }
}

@Composable
private fun CompareMetricToggle(metric: TrendMetric, onSelect: (TrendMetric) -> Unit) {
    val options = listOf(
        TrendMetric.Systolic to stringResource(R.string.compare_metric_systolic),
        TrendMetric.Diastolic to stringResource(R.string.compare_metric_diastolic),
    )
    val selectedIndex = options.indexOfFirst { it.first == metric }.coerceAtLeast(0)
    SegmentedControl(
        options = options.map { it.second },
        selectedIndex = selectedIndex,
        onSelect = { onSelect(options[it].first) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CompareHint() {
    StandardCard(modifier = Modifier.padding(horizontal = AppSpacing.screenH)) {
        Text(
            stringResource(R.string.compare_select_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatsCards(state: InsightsUiState) {
    if (state.compareMode) {
        // Compare mode: one compact row per member (colour dot + name + mean
        // SBP/DBP). The single mean/SD/ARV row and the morning-surge card are
        // single-member-only. Hidden entirely until ≥2 members are selected so
        // it tracks the chart area (the hint covers that state below).
        if (state.series.size >= 2) {
            StandardCard(
                modifier = Modifier.padding(horizontal = AppSpacing.screenH),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                state.series.forEachIndexed { index, member ->
                    if (index > 0) HorizontalDivider()
                    CompareStatRow(member)
                }
            }
        }
        return
    }
    InsightSummary(
        InsightStat(
            label = stringResource(R.string.insights_stat_mean),
            value = "${state.meanSystolic.toInt()}/${state.meanDiastolic.toInt()}",
            weight = 1.45f,
        ),
        InsightStat(stringResource(R.string.sd), "%.1f".format(state.sdSystolic)),
        InsightStat(stringResource(R.string.arv), "%.1f".format(state.arvSystolic)),
    )
    if (state.morningSurge != null) {
        val surgeColor = if (state.morningSurge >= 35) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        StandardCard(
            modifier = Modifier.padding(horizontal = AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            Text(
                stringResource(R.string.morning_surge),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "%.1f mmHg".format(state.morningSurge),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = surgeColor,
            )
        }
    }
}

@Composable
private fun CompareStatRow(member: MemberSeries) {
    val name = member.name.ifBlank { stringResource(R.string.member_me) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        ColorDot(member.color)
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(
            stringResource(
                R.string.compare_stats_mean,
                member.insights.meanSystolic.toInt(),
                member.insights.meanDiastolic.toInt(),
            ),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Member identity swatch. Names always accompany the dot (never colour-only). */
@Composable
private fun ColorDot(color: Color) {
    Canvas(Modifier.size(10.dp)) { drawCircle(color) }
}
