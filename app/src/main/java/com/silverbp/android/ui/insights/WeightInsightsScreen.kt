package com.silverbp.android.ui.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.WeightGuideline
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightRepository
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.core.time.localDayFlow
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.components.weightCategoryLabel
import com.silverbp.android.ui.history.DataRangeFilterStore
import com.silverbp.android.ui.history.DateRange
import com.silverbp.android.ui.insights.charts.ReadingPlot
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Member-scoped weight insights, the glucose [GlucoseInsightsScreen] sibling. Range
 * chips (7/30/90/All) drive a weight trend chart (canonical kg over time, rendered
 * in the user's [WeightUnit], with the member's target weight as a dashed guide
 * line) plus a summary card: latest weight, the change across the range, and the
 * latest BMI + Asia-Pacific category. Single-member
 * only this phase (compare mode is out of scope — see [WeightInsightsViewModel]).
 */
@Composable
fun WeightInsightsScreen(
    modifier: Modifier = Modifier,
    vm: WeightInsightsViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Spacer(Modifier.height(AppSpacing.itemGap))
        WeightSummaryCards(state)

        ChartCard(stringResource(R.string.weight_trend_title), unit = weightUnitLabel(state.unit)) {
            WeightTrendChart(
                readings = state.readings,
                unit = state.unit,
                targetKg = state.targetWeightKg,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(AppSpacing.fabClearance))
    }
}

/**
 * Three headline stats: latest weight, the across-range change (signed), and the
 * latest BMI + category. BMI is null until both a reading and the member's height
 * exist, so its chip falls back to the em-dash like the glucose stats.
 */
@Composable
private fun WeightSummaryCards(state: WeightInsightsUiState) {
    val unitLabel = weightUnitLabel(state.unit)
    val category = state.latestBmi?.let { WeightGuideline.classify(it) }
    InsightSummary(
        InsightStat(
            label = stringResource(R.string.weight_summary_latest),
            value = state.latestKg?.let { formatWeightValue(it, state.unit) } ?: "—",
            caption = state.latestKg?.let { unitLabel },
        ),
        InsightStat(
            label = stringResource(R.string.weight_summary_change),
            value = state.changeKg?.let { formatWeightChange(it, state.unit) } ?: "—",
            caption = state.changeKg?.let { unitLabel },
        ),
        InsightStat(
            label = stringResource(R.string.weight_bmi_label),
            value = state.latestBmi?.let { "%.1f".format(it) } ?: "—",
            caption = category?.let { weightCategoryLabel(it) },
            status = category?.let { statusFor(it) },
        ),
    )
}

/**
 * Weight trend: a smooth value-over-time line, values plotted in the user's
 * [unit] so the y-axis ticks read naturally. The member's target weight (if set)
 * is drawn as a dashed horizontal guide line.
 */
@Composable
private fun WeightTrendChart(
    readings: List<WeightReading>,
    unit: WeightUnit,
    targetKg: Double?,
    modifier: Modifier = Modifier,
) {
    if (readings.size < 2) {
        EmptyWeightChart(stringResource(R.string.weight_no_data), modifier.height(220.dp))
        return
    }
    // Plot values in the user's preferred unit so the y-axis ticks read naturally.
    val values = readings.map { it.valueIn(unit) }
    val target = targetKg?.let { kgToUnit(it, unit) }
    val padding = if (unit == WeightUnit.Kg) 1.0 else 2.0
    // Fold the target into the y-extent so the guide line is always on-canvas.
    val lo = (listOfNotNull(values.min(), target).min() - padding).coerceAtLeast(0.0)
    val hi = listOfNotNull(values.max(), target).max() + padding
    val unitLabel = weightUnitLabel(unit)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        if (target != null) {
            val colors = LocalSilverBpColors.current
            Row(
                modifier = Modifier.background(colors.cautionContainer, PillShape)
                    .padding(horizontal = AppSpacing.itemGap, vertical = AppSpacing.tight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                Canvas(Modifier.size(26.dp, 12.dp)) {
                    drawLine(
                        colors.caution,
                        Offset(0f, center.y), Offset(size.width, center.y),
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())),
                    )
                }
                Text(
                    "${stringResource(R.string.weight_target_label)} ${"%.1f".format(target)} $unitLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.caution,
                )
            }
        }
        ReadingPlot(
            values = values,
            first = readings.first().timestamp,
            last = readings.last().timestamp,
            unit = unitLabel,
            minimum = lo,
            maximum = hi,
            formatTick = { "%.1f".format(it) },
            height = 252.dp,
            target = target,
        )
    }
}

@Composable
private fun EmptyWeightChart(label: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ============================================================
// Display helpers (mirror the Today card / history formatting).
// ============================================================

/** Localized unit label (公斤 / 磅) for a [WeightUnit]. */
@Composable
private fun weightUnitLabel(unit: WeightUnit): String = stringResource(
    when (unit) {
        WeightUnit.Kg -> R.string.weight_unit_kg
        WeightUnit.Lb -> R.string.weight_unit_lb
    },
)

/** Canonical kg → a value in [unit] (kg passes through; lb converts). */
private fun kgToUnit(kg: Double, unit: WeightUnit): Double = when (unit) {
    WeightUnit.Kg -> kg
    WeightUnit.Lb -> WeightUnit.kgToLb(kg)
}

/** A canonical-kg value formatted to one decimal in [unit] (both read naturally). */
private fun formatWeightValue(valueKg: Double, unit: WeightUnit): String =
    "%.1f".format(kgToUnit(valueKg, unit))

/** Signed across-range change, formatted in [unit] with an explicit + for gains. */
private fun formatWeightChange(changeKg: Double, unit: WeightUnit): String {
    val v = kgToUnit(changeKg, unit)
    val sign = if (v > 0) "+" else if (v < 0) "−" else ""
    return "$sign${"%.1f".format(kotlin.math.abs(v))}"
}

// ============================================================
// ViewModel + pure analytics
// ============================================================

/**
 * Weight analytics state for [WeightInsightsScreen]. Single-member only this phase.
 * Uses the shared [DateRange] filter (連動 with 紀錄) for the date-range chips. [readings] is
 * range-filtered + time-sorted for the trend chart; all weights are canonical kg
 * and the screen renders them in [unit]. [latestBmi] / [targetWeightKg] derive
 * from the member's profile (height / target), so both are null until set.
 */
data class WeightInsightsUiState(
    val range: DateRange = DateRange.All,
    val readings: List<WeightReading> = emptyList(),
    /** Latest in-range weight (kg), or null when the range is empty. */
    val latestKg: Double? = null,
    /** Latest minus earliest in-range weight (kg); null with fewer than two readings. */
    val changeKg: Double? = null,
    /** BMI of the latest in-range reading; null when height is missing/invalid. */
    val latestBmi: Double? = null,
    /** Member's target weight (kg) for the chart guide line; null when unset. */
    val targetWeightKg: Double? = null,
    val unit: WeightUnit = WeightUnit.Kg,
    val isLoading: Boolean = true,
    val error: Boolean = false,
)

/**
 * Member-scoped weight insights, the glucose [GlucoseInsightsViewModel] sibling.
 * Follows the selected member ([CurrentMemberStore]) and the shared [DateRange] filter.
 *
 * **Compare mode is out of scope this phase** (per the Phase 5 contract): weight's
 * BMI/category is a per-member concern keyed on the member's height, and a faithful
 * multi-member overlay would have to reconcile per-member heights/targets, so
 * single-member is the shipped behaviour; the member switcher still scopes the view.
 *
 * The member's height (for BMI) and target weight (for the chart guide) are re-read
 * off the member row whenever the selection changes (mirrors [TodayViewModel]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeightInsightsViewModel(
    private val repo: WeightRepository = ServiceLocator.weightRepository,
    private val members: MemberRepository = ServiceLocator.memberRepository,
    private val currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore,
    private val settings: UserSettingsRepository = ServiceLocator.userSettings,
    private val rangeStore: DataRangeFilterStore = ServiceLocator.dataRangeFilterStore,
) : ViewModel() {

    // Date range shared with 紀錄 + the other 分析 screens via [DataRangeFilterStore].
    private val unitFlow = settings.flow.map { WeightUnit.fromRaw(it.weightUnit) }

    // Readings paired with the member's profile (height for BMI, target for the
    // guide line), re-resolved per member selection like TodayViewModel.
    private val memberWeightFlow = currentMember.flow.flatMapLatest { id ->
        repo.observeAll(id).map { all ->
            val member = runCatching { members.findById(UUID.fromString(id)) }.getOrNull()
            Triple(all, member?.heightCm, member?.targetWeightKg)
        }
    }

    val state: StateFlow<WeightInsightsUiState> = combine(
        memberWeightFlow,
        rangeStore.range,
        unitFlow,
        localDayFlow(),
    ) { (all, heightCm, targetKg), range, unit, today ->
        val summary = computeWeightInsights(all, range, heightCm, today)
        WeightInsightsUiState(
            range = range,
            readings = summary.readings,
            latestKg = summary.latestKg,
            changeKg = summary.changeKg,
            latestBmi = summary.latestBmi,
            targetWeightKg = targetKg,
            unit = unit,
            isLoading = false,
        )
    }
        .catch { emit(WeightInsightsUiState(isLoading = false, error = true)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WeightInsightsUiState())

    fun setRange(r: DateRange) { rangeStore.set(r) }
}

/** Pure weight analytics, mirroring [computeGlucoseInsights]. No Android deps. */
data class WeightSummary(
    val readings: List<WeightReading> = emptyList(),
    val latestKg: Double? = null,
    val changeKg: Double? = null,
    val latestBmi: Double? = null,
)

fun computeWeightInsights(
    all: List<WeightReading>,
    range: DateRange,
    heightCm: Int?,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): WeightSummary {
    val window = range.window(today, zone)
    val filtered = all.filter { it.timestamp in window }
        .sortedBy { it.timestamp }
    val first = filtered.firstOrNull()?.valueKg
    val latest = filtered.lastOrNull()?.valueKg
    return WeightSummary(
        readings = filtered,
        latestKg = latest,
        changeKg = if (filtered.size >= 2 && first != null && latest != null) latest - first else null,
        latestBmi = latest?.let { WeightGuideline.bmi(it, heightCm) },
    )
}
