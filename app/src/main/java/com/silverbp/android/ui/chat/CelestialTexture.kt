package com.silverbp.android.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection

/** Paint static detail once at 2× resolution in the same centred coordinates as the animated layers. */
internal fun celestialTexture(radius: Int, paint: DrawScope.() -> Unit): ImageBitmap {
    val side = radius * 4
    val image = ImageBitmap(side, side)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(side.toFloat(), side.toFloat())) {
        translate(center.x, center.y) { scale(2f, 2f, Offset.Zero, paint) }
    }
    return image
}

/** Share a unit gradient between particles, varying position and radius through the canvas transform. */
internal fun celestialGlow(color: Color): Brush = Brush.radialGradient(
    0f to color, .42f to color.copy(alpha = color.alpha * .48f), 1f to color.copy(alpha = 0f),
    center = Offset.Zero, radius = 1f,
)

internal fun DrawScope.drawCelestialGlow(brush: Brush, at: Offset, radius: Float, alpha: Float = 1f) {
    translate(at.x, at.y) {
        scale(radius, Offset.Zero) { drawCircle(brush, 1f, Offset.Zero, alpha) }
    }
}

internal fun DrawScope.drawCelestialTexture(image: ImageBitmap, alpha: Float = 1f, tint: Color? = null) {
    drawImage(
        image, dstOffset = IntOffset(-image.width / 4, -image.height / 4),
        dstSize = IntSize(image.width / 2, image.height / 2),
        alpha = alpha, colorFilter = tint?.let { ColorFilter.tint(it) },
    )
}
