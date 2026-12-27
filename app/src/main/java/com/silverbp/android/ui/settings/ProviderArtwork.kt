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
import androidx.compose.ui.draw.shadow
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
            tone(0xFFE4EAFF, 0xFF202648), tone(0xFFB49AFF, 0xFF533586),
            tone(0xFFA7DDFF, 0xFF164373), tone(0xFF28307C, 0xFFDFE7FF), tone(0xFF4F5FCC, 0xFFADB9FF),
        )
        RecognitionBackend.OpenAI -> ProviderPalette(
            tone(0xFFDEDEFF, 0xFF222342), tone(0xFFA5A0F5, 0xFF464188),
            tone(0xFFB9EDF5, 0xFF194457), tone(0xFF302B66, 0xFFE5E3FF), tone(0xFF5149BA, 0xFFC2B6FF),
        )
        RecognitionBackend.Anthropic -> ProviderPalette(
            tone(0xFFFFF0DA, 0xFF35201C), tone(0xFFFFBE86, 0xFF743B20),
            tone(0xFFFFE3A0, 0xFF57411B), tone(0xFF803315, 0xFFFFE0BE), tone(0xFFAA5128, 0xFFFFBB8D),
        )
        RecognitionBackend.Local -> ProviderPalette(
            tone(0xFFD7F8E9, 0xFF11332F), tone(0xFF73DBB7, 0xFF115740),
            tone(0xFFAFF1EE, 0xFF154754), tone(0xFF085445, 0xFFBEFFEC), tone(0xFF137C63, 0xFF81E8C5),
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
internal fun Modifier.frosted(radius: Dp, selected: Boolean = false, elevation: Dp = 0.dp): Modifier {
    val shape = RoundedCornerShape(radius)
    val colors = MaterialTheme.colorScheme
    val rim = if (selected) colors.primary else Color.White.copy(alpha = if (providerDark) 0.24f else 0.9f)
    return shadow(elevation, shape, ambientColor = colors.primary, spotColor = colors.primary)
        .clip(shape)
        .background(
            Brush.linearGradient(
                listOf(
                    colors.surface.copy(alpha = if (selected) 1f else 0.82f),
                    colors.surface.copy(alpha = if (selected) 0.9f else 0.52f),
                ),
            ),
        )
        .border(if (selected) 2.dp else 1.dp, rim, shape)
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
        glow(if (dark) Color(0xFF4C315C) else Color(0xFFF3DAFF), 0f, 1f, size.width * 0.44f)
        if (preview) {
            lens(Offset(30.dp.toPx(), size.height - 20.dp.toPx()), 67.dp.toPx(), dark)
        } else {
            lens(Offset(size.width - 26.dp.toPx(), center.y), 89.dp.toPx(), dark)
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
