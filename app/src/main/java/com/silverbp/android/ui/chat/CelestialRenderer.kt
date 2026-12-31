package com.silverbp.android.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.silverbp.android.chat.ChatModelOption
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private class SkyStar(random: Random) {
    val x = random.nextFloat()
    val y = random.nextFloat()
    val depth = when (random.nextInt(10)) {
        in 0..5 -> .16f
        in 6..8 -> .32f
        else -> .5f
    }
    val tint = when (random.nextInt(10)) {
        0 -> Color(0xFFFFE8C3)
        1, 2 -> Color(0xFFA5D2FF)
        else -> Color(0xFFF0F5FF)
    }
    val radius = .22f + depth * 1.52f + .48f * random.nextFloat()
    val alpha = .23f + .55f * random.nextFloat()
    val phase = 6.28f * random.nextFloat()
}

private val stars = Random(42).let { seed -> List(164) { SkyStar(seed) } }
private val space = Brush.verticalGradient(listOf(Color(0xFF05070D), Color(0xFF0A0F1B)))

private val ChatModelOption.tint get() = when (body) {
    CelestialBody.Moon -> Color(0xFFADC8FA)
    CelestialBody.Planet -> Color(0xFF3285FF)
    CelestialBody.Sun -> Color(0xFFFF7111)
    CelestialBody.Galaxy -> Color(0xFF7176FF)
    CelestialBody.BlackHole -> Color(0xFFFBE6DC)
    CelestialBody.ElementTile -> Color(requireNotNull(elementSpecFor(model.id)).accentColorArgb)
    CelestialBody.Nebula -> Color(0xFFC76AFF)
}

@Composable
internal fun CelestialSky(
    options: List<ChatModelOption>,
    carousel: CelestialCarousel,
    fixedTime: Float?,
    modifier: Modifier,
) {
    val glows = remember(options) { options.map { celestialGlow(it.tint) } }
    Canvas(modifier) {
        if (size.isEmpty()) return@Canvas
        drawRect(space)
        val position = carousel.position
        val time = fixedTime ?: carousel.time
        val origin = Offset(center.x, size.height * .55f)
        val spacing = StageGeometry(size.width, size.height, density, options[carousel.index].body).spacing
        glows.forEachIndexed { i, glow ->
            val strength = 1f - abs(i - position)
            if (strength > 0f) {
                val opacity = when (options[i].body) {
                    CelestialBody.Sun, CelestialBody.Planet -> .19f
                    CelestialBody.Galaxy, CelestialBody.Nebula -> .12f
                    else -> .055f
                }
                drawCelestialGlow(glow, origin, size.width * .72f, opacity * strength)
            }
        }
        for (star in stars) {
            val x = star.x * size.width - position * spacing * star.depth
            val at = Offset((x % size.width + size.width) % size.width, star.y * size.height)
            // Keep moving points of light from reading as punctuation near the labels.
            val clearance = minOf(at.y - 92f * density, size.height - at.y - 48f * density)
            val fade = (clearance / (28f * density)).coerceIn(.17f, 1f)
            val opacity = fade * star.alpha * (.73f + .27f * sin(time * 2.4f + star.phase))
            drawCircle(star.tint, star.radius * density, at, alpha = opacity)
        }
    }
}

@Composable
internal fun CelestialStage(
    options: List<ChatModelOption>,
    carousel: CelestialCarousel,
    progress: Float,
    fixedTime: Float?,
    fixedSpin: Float?,
    modifier: Modifier,
) {
    val shaders = remember { CelestialShaders() }
    val fade = remember { Paint() }
    val measurer = rememberTextMeasurer()
    val tiles = remember(measurer, options.map { it.model }) {
        options.map { option ->
            if (option.body == CelestialBody.ElementTile) {
                ElementTile(requireNotNull(elementSpecFor(option.model.id)), measurer)
            } else null
        }
    }
    Canvas(modifier) {
        if (size.isEmpty()) return@Canvas
        val time = fixedTime ?: carousel.time
        val position = carousel.position
        val active = carousel.index
        val area = StageGeometry(size.width, size.height, density, options[active].body)
        options.forEachIndexed { i, option ->
            val offset = i - position
            if (abs(offset) > 1.44f) return@forEachIndexed
            val distance = abs(offset).coerceAtMost(1f)
            val zoom = area.unit * (1f - .44f * distance)
            val effort = when {
                option.effort == null -> 1f
                active == i -> progress
                else -> effortToProgress(option.effort, effortLevelsFor(option.model, true))
            }
            // Reveal enough of the silhouette to recognise even an eclipsed neighbour.
            val p = effort + (.76f - effort).coerceAtLeast(0f) * distance
            val spin = (fixedSpin ?: carousel.spin).coerceIn(0f, 1f)
            translate(center.x + offset * area.spacing, center.y) {
                scale(zoom, Offset.Zero) {
                    // Composite the whole neighbour once, preserving its internal shadows.
                    if (distance > .01f) {
                        fade.alpha = 1f - .45f * distance
                        drawContext.canvas.saveLayer(Rect(Offset.Zero, 185f), fade)
                    }
                    when (option.body) {
                        CelestialBody.Moon -> drawMoon(p, time)
                        CelestialBody.Planet -> drawPlanet(p, time)
                        CelestialBody.Sun -> drawSun(p, time)
                        CelestialBody.Galaxy -> drawGalaxy(p, time)
                        CelestialBody.BlackHole -> drawBlackHole(spin, time)
                        CelestialBody.ElementTile -> drawTile(requireNotNull(tiles[i]), p, time, 1f - distance)
                        CelestialBody.Nebula -> drawNebula(time)
                    }
                    // Canvas is complete on its own. Hardware adds moving fine-scale light.
                    if (i == active) shaders.draw(drawContext.canvas, option.body, option.tint, p, time, spin)
                    if (distance > .01f) drawContext.canvas.restore()
                }
            }
        }
    }
}

// Lettering belongs to the artwork. Measure in its local coordinate system once for each tile,
// leaving the accessible model name in the header to follow the user's font scale.
private class ElementTile(spec: ElementTileSpec, private val measurer: TextMeasurer) {
    val color = Color(spec.accentColorArgb)
    val glow = celestialGlow(color)
    private fun label(text: String, size: Int, weight: FontWeight) = measurer.measure(
        text, TextStyle(fontSize = size.sp, fontWeight = weight), softWrap = false, density = Density(1f),
    )
    val number = label(spec.atomicNumber.toString(), 19, FontWeight.Bold)
    val symbol = label(spec.symbol, 62, FontWeight.Bold)
    val name = label(if (spec.atomicNumber == 2) spec.shortLabel else "4 ${spec.shortLabel}", 16, FontWeight.Normal)
}

private fun DrawScope.drawTile(tile: ElementTile, progress: Float, time: Float, focus: Float) {
    val tint = tile.color
    if (focus > .01f) {
        drawCelestialGlow(tile.glow, Offset.Zero, 154f + 36f * progress, (.19f + .32f * progress) * focus)
        repeat(3) { ring ->
            val r = 104f + 20f * ring
            val opacity = .10f + .09f * (progress * 3f - ring).coerceAtLeast(0f)
            drawOval(tint, Offset(-r, -r * .95f), Size(r * 2, r * 1.9f), opacity * focus, Stroke(.9f))
        }
        val count = 3 + (11 * progress).toInt()
        for (k in 0 until count) {
            val ring = k % 3
            val angle = time * (.5f + 1.4f * progress) * (if (ring == 1) -1f else 1f) +
                k * 2f * PI.toFloat() / count
            val at = Offset(cos(angle), .95f * sin(angle)) * (104f + 20f * ring)
            val r = 2.4f + progress * 1.6f
            drawCelestialGlow(tile.glow, at, r * 4.2f, focus * (.46f + .4f * progress))
            drawCircle(tint, r * 2.3f, at, alpha = focus * (.13f + .16f * progress))
            drawCircle(lerp(tint, Color.White, .62f), r, at, alpha = focus)
            drawCircle(Color.White, r * .46f, at, alpha = focus * progress)
        }
        if (progress > .5f) {
            val intensity = progress * 2f - 1f
            repeat(8) {
                val angle = it * .7853982f + time * .3f
                val dir = Offset(cos(angle), sin(angle))
                drawLine(tint, dir * 149f, dir * (149f + 21f * intensity), 1.5f,
                    cap = StrokeCap.Round, alpha = .60f * intensity * focus)
            }
        }
    }
    val origin = Offset(-75f, -85f)
    val bounds = Size(150f, 170f)
    val corners = CornerRadius(18f)
    repeat(5) { i ->
        drawRoundRect(tint, origin, bounds, corners, Stroke(5f + 6f * i),
            alpha = (.025f + .095f * progress) / (i + 1))
    }
    drawRoundRect(Color(0xF60E121E), origin, bounds, corners)
    drawRoundRect(tint, origin, bounds, corners, alpha = .07f + .155f * progress)
    drawRoundRect(tint, origin, bounds, corners, Stroke(2.6f), alpha = .57f + .43f * progress)
    drawText(tile.number, Color(0xE6E1E8F5), Offset(-60f, -73f))
    drawText(tile.symbol, lerp(tint, Color.White, .35f + .45f * progress),
        Offset(-tile.symbol.size.width / 2f, -tile.symbol.size.height / 2f),
        shadow = Shadow(tint.copy(.23f + .54f * progress), Offset.Zero, 9f + progress * 7f))
    drawText(tile.name, Color(0xE2D7DEEC), Offset(-tile.name.size.width / 2f, 46f))
}

private val lightPoints = listOf(Offset(-3f, -2f), Offset(2f, -3f), Offset(0f, 1f), Offset(-2f, 3f), Offset(3f, 2f))
private val phaseDisk by lazy { Path().apply { addOval(Rect(Offset.Zero, 6f)) } }

internal fun DrawScope.drawEffortDot(option: ChatModelOption, index: Int, selected: Boolean) {
    val body = option.body
    val color = if (selected) Color.White else Color(0xB3ABBED9)
    translate(center.x, center.y) {
        scale(density, Offset.Zero) {
            if (selected) drawCircle(Color.White, 13.5f, Offset.Zero, style = Stroke(1.8f))
            drawCircle(Color.White, 10f, Offset.Zero, if (selected) .17f else .08f)
            drawCircle(color, 10f, Offset.Zero, if (selected) .8f else .45f, Stroke(1f))
            when (body) {
                CelestialBody.ElementTile -> {
                    val accent = option.tint.copy(if (selected) 1f else .72f)
                    drawCircle(accent, 3f + index * 1.55f, Offset.Zero, style = Stroke(1.6f))
                    drawCircle(accent, 1.35f, Offset.Zero)
                }
                CelestialBody.Planet -> repeat(index + 2) { drawCircle(color, 1.32f, lightPoints[it]) }
                CelestialBody.Galaxy -> {
                    drawCircle(color, 2f + index * 1.4f, Offset.Zero)
                    if (index > 1) drawArc(color, 0f, 210f, false, Offset(-7f, -4f), Size(14f, 8f), style = Stroke(1f))
                }
                CelestialBody.Moon -> {
                    if (index == 3) {
                        drawCircle(color, 6f, Offset.Zero)
                    } else {
                        drawArc(color, 90f, 180f, true, Offset(-6f, -6f), Size(12f, 12f))
                        val bounds = Size(7f, 12f)
                        if (index == 0) drawOval(Color(0xFF131A29), Offset(-3.5f, -6f), bounds)
                        if (index == 2) drawOval(color, Offset(-3.5f, -6f), bounds)
                    }
                }
                else -> {
                    drawCircle(color, 6f, Offset.Zero)
                    if (index < 3) clipPath(phaseDisk) {
                        drawCircle(Color(0xFF131A29), 6f, Offset(2f + 3f * index, 0f))
                    }
                }
            }
        }
    }
}
