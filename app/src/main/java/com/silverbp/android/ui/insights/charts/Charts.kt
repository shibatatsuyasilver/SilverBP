package com.silverbp.android.ui.insights.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.categoryLabel
import com.silverbp.android.ui.components.categoryShortLabel
import com.silverbp.android.ui.components.classify
import com.silverbp.android.ui.components.colorFor
import com.silverbp.android.ui.components.drawChartLine
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.insights.MemberSeries
import com.silverbp.android.ui.insights.TrendMetric
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.DayOfWeek
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimeSeriesChart(readings: List<BpReading>, modifier: Modifier = Modifier) {
    if (readings.size < 2) {
        EmptyChart(stringResource(R.string.chart_no_data_short), modifier.height(220.dp))
        return
    }
    // Average SBP/DBP per weekday (Mon=0 … Sun=6) over the already range-filtered
    // readings: the x-axis is a fixed Mon→Sun and the range chips change the
    // per-weekday averages.
    val zone = ZoneId.systemDefault()
    val sysSum = DoubleArray(7)
    val diaSum = DoubleArray(7)
    val counts = IntArray(7)
    readings.forEach { r ->
        val i = r.timestamp.atZone(zone).dayOfWeek.value - 1
        sysSum[i] += r.systolic
        diaSum[i] += r.diastolic
        counts[i]++
    }
    val present = (0..6).filter { counts[it] > 0 }
    val sysAvg = present.map { sysSum[it] / counts[it] }
    val diaAvg = present.map { diaSum[it] / counts[it] }
    val colors = LocalSilverBpColors.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            LineKey(colors.systolic, stringResource(R.string.chart_legend_systolic), dashed = false)
            LineKey(colors.diastolic, stringResource(R.string.chart_legend_diastolic), dashed = true)
        }
        WeekdayPlot(
            listOf(
                WeekdayLine(present, sysAvg, colors.systolic, stringResource(R.string.chart_legend_systolic)),
                WeekdayLine(present, diaAvg, colors.diastolic, stringResource(R.string.chart_legend_diastolic), dashed = true),
            ),
        )
    }
}

@Composable
private fun LineKey(color: Color, label: String, dashed: Boolean) {
    val fill = MaterialTheme.colorScheme.surface
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        Canvas(Modifier.size(32.dp, 16.dp)) {
            val inset = 5.dp.toPx()
            drawChartLine(listOf(Offset(inset, center.y), Offset(size.width - inset, center.y)), color, fill, dashed)
        }
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

private data class WeekdayLine(
    val days: List<Int>,
    val averages: List<Double>,
    val color: Color,
    val label: String,
    val dashed: Boolean = false,
)

/** Reserve one full weekday label per column, even at large font scales. */
@Composable
private fun WeekdayPlot(lines: List<WeekdayLine>) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val days = DayOfWeek.values().map { it.getDisplayName(java.time.format.TextStyle.SHORT, locale) }
    val labels = days.map { measurer.measure(it, style) }
    // Start and end at readable multiples while keeping every series in view.
    val values = lines.flatMap { it.averages }
    val yMin = floor((values.min() - 10) / 10).toInt() * 10
    val step = ceil((values.max() + 10 - yMin) / 20).toInt() * 5
    val yMax = yMin + step * 4
    val ticks = (0..4).map { measurer.measure((yMax - it * step).toString(), style) }
    val gutter = ticks.maxOf { it.size.width }
    val minWidth = with(LocalDensity.current) {
        gutter.toDp() + AppSpacing.itemGap + (labels.maxOf { it.size.width }.toDp() + AppSpacing.tight) * labels.size
    }
    val unit = stringResource(R.string.mmhg)
    val description = lines.joinToString(" · ") { line ->
        line.label + " ($unit) " + line.days.mapIndexed { index, day ->
            "${days[day]} ${"%.1f".format(locale, line.averages[index])}"
        }.joinToString(", ")
    }
    Canvas(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .widthIn(min = minWidth)
            .height(220.dp)
            .semantics { contentDescription = description },
    ) {
        val gap = AppSpacing.itemGap.toPx()
        val left = gutter + gap
        val top = ticks.maxOf { it.size.height } / 2f
        val plotH = (size.height - top * 2 - labels.maxOf { it.size.height } - gap).coerceAtLeast(1f)
        fun xOf(day: Int) = left + (day + 0.5f) * (size.width - left) / labels.size
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        ticks.forEachIndexed { index, tick ->
            val y = top + plotH * index / 4f
            drawLine(colors.outlineVariant, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx(), pathEffect = dash)
            drawText(tick, topLeft = Offset(gutter.toFloat() - tick.size.width, y - tick.size.height / 2f))
        }
        labels.forEachIndexed { day, layout ->
            drawText(layout, topLeft = Offset(xOf(day) - layout.size.width / 2f, 2 * top + plotH + gap))
        }
        lines.forEach { line ->
            val points = line.days.mapIndexed { index, day ->
                Offset(xOf(day), top + mapY(line.averages[index], yMin, yMax, plotH))
            }
            drawChartLine(points, line.color, colors.surface, line.dashed)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScatterChart(
    readings: List<BpReading>,
    guideline: HypertensionGuideline,
    modifier: Modifier = Modifier,
) {
    if (readings.size < 5) {
        EmptyChart(stringResource(R.string.chart_need_5), modifier.height(220.dp))
        return
    }
    // Per-reading category colour, precomputed in composable scope (colorFor is a
    // @Composable and can't run inside the Canvas DrawScope).
    val pointColors = readings.map { colorFor(classify(it.systolic, it.diastolic, guideline)) }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            BpCategory.entries.forEach { cat -> ReadingStatusLabel(categoryLabel(cat), statusFor(cat)) }
        }
        ScatterPlot(readings, pointColors)
    }
}

@Composable
private fun ScatterPlot(readings: List<BpReading>, pointColors: List<Color>) {
    // Axes follow the actual data (padded) so hypertensive-crisis readings
    // (systolic > 190, common for elderly users) don't fall off-canvas.
    val xs = readings.map { it.diastolic }
    val ys = readings.map { it.systolic }
    // Widen the diastolic axis so the 60 / 80 / 100 ticks always show, while
    // still expanding past them for outliers.
    val xMin = minOf(xs.min() - 5, 55).coerceAtLeast(30)
    val xMax = maxOf(xs.max() + 5, 105).coerceAtMost(170)
    val yMin = (ys.min() - 10).coerceAtLeast(40)
    val yMax = (ys.max() + 10).coerceAtMost(270)

    val measurer = rememberTextMeasurer()
    val tickStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val unit = stringResource(R.string.mmhg)
    val sysTitle = "${stringResource(R.string.chart_legend_systolic)} $unit"
    val diaTitle = "${stringResource(R.string.chart_legend_diastolic)} $unit"
    val tick = measurer.measure("100", tickStyle).size
    val plotHeight = 180.dp + with(LocalDensity.current) { tick.height.toDp() * 2 }
    Text(sysTitle, style = tickStyle, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.End)
    val count = stringResource(R.string.report_range_count, readings.size)
    val description = "$count · $sysTitle ${ys.min()}–${ys.max()} · $diaTitle ${xs.min()}–${xs.max()}"
    Canvas(modifier = Modifier.fillMaxWidth().height(plotHeight).semantics { contentDescription = description }) {
        val gap = AppSpacing.tight.toPx()
        val plotL = tick.width / 2f
        val plotR = (size.width - tick.width - gap).coerceAtLeast(plotL + 1f)
        val plotT = tick.height / 2f
        val plotB = (size.height - tick.height - gap - plotT).coerceAtLeast(plotT + 1f)
        fun px(d: Int) = plotL + (d - xMin).toFloat() / (xMax - xMin) * (plotR - plotL)
        fun py(s: Int) = plotB - (s - yMin).toFloat() / (yMax - yMin) * (plotB - plotT)

        // Keep every gridline but skip labels that would collide at larger font scales.
        var nextBottom = size.height
        for (ty in ((yMin + 24) / 25 * 25)..yMax step 25) {
            val yy = py(ty)
            drawLine(grid, Offset(plotL, yy), Offset(plotR, yy), strokeWidth = 1.dp.toPx())
            if (yy + tick.height / 2f <= nextBottom) {
                val layout = measurer.measure(ty.toString(), tickStyle)
                nextBottom = yy - layout.size.height / 2f
                drawText(layout, topLeft = Offset(plotR + gap, nextBottom))
            }
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(gap, gap))
        var nextLeft = 0f
        for (tx in ((xMin + 19) / 20 * 20)..xMax step 20) {
            val xx = px(tx)
            drawLine(grid, Offset(xx, plotT), Offset(xx, plotB), strokeWidth = 1.dp.toPx(), pathEffect = dash)
            val layout = measurer.measure(tx.toString(), tickStyle)
            val left = xx - layout.size.width / 2f
            if (left >= nextLeft) {
                drawText(layout, topLeft = Offset(left, size.height - tick.height))
                nextLeft = left + layout.size.width + gap
            }
        }
        readings.forEachIndexed { index, reading ->
            drawCircle(pointColors[index], 3.dp.toPx(), Offset(px(reading.diastolic), py(reading.systolic)))
        }
    }
    Text(diaTitle, style = tickStyle)
}

@Composable
fun DistributionDonut(distribution: Map<BpCategory, Int>, modifier: Modifier = Modifier) {
    val total = distribution.values.sum().toFloat()
    if (total == 0f) {
        EmptyChart(stringResource(R.string.chart_no_data), modifier.height(180.dp))
        return
    }
    val order = BpCategory.entries.map { it to colorFor(it) }
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Canvas(modifier = Modifier.size(120.dp).padding(AppSpacing.sectionGap)) {
            var startAngle = -90f
            order.forEach { (cat, color) ->
                val n = distribution[cat] ?: 0
                if (n == 0) return@forEach
                val sweep = 360f * n / total
                drawArc(
                    color = color,
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(0f, 0f),
                    size = androidx.compose.ui.geometry.Size(size.minDimension, size.minDimension),
                    style = Stroke(width = size.minDimension * 0.22f),
                )
                startAngle += sweep
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
            BpCategory.entries.forEach { cat ->
                val n = distribution[cat] ?: 0
                if (n == 0) return@forEach
                val pct = (n / total * 100f).toInt()
                ReadingStatusLabel("${categoryLabel(cat)}  $n  ($pct%)", statusFor(cat))
            }
        }
    }
}

/**
 * Morning/Evening × BP-category heatmap. Two rows (早晨 / 傍晚) over the six BP
 * categories; each cell is tinted by [colorFor] and saturates with its reading
 * count. [counts] is precomputed by InsightsViewModel with the user's guideline.
 */
@Composable
fun DaypartCategoryHeatmap(
    counts: Map<Pair<PartOfDay, BpCategory>, Int>,
    modifier: Modifier = Modifier,
) {
    val categories = BpCategory.entries
    val rows = listOf(PartOfDay.Morning, PartOfDay.Evening)
    val maxCount = counts.values.maxOrNull()?.coerceAtLeast(1) ?: 1
    val gap = AppSpacing.tight
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall
    val dayparts = listOf(stringResource(R.string.part_morning), stringResource(R.string.part_evening))
    val density = LocalDensity.current
    val rowLabelWidth = with(density) { dayparts.maxOf { measurer.measure(it, labelStyle).size.width }.toDp() }
    val cellWidth = with(density) {
        val labelWidth = categories.maxOf { measurer.measure(categoryShortLabel(it), labelStyle).size.width }
        val countWidth = measurer.measure(maxCount.toString(), MaterialTheme.typography.titleMedium).size.width
        maxOf(labelWidth, countWidth).toDp() + gap
    }
    val minimumWidth = rowLabelWidth + (cellWidth + gap) * categories.size
    Column(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).widthIn(min = minimumWidth),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        // Column headers: a blank slot above the row labels, then category names.
        Row(modifier = Modifier.widthIn(min = minimumWidth), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Spacer(Modifier.width(rowLabelWidth))
            categories.forEach { cat ->
                Text(
                    categoryShortLabel(cat),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
        rows.forEachIndexed { index, part ->
            Row(
                modifier = Modifier.widthIn(min = minimumWidth),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    dayparts[index],
                    modifier = Modifier.width(rowLabelWidth),
                    style = labelStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                categories.forEach { cat ->
                    val n = counts[part to cat] ?: 0
                    val description = "${dayparts[index]} · ${categoryLabel(cat)} · $n"
                    val alpha = if (n == 0) 0.04f else 0.12f + 0.20f * (n.toFloat() / maxCount)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .semantics { contentDescription = description }
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(colorFor(cat).copy(alpha = alpha)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (n > 0) {
                            Text(
                                n.toString(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

// --- Multi-member comparison charts (roadmap: analysis compare mode) ----------
// Overlay charts (time-series, scatter) draw one colour per member on a shared
// canvas; small-multiples (distribution, heatmap) stack one titled mini-chart per
// member. Member series colours are pre-resolved (collision-reassigned) by
// InsightsViewModel.buildSeries; legends/titles always carry the member NAME so
// members are never distinguished by colour alone (a11y, audit M31 class).

/**
 * Overlay trend chart: one smooth weekday line per member in [series], plotting
 * the systolic or diastolic average per [metric]. Reuses [TimeSeriesChart]'s
 * Mon→Sun weekday bucketing per member; yMin/yMax span every member's chosen-
 * metric weekday averages so the lines share one scale. A member with <2
 * range-filtered readings is skipped (its line is dropped) while the others draw.
 * The legend lists each member's name + colour dot (wraps for many members).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiMemberTimeSeriesChart(
    series: List<MemberSeries>,
    metric: TrendMetric,
    modifier: Modifier = Modifier,
) {
    val zone = ZoneId.systemDefault()
    // Per-member weekday averages of the chosen metric, keyed Mon=0 … Sun=6.
    // present = the weekday slots that member actually has readings for.
    data class MemberWeekday(val series: MemberSeries, val present: List<Int>, val avg: List<Double>)
    val perMember = series.mapNotNull { ms ->
        val sum = DoubleArray(7)
        val counts = IntArray(7)
        ms.insights.readings.forEach { r ->
            val i = r.timestamp.atZone(zone).dayOfWeek.value - 1
            sum[i] += if (metric == TrendMetric.Systolic) r.systolic else r.diastolic
            counts[i]++
        }
        val present = (0..6).filter { counts[it] > 0 }
        if (present.isEmpty()) null
        else MemberWeekday(ms, present, present.map { sum[it] / counts[it] })
    }
    if (perMember.isEmpty()) {
        EmptyChart(stringResource(R.string.chart_no_data_short), modifier.height(220.dp))
        return
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            series.forEach { ms -> LegendDot(ms.color, memberLabel(ms)) }
        }
        WeekdayPlot(perMember.map { WeekdayLine(it.present, it.avg, it.series.color, memberLabel(it.series)) })
    }
}

/**
 * Overlay scatter: systolic (y) × diastolic (x) with each member's points drawn
 * in that member's colour (NOT BP-category colour — compare mode distinguishes by
 * member). Axes span every member's points so no reading falls off-canvas; reuses
 * [ScatterChart]'s tick/gridline/axis-title drawing. The legend lists member names.
 * Members with no range-filtered readings simply contribute no points.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiMemberScatterChart(
    series: List<MemberSeries>,
    modifier: Modifier = Modifier,
) {
    val all = series.flatMap { it.insights.readings }
    if (all.size < 5) {
        EmptyChart(stringResource(R.string.chart_need_5), modifier.height(220.dp))
        return
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            series.forEach { ms -> LegendDot(ms.color, memberLabel(ms)) }
        }
        ScatterPlot(all, series.flatMap { ms -> ms.insights.readings.map { ms.color } })
    }
}

/**
 * Small-multiples distribution: one titled [DistributionDonut] per member stacked
 * vertically (a member-named header above each donut), so multiple members read on
 * a phone. Category colours inside each donut are unchanged from the single-member
 * version — the title carries the member identity, not colour.
 */
@Composable
fun MultiMemberDistribution(
    series: List<MemberSeries>,
    modifier: Modifier = Modifier,
) {
    if (series.isEmpty()) {
        EmptyChart(stringResource(R.string.chart_no_data), modifier.height(180.dp))
        return
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        series.forEach { ms ->
            MemberSectionTitle(ms)
            DistributionDonut(ms.insights.distribution)
        }
    }
}

/**
 * Small-multiples heatmap: one titled [DaypartCategoryHeatmap] per member stacked
 * vertically (a member-named header above each grid). Reuses the single-member
 * heatmap composable directly per member.
 */
@Composable
fun MultiMemberHeatmap(
    series: List<MemberSeries>,
    modifier: Modifier = Modifier,
) {
    if (series.isEmpty()) {
        EmptyChart(stringResource(R.string.chart_no_data), modifier.height(180.dp))
        return
    }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        series.forEach { ms ->
            MemberSectionTitle(ms)
            DaypartCategoryHeatmap(ms.insights.daypartCategory)
        }
    }
}

/**
 * Small-multiples section header: a member colour dot + name above each mini-chart
 * (the name disambiguates so the colour is never the only cue — a11y).
 */
@Composable
private fun MemberSectionTitle(series: MemberSeries) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(12.dp)) { drawCircle(series.color) }
        Spacer(Modifier.size(6.dp))
        Text(
            memberLabel(series),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Owner with an empty name shows the localized "Me"; others show their name. */
@Composable
private fun memberLabel(series: MemberSeries): String =
    series.name.ifBlank { stringResource(R.string.member_me) }

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { drawCircle(color) }
        Spacer(Modifier.size(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun EmptyChart(label: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun mapY(y: Double, min: Int, max: Int, h: Float): Float {
    if (max <= min) return h / 2
    val t = (y - min) / (max - min).toDouble()
    return h - (t * h).toFloat()
}
