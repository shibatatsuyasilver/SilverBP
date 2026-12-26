package com.silverbp.android.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** A solid line with round points or a dashed line with square points, including in legends. */
internal fun DrawScope.drawChartLine(
    points: List<Offset>,
    color: Color,
    markerFill: Color,
    dashed: Boolean = false,
) {
    if (points.size > 1) {
        val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 6.dp.toPx())) else null
        drawPath(
            smoothLinePath(points),
            color = color,
            style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash),
        )
    }
    val radius = 4.dp.toPx()
    val edge = Stroke(width = 2.dp.toPx())
    points.forEach { point ->
        if (dashed) {
            val origin = point - Offset(radius, radius)
            val size = Size(2 * radius, 2 * radius)
            drawRect(markerFill, origin, size)
            drawRect(color, origin, size, style = edge)
        } else {
            drawCircle(markerFill, radius, point)
            drawCircle(color, radius, point, style = edge)
        }
    }
}

/** Catmull-Rom (tension 1/6) to cubic Bezier through the original samples. */
internal fun smoothLinePath(points: List<Offset>): Path {
    val path = Path()
    if (points.isEmpty()) return path
    path.moveTo(points[0].x, points[0].y)
    for (i in 0 until points.size - 1) {
        val p0 = points[if (i - 1 < 0) i else i - 1]
        val p1 = points[i]
        val p2 = points[i + 1]
        val p3 = points[if (i + 2 > points.lastIndex) i + 1 else i + 2]
        val c1x = p1.x + (p2.x - p0.x) / 6f
        val c1y = p1.y + (p2.y - p0.y) / 6f
        val c2x = p2.x - (p3.x - p1.x) / 6f
        val c2y = p2.y - (p3.y - p1.y) / 6f
        path.cubicTo(c1x, c1y, c2x, c2y, p2.x, p2.y)
    }
    return path
}
