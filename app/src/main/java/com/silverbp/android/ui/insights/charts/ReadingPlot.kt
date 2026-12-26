package com.silverbp.android.ui.insights.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.components.smoothLinePath
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Sequential samples in the display unit. Glucose supplies marker colors, weight an optional target. */
@Composable
internal fun ReadingPlot(
    values: List<Double>,
    first: Instant,
    last: Instant,
    unit: String,
    minimum: Double,
    maximum: Double,
    formatTick: (Double) -> String,
    height: Dp,
    markerColors: List<Color> = emptyList(),
    target: Double? = null,
) {
    val colors = MaterialTheme.colorScheme
    val targetTint = LocalSilverBpColors.current.caution
    val measurer = rememberTextMeasurer()
    val tickStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val ticks = (3 downTo 0).map { step ->
        val value = minimum + (maximum - minimum) * step / 3.0
        value to measurer.measure(formatTick(value), tickStyle)
    }
    val dates = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", LocalConfiguration.current.locales[0])
        .withZone(ZoneId.systemDefault())
    val range = stringResource(
        R.string.range_custom_label,
        "${dates.format(first)} · ${formatTick(values.first())} $unit",
        "${dates.format(last)} · ${formatTick(values.last())} $unit",
    )
    val count = stringResource(R.string.report_range_count, values.size)
    Canvas(
        Modifier.fillMaxWidth().height(height).semantics { contentDescription = "$count · $range" },
    ) {
        val gap = AppSpacing.itemGap.toPx()
        val left = ticks.maxOf { it.second.size.width } + gap
        val right = (size.width - gap).coerceAtLeast(left + 1f)
        val top = ticks.maxOf { it.second.size.height } / 2f
        val bottom = (size.height - top).coerceAtLeast(top + 1f)
        fun yOf(value: Double): Float {
            if (maximum <= minimum) return (top + bottom) / 2f
            val fraction = (value - minimum) / (maximum - minimum)
            return (bottom - fraction * (bottom - top)).toFloat()
        }
        val gridDash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
        for ((value, layout) in ticks) {
            val y = yOf(value)
            drawLine(
                colors.outlineVariant,
                Offset(left, y), Offset(right, y),
                strokeWidth = 1.dp.toPx(),
                pathEffect = gridDash,
            )
            drawText(layout, topLeft = Offset(left - gap - layout.size.width, y - layout.size.height / 2f))
        }
        if (target != null) {
            val y = yOf(target)
            drawLine(
                targetTint,
                Offset(left, y), Offset(right, y),
                strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx())),
            )
        }
        val points = values.mapIndexed { i, value ->
            Offset(left + gap + i.toFloat() / values.lastIndex * (right - left - gap), yOf(value))
        }
        drawPath(
            smoothLinePath(points),
            color = colors.primary,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val radius = minOf(5.dp.toPx(), (right - left) / values.size * 0.4f).coerceAtLeast(2.dp.toPx())
        points.forEachIndexed { i, point ->
            drawCircle(colors.surface, radius + 1.dp.toPx(), point)
            drawCircle(markerColors.getOrNull(i) ?: colors.primary, radius, point)
        }
    }
}
