package com.silverbp.android.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.silverbp.android.recognition.RecognitionBackend

// Use the app's color scheme, which can differ from the device theme.
internal val providerDark: Boolean
    @Composable get() = MaterialTheme.colorScheme.background.luminance() < 0.5f

internal data class ProviderPalette(
    val base: Color,
    val glow: Color,
    val mist: Color,
    val ink: Color,
    val mark: Color,
)

@Composable
internal fun RecognitionBackend.palette(): ProviderPalette {
    val dark = providerDark
    fun tone(light: Long, night: Long) = Color(if (dark) night else light)
    return when (this) {
        RecognitionBackend.Cloud -> ProviderPalette(
            tone(0xFFE3E9FF, 0xFF1D214C), tone(0xFFA78BFF, 0xFF553692),
            tone(0xFF8ED4FF, 0xFF154B85), tone(0xFF22296F, 0xFFE4EAFF), tone(0xFF4949C0, 0xFFB8C1FF),
        )
        RecognitionBackend.OpenAI -> ProviderPalette(
            tone(0xFFD9FFF3, 0xFF0B3034), tone(0xFF4EDDB7, 0xFF006957),
            tone(0xFF86EDFA, 0xFF005667), tone(0xFF004C47, 0xFFC3FFF1), tone(0xFF00796C, 0xFF66E9D2),
        )
        RecognitionBackend.Anthropic -> ProviderPalette(
            tone(0xFFFFEADB, 0xFF39221E), tone(0xFFFFA67F, 0xFF8A4227),
            tone(0xFFFFD88A, 0xFF674517), tone(0xFF702D14, 0xFFFFE4CD), tone(0xFFA4411C, 0xFFFFB68C),
        )
        RecognitionBackend.XAI -> ProviderPalette(
            tone(0xFFE7EBF0, 0xFF161B24), tone(0xFFADC7E2, 0xFF294363),
            tone(0xFFCDD9E5, 0xFF343E50), tone(0xFF172132, 0xFFF1F5FA), tone(0xFF202B3B, 0xFFDCE7F8),
        )
        RecognitionBackend.Local -> ProviderPalette(
            tone(0xFFD6EEDB, 0xFF102B20), tone(0xFF70BB84, 0xFF1B5633),
            tone(0xFFB9E28E, 0xFF3A501D), tone(0xFF103F29, 0xFFE1FFDB), tone(0xFF24663A, 0xFF9BDF90),
        )
        RecognitionBackend.AICore -> error("AICore has a separate system model control")
    }
}

private fun DrawScope.glow(color: Color, x: Float, y: Float, radius: Float) {
    drawRect(
        Brush.radialGradient(
            0f to color, 0.22f to color, 1f to color.copy(alpha = 0f),
            center = Offset(size.width * x, size.height * y), radius = radius,
        ),
    )
}

internal fun Modifier.providerBackdrop(dark: Boolean) = drawBehind {
    val colors = if (dark) listOf(Color(0xFF1E1B39), Color(0xFF201B2D), Color(0xFF261D26))
    else listOf(Color(0xFFE8E7FF), Color(0xFFF5EDF2), Color(0xFFFCEEE3))
    drawRect(Brush.verticalGradient(colors))
    val radius = size.minDimension * 0.64f
    glow(if (dark) Color(0xFF393671) else Color(0xFFB9B7FF), 0.18f, 0.27f, radius)
    glow(if (dark) Color(0xFF553435) else Color(0xFFFFD3AD), 0.97f, 0.36f, radius)
    glow(if (dark) Color(0xFF163D39) else Color(0xFFC0EFE5), 0.06f, 0.82f, radius)
    glow(if (dark) Color(0xFF382D61) else Color(0xFFD4C9FF), 0.92f, 0.9f, radius)
}

@Composable
internal fun Modifier.frosted(radius: Dp, selectedRim: Color? = null): Modifier {
    val shape = RoundedCornerShape(radius)
    val surface = MaterialTheme.colorScheme.surface
    val rim = selectedRim ?: Color.White.copy(alpha = if (providerDark) 0.24f else 0.9f)
    val selected = selectedRim != null
    val fill = Brush.linearGradient(
        listOf(
            surface.copy(alpha = if (selected) 1f else 0.82f),
            surface.copy(alpha = if (selected) 0.9f else 0.52f),
        ),
    )
    // Android elevation shadows can show their rectangular cutout through translucent fills.
    // Paint the entire outline before any content padding, with no shadow layer underneath.
    return background(fill, shape).border(if (selected) 2.dp else 1.dp, rim, shape).clip(shape)
}

private fun DrawScope.lens(center: Offset, radius: Float, dark: Boolean) {
    val white = Color.White
    val alpha = if (dark) 0.23f else 1f
    val brush = Brush.radialGradient(
        0f to white.copy(alpha = 0.93f * alpha),
        0.45f to white.copy(alpha = 0.37f * alpha),
        0.72f to white.copy(alpha = 0.12f * alpha),
        1f to white.copy(alpha = 0.57f * alpha),
        center = center - Offset(radius * 0.38f, radius * 0.48f), radius = radius * 1.63f,
    )
    drawCircle(brush, radius, center)
    drawCircle(white.copy(alpha = if (dark) 0.38f else 0.9f), radius, center, style = Stroke(1.dp.toPx()))
}

internal fun Modifier.aurora(palette: ProviderPalette, dark: Boolean, preview: Boolean): Modifier {
    val shape = RoundedCornerShape(34.dp)
    val rim = Color.White.copy(alpha = if (dark) 0.35f else 0.94f)
    return clip(shape).drawBehind {
        drawRect(palette.base)
        glow(palette.glow, 0.72f, 0.18f, size.width * 0.6f)
        glow(palette.mist, 0.62f, 1f, size.width * 0.52f)
        glow(palette.glow.copy(alpha = 0.38f), 0f, 1f, size.width * 0.44f)
        if (preview) {
            lens(Offset(30.dp.toPx(), size.height - 20.dp.toPx()), 67.dp.toPx(), dark)
        } else {
            val radius = (size.width * 0.27f).coerceAtMost(89.dp.toPx())
            lens(Offset(size.width - radius * 0.29f, center.y), radius, dark)
            lens(Offset(size.width * 0.62f, 44.dp.toPx()), 15.dp.toPx(), dark)
        }
    }.border(1.25.dp, rim, shape)
}

// One 32-unit brand path for the switcher, the peek and the full-size glass medallion.
@Composable
internal fun ProviderMark(backend: RecognitionBackend, tint: Color, modifier: Modifier, medallion: Boolean = false) {
    val dark = providerDark
    Canvas(modifier) {
        if (medallion) lens(center, size.minDimension / 2 - 1.dp.toPx(), dark)
        val factor = size.minDimension / 32f * if (medallion) 0.66f else 1f
        translate(center.x - 16f * factor, center.y - 16f * factor) {
            scale(factor, pivot = Offset.Zero) {
                val pivot = Offset(16f, 16f)
                val stroke = Stroke(2.05f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                when (backend) {
                    RecognitionBackend.OpenAI -> {
                        val loop = Path().apply {
                            moveTo(16f, 3.5f)
                            cubicTo(12.5f, 3.5f, 9.9f, 6f, 9.9f, 9.3f)
                            lineTo(9.9f, 17.4f)
                            lineTo(16f, 20.9f)
                        }
                        repeat(6) { rotate(it * 60f, pivot) { drawPath(loop, tint, style = stroke) } }
                    }
                    RecognitionBackend.Anthropic -> {
                        val rays = floatArrayOf(12.5f, 10.5f, 12.1f, 11f, 13f, 10.8f, 12.2f, 11.2f, 12.7f, 10.4f, 12f, 11f)
                        rays.forEachIndexed { i, length ->
                            rotate(i * 30f, pivot) {
                                drawLine(tint, Offset(16f, 13.8f), Offset(16f, 16f - length), 2.7f, StrokeCap.Round)
                            }
                        }
                    }
                    RecognitionBackend.XAI -> {
                        // Grok's split ring and the tapered diagonal through the centre.
                        val arc = Path().apply {
                            moveTo(5.5f, 23.5f)
                            cubicTo(-2.7f, 12.1f, 12.1f, -2.7f, 23.5f, 5.5f)
                            lineTo(20.8f, 7.9f)
                            cubicTo(12.5f, 3.1f, 3.1f, 12.5f, 7.9f, 20.8f)
                            close()
                        }
                        drawPath(arc, tint)
                        rotate(180f, pivot) { drawPath(arc, tint) }
                        drawPath(
                            Path().apply {
                                moveTo(1.5f, 30.5f)
                                lineTo(14.4f, 14.4f)
                                lineTo(30.5f, 1.5f)
                                lineTo(17.6f, 17.6f)
                                close()
                            },
                            tint,
                        )
                    }
                    RecognitionBackend.Cloud -> drawPath(
                        Path().apply {
                            moveTo(16f, 1.8f)
                            cubicTo(17.1f, 10.2f, 21.8f, 14.9f, 30.2f, 16f)
                            cubicTo(21.8f, 17.1f, 17.1f, 21.8f, 16f, 30.2f)
                            cubicTo(14.9f, 21.8f, 10.2f, 17.1f, 1.8f, 16f)
                            cubicTo(10.2f, 14.9f, 14.9f, 10.2f, 16f, 1.8f)
                        },
                        tint,
                    )
                    RecognitionBackend.Local -> drawPath(
                        Path().apply {
                            moveTo(16f, 3f)
                            lineTo(26f, 10.5f)
                            lineTo(23.5f, 25.5f)
                            lineTo(8.5f, 25.5f)
                            lineTo(6f, 10.5f)
                            close()
                            moveTo(6f, 10.5f)
                            lineTo(16f, 15f)
                            lineTo(26f, 10.5f)
                            moveTo(16f, 3f)
                            lineTo(16f, 25.5f)
                            moveTo(8.5f, 25.5f)
                            lineTo(16f, 15f)
                            lineTo(23.5f, 25.5f)
                        },
                        tint, style = stroke,
                    )
                    RecognitionBackend.AICore -> Unit
                }
            }
        }
    }
}
