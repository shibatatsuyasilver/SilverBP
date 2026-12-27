package com.silverbp.android.ui.coach

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.silverbp.android.settings.VoiceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private val lens = Offset(215f, 138f)
private val blue = Color(0xff9fdcff)
private val gold = Color(0xffffbd72)
private val lilac = Color(0xffb6a8ff)
private val rim = Brush.sweepGradient(listOf(gold, lilac, blue, lilac, gold), lens)
private val window = Size(430f, 276f)

/** The middle 276 units of B1. All paths, hit targets and the shader share one coordinate system. */
@Composable
internal fun VoiceSingularity(
    selected: VoiceMode,
    onSelect: (VoiceMode) -> Unit,
    speaking: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val accretion = produceState<VoiceAccretion?>(null) {
        value = withContext(Dispatchers.Default) {
            try {
                VoiceAccretion()
            } catch (_: IllegalArgumentException) {
                // Keep the Canvas ring and controls usable if a device rejects this shader.
                null
            }
        }
    }
    val seconds = produceState(0f, reducedMotion) {
        value = 0f
        if (!reducedMotion) {
            val start = withFrameMillis { it }
            while (true) {
                delay(35)
                value = withFrameMillis { (it - start) / 1000f }
            }
        }
    }
    val instruments = remember { Instruments() }
    BoxWithConstraints(modifier.fillMaxWidth().aspectRatio(430f / 276f).selectableGroup()) {
        val unit = maxWidth / 430
        Canvas(Modifier.matchParentSize()) {
            scale(size.width / 430f, pivot = Offset.Zero) {
                instruments.draw(this, accretion.value, seconds.value, selected, speaking)
            }
        }
        VoiceMode.entries.forEach { mode ->
            val plate = remember(mode) { VoicePlate(mode) }
            ModePanel(mode, plate, unit, selected == mode) { onSelect(mode) }
        }
        ShiftLabel("藍移", "z −0.30", unit, false)
        ShiftLabel("紅移", "z +1.26", unit, true)
    }
}

@Composable
private fun ShiftLabel(label: String, value: String, unit: Dp, right: Boolean) {
    val size = with(LocalDensity.current) { (unit * 9).toSp() }
    Column(
        Modifier.absoluteOffset(unit * (if (right) 375 else 16), unit * (if (right) 165 else 91))
            .clearAndSetSemantics {},
        horizontalAlignment = if (right) Alignment.End else Alignment.Start,
    ) {
        Box(Modifier.size(unit * 26, unit * .8f).background((if (right) gold else blue).copy(.6f)))
        Text(
            "$label\n$value",
            color = Color(0xff8597b6),
            textAlign = if (right) TextAlign.End else TextAlign.Start,
            fontSize = size,
            lineHeight = with(LocalDensity.current) { (unit * 12).toSp() },
        )
    }
}

private class VoicePlate(mode: VoiceMode) : Shape {
    val right = mode == VoiceMode.Rex || mode == VoiceMode.Leo
    private val bottom = mode == VoiceMode.Eve || mode == VoiceMode.Leo
    val origin = Offset(if (right) 304f else 14f, if (bottom) 204f else 12f)
    val startAngle = (if (right) 38f else 142f) * if (bottom) 1 else -1
    val endAngle = (if (right) 66f else 114f) * if (bottom) 1 else -1

    // Mill the inward-facing corner of every panel against one common orbital radius.
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val scale = size.width / 112f
        val outer = CornerRadius(14 * scale)
        val inner = CornerRadius(5 * scale)
        val plate = Path().apply {
            addRoundRect(
                RoundRect(
                    0f, 0f, size.width, size.height,
                    if (right) inner else outer, if (right) outer else inner,
                    if (right) outer else inner, if (right) inner else outer,
                ),
            )
        }
        val orbit = Path().apply { addOval(Rect((lens - origin) * scale, 131 * scale)) }
        return Outline.Generic(Path.combine(PathOperation.Difference, plate, orbit))
    }
}

@Composable
private fun ModePanel(mode: VoiceMode, plate: VoicePlate, unit: Dp, active: Boolean, onClick: () -> Unit) {
    val fill = if (active) {
        Brush.linearGradient(listOf(Color(0xfffff6e6), Color(0xffffdca6), Color(0xffffae57)))
    } else {
        Brush.verticalGradient(listOf(Color(0xed14224e), Color(0xef070c20)))
    }
    val edge = if (active) {
        Brush.linearGradient(listOf(Color.White, Color(0xfffff0d8)))
    } else {
        Brush.linearGradient(if (plate.right) listOf(lilac, gold) else listOf(blue, lilac))
    }
    val density = LocalDensity.current
    val label = mode.label.substringBefore(' ')
    // Leave space for the cutout even on a narrow phone with enlarged fonts.
    val fontScale = density.fontScale.coerceIn(1f, 1.15f)
    Column(
        Modifier.absoluteOffset(unit * plate.origin.x, unit * plate.origin.y)
            .size(unit * 112, maxOf(48.dp, unit * 60))
            .clip(plate)
            .background(fill)
            .border(unit * 1.2f, edge, plate)
            .selectable(active, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = unit * 14, vertical = unit * 7),
        horizontalAlignment = if (plate.right) Alignment.End else Alignment.Start,
    ) {
        Text(
            label,
            color = if (active) Color(0xff221000) else Color(0xfff6f9ff),
            fontSize = with(density) { (unit * 16.5f * fontScale).toSp() },
            lineHeight = with(density) { (unit * 23).toSp() },
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (active) {
                Canvas(Modifier.padding(end = unit * 5).size(unit * 15, unit * 13)) {
                    repeat(4) {
                        val x = size.width * (it * 4f + 1.5f) / 15f
                        val h = size.height * when (it) {
                            1 -> .38f
                            2 -> .24f
                            else -> .12f
                        }
                        drawLine(
                            Color(0xff3a1d02), Offset(x, center.y - h), Offset(x, center.y + h),
                            size.width * .12f, StrokeCap.Round,
                        )
                    }
                }
            }
            Text(
                mode.name,
                color = if (active) Color(0xff3a1d02) else Color(0xffb9cdec),
                fontSize = with(density) { (unit * 14 * fontScale).toSp() },
                lineHeight = with(density) { (unit * 20).toSp() },
                fontWeight = if (active) FontWeight.SemiBold else null,
                maxLines = 1,
            )
        }
    }
}

private fun polar(radius: Float, degrees: Float): Offset {
    val a = degrees * (PI / 180)
    return lens + Offset(cos(a).toFloat(), sin(a).toFloat()) * radius
}

private fun halo(center: Offset, radius: Float, color: Color) =
    Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius)

private class Instruments {
    private val tethers = VoiceMode.entries.associateWith { Tether(VoicePlate(it)) }
    private val sky = listOf(
        halo(Offset(113f, 150f), 125f, Color(0x6b4155af)),
        halo(Offset(316f, 134f), 130f, Color(0x47ad542a)),
        halo(Offset(295f, 186f), 90f, Color(0x60291665)),
        halo(Offset(114f, 166f), 54f, Color(0x8980dfff)),
    )
    private val stars = Random(4177).let { rng ->
        List(140) { Offset(rng.nextFloat() * 430, rng.nextFloat() * 276) }
    }
    private val ticks = Path().apply {
        for (a in 0 until 360 step 2) {
            val length = when {
                a % 30 == 0 -> 5f
                a % 10 == 0 -> 3.4f
                else -> 2f
            }
            val p = polar(116f, a.toFloat())
            val q = polar(116f + length, a.toFloat())
            moveTo(p.x, p.y)
            lineTo(q.x, q.y)
        }
    }

    fun draw(scope: DrawScope, disk: VoiceAccretion?, t: Float, selected: VoiceMode, speaking: Boolean) =
        with(scope) {
            sky.forEach { drawRect(it, size = window) }
            stars.forEachIndexed { i, p ->
                drawCircle(Color.White.copy(.25f + i % 4 * .1f), if (i % 17 == 0) .8f else .38f, p)
            }
            if (disk != null) {
                drawRect(disk.at(t), size = window)
            } else {
                drawCircle(Color.Black, 59f, lens)
                drawCircle(rim, 59f, lens, style = Stroke(1.5f))
            }
            drawCircle(rim, 116f, lens, .34f, Stroke(.6f))
            drawPath(ticks, rim, alpha = .62f, style = Stroke(.65f))
            for (a in -124..124 step 2) {
                if (abs(a) < 56) continue
                val envelope = sin((abs(a) - 56) / 68.0 * PI).toFloat()
                val wave = abs(sin(a * .19f + t * 3.1f) + .7f * sin(a * .43f - t * 4.3f))
                val length = 1f + (if (speaking) 7f else 3f) * envelope * wave
                drawLine(rim, polar(113f, a.toFloat()), polar(113f - length, a.toFloat()), 1f, alpha = .65f)
            }
            for (i in 0..3) {
                val radius = 121.5f + (i / 2) * 12f
                val angle = (i % 2) * 180f + if (i < 2) -118f + t * 4 else 23f - t * 7
                drawArc(
                    rim, angle, if (i < 2) 56f else 28f, false,
                    lens - Offset(radius, radius), Size(2 * radius, 2 * radius),
                    alpha = .52f, style = Stroke(.7f, cap = StrokeCap.Round),
                )
            }
            tethers.forEach { (mode, tether) -> tether.draw(this, mode == selected, t) }
        }
}

private class Tether(plate: VoicePlate) {
    private val points = Array(73) { index ->
        val u = index / 72f
        polar(130 - 69 * u, plate.startAngle + (plate.endAngle - plate.startAngle) * u.pow(1.55f))
    }
    private val normals = Array(points.size) { i ->
        val tangent = points[(i + 1).coerceAtMost(72)] - points[(i - 1).coerceAtLeast(0)]
        Offset(-tangent.y, tangent.x) / tangent.getDistance() * sin(i * PI / 72).toFloat()
    }
    private val lead = Path()
    private val line = Path()
    private val light = halo(points.last(), 17f, Color(0xfaffc98d))
    private val panel = plate.origin + Offset(56f, 30f)
    private val panelGlow = halo(panel, 83f, Color(0xbfff9a3d))
    private val endpoints = arrayOf(points.first(), points.last())

    init {
        lead.moveTo(points.first().x, points.first().y)
        for (i in 1..72) lead.lineTo(points[i].x, points[i].y)
    }

    fun draw(scope: DrawScope, active: Boolean, t: Float) = with(scope) {
        if (active) {
            drawCircle(panelGlow, 83f, panel)
            drawPath(lead, gold, .16f, Stroke(13f, cap = StrokeCap.Round))
            drawPath(lead, gold, .42f, Stroke(6f, cap = StrokeCap.Round))
        } else {
            drawPath(lead, Color.Black, .45f, Stroke(4f))
        }
        repeat(if (active) 3 else 2) { n ->
            line.reset()
            line.moveTo(points.first().x, points.first().y)
            for (i in 1..72) {
                val offset = if (active) {
                    (8.5f - 1.5f * n) * sin(i * (15f / 72) + n * 2.05f - t * 5f)
                } else {
                    if (n == 0) -1.7f else 1.7f
                }
                val point = points[i] + normals[i] * offset
                line.lineTo(point.x, point.y)
            }
            val color = if (active) when (n) {
                0 -> Color(0xffffe0b0)
                1 -> gold
                else -> Color(0xffffd9f0)
            } else Color(0xadcfe6ff)
            drawPath(line, color, style = Stroke(if (active) 1f else .7f))
        }
        if (active) {
            drawPath(lead, Color(0xfffffaf0), style = Stroke(2.1f, cap = StrokeCap.Round))
            drawCircle(light, 17f, points.last())
            drawCircle(Color.White, 3f, points.last())
            drawCircle(Color.White, 4.2f, points.first())
        } else {
            drawCircle(Color(0xffeaf5ff), 1.7f, points[34])
            for (point in endpoints) {
                drawCircle(Color(0xff02030a), 2.8f, point)
                drawCircle(Color(0xffd3e8ff), 2.8f, point, style = Stroke(1.1f))
            }
        }
    }
}
