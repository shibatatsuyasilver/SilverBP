package com.silverbp.android.ui.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing

internal data class InsightStat(
    val label: String,
    val value: String,
    val caption: String? = null,
    val status: ReadingStatus? = null,
    val weight: Float = 1f,
)

/** Keep the three figures together, switching to full-width rows before any number wraps. */
@Composable
internal fun InsightSummary(vararg stats: InsightStat) {
    StandardCard(
        modifier = Modifier.padding(horizontal = AppSpacing.screenH),
        contentPadding = AppSpacing.itemGap,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val figure = MaterialTheme.typography.headlineLarge
            val label = MaterialTheme.typography.labelMedium
            val slot = (maxWidth - 1.dp * (stats.size - 1)) / stats.sumOf { it.weight.toDouble() }.toFloat()
            val stacked = slot < 84.dp * density.fontScale || stats.any {
                val available = slot * it.weight - AppSpacing.itemGap
                with(density) { measurer.measure(it.value, figure).size.width.toDp() > available }
            }
            val labelLines = if (!stacked && stats.any {
                    val available = slot * it.weight - AppSpacing.itemGap
                    with(density) { measurer.measure(it.label, label).size.width.toDp() > available }
                }
            ) 2 else 1
            if (stacked) {
                Column {
                    stats.forEachIndexed { index, stat ->
                        if (index > 0) HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
                                .padding(AppSpacing.itemGap),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                        ) {
                            Text(
                                stat.label,
                                modifier = Modifier.weight(1f),
                                style = label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            StatFigure(stat, primary = index == 0)
                        }
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    stats.forEachIndexed { index, stat ->
                        if (index > 0) VerticalDivider()
                        Column(
                            modifier = Modifier.weight(stat.weight).semantics(mergeDescendants = true) {}
                                .padding(AppSpacing.tight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                stat.label,
                                style = label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                minLines = labelLines,
                            )
                            StatFigure(stat, primary = index == 0)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatFigure(stat: InsightStat, primary: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stat.value,
            style = MaterialTheme.typography.headlineLarge,
            color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        if (stat.caption != null) {
            if (stat.status != null) {
                ReadingStatusLabel(stat.caption, stat.status)
            } else {
                Text(
                    stat.caption,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun ChartCard(title: String, unit: String? = null, content: @Composable () -> Unit) {
    StandardCard(
        modifier = Modifier.padding(horizontal = AppSpacing.screenH),
        title = title,
        titleTrailing = {
            if (unit != null) {
                Text(unit, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) {
        content()
    }
}
