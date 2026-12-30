package com.silverbp.android.ui.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

internal data class HudColors(
    val dark: Boolean,
    val space: Color,
    val text: Color,
    val muted: Color,
    val ice: Color,
    val cyan: Color,
    val amber: Color,
    val rule: Color,
    val success: Color,
    val onAccent: Color,
    val dim: Color,
)

private val Night = HudColors(
    dark = true, space = Color(0xff03060f), text = Color(0xfff4f8ff), muted = Color(0xffb4c6dc),
    ice = Color(0xffa9dcff), cyan = Color(0xff7dd3fc), amber = Color(0xffffc278),
    rule = Color(0x2e9fd3ff), success = Color(0xff78ffda), onAccent = Color(0xff03192d), dim = Color(0xa801050f),
)

private val Day = HudColors(
    dark = false, space = Color(0xffedf5fc), text = Color(0xff0a182e), muted = Color(0xff25384a),
    ice = Color(0xff103556), cyan = Color(0xff003c54), amber = Color(0xff663100),
    rule = Color(0x45214361), success = Color(0xff004135), onAccent = Color.White, dim = Color(0x6410273f),
)

@Composable
internal fun hudColors() = if (MaterialTheme.colorScheme.background.luminance() < .5f) Night else Day

internal enum class HudPanel {
    Navbar, Question, Reply, Composer, Pill, PillOpen, Directory, Effort, Selected, Shortcut, Voice, Send,
}

/** Record only the artwork. Text, selection and streaming updates never become part of the layer. */
private fun Modifier.artwork(paint: DrawScope.(width: Float, height: Float) -> Unit) = drawWithCache {
    val layer = obtainGraphicsLayer()
    layer.record {
        if (!size.isEmpty()) scale(density, pivot = Offset.Zero) {
            paint(size.width / density, size.height / density)
        }
    }
    onDrawBehind { drawLayer(layer) }
}

private fun DrawScope.glow(color: Color, x: Float, y: Float, rx: Float, ry: Float) {
    val origin = Offset(x, y)
    scale(1f, ry / rx, pivot = origin) {
        drawCircle(Brush.radialGradient(listOf(color, color.copy(0f)), origin, rx), rx, origin)
    }
}

// Keep the cache modifier stable across recompositions of the surrounding chat.
private val nightSky = Modifier.sky(Night)
private val daySky = Modifier.sky(Day)

internal fun Modifier.hudSky(colors: HudColors) = then(if (colors.dark) nightSky else daySky)

private fun Modifier.sky(colors: HudColors) = artwork { w, h ->
    drawRect(colors.space, size = Size(w, h))
    glow(if (colors.dark) Color(0x472663bd) else Color(0x2538bdf8), w * .33f, 144f, 166f, 96f)
    glow(if (colors.dark) Color(0x38f37230) else Color(0x32ffc278), w * .70f, 118f, 139f, 68f)
    glow(if (colors.dark) Color(0x40124587) else Color(0x189adfff), 0f, h * .49f, 252f, 208f)
    glow(if (colors.dark) Color(0x21994424) else Color(0x21ffc278), w, h * .57f, 171f, 245f)
    val grid = Path().apply {
        for (x in 14..w.toInt() step 24) {
            moveTo(x.toFloat(), 0f)
            lineTo(x.toFloat(), h)
        }
        for (y in 0..h.toInt() step 24) {
            moveTo(0f, y.toFloat())
            lineTo(w, y.toFloat())
        }
        repeat(4) {
            moveTo(0f, 273f + 22 * it)
            quadraticTo(w * .5f, 144f + it * 9, w, 178f + it * 7)
        }
        moveTo(0f, 157f)
        quadraticTo(w * .29f, 68f, w / 2, 74f)
        moveTo(w, 118f)
        quadraticTo(w * .73f, 177f, w / 2, 180f)
    }
    drawPath(grid, colors.cyan, if (colors.dark) .14f else .085f, Stroke(.65f))
    val stars = Random(412)
    repeat((w * h / 830).toInt()) { i ->
        val p = Offset(stars.nextFloat() * w, stars.nextFloat() * h)
        val color = if (i % 7 == 0) colors.amber else colors.ice
        drawCircle(color, .32f + stars.nextFloat() * .4f, p, if (colors.dark) .65f else .26f)
        if (i % 37 == 0) {
            glow(color.copy(.55f), p.x, p.y, 5f, 5f)
            drawLine(color, p - Offset(4f, 0f), p + Offset(4f, 0f), .5f)
            drawLine(color, p - Offset(0f, 4f), p + Offset(0f, 4f), .5f)
        }
    }
    translate(w / 2, 128f) {
        scale(minOf(1f, w / 412f), pivot = Offset.Zero) {
            drawReticle(colors)
            rotate(-12f, pivot = Offset.Zero) { drawDisk() }
        }
    }
}

private fun DrawScope.drawReticle(colors: HudColors) {
    val rim = Brush.horizontalGradient(listOf(colors.cyan, colors.ice, colors.amber), -56f, 56f)
    drawCircle(rim, 49.4f, Offset.Zero, .56f, Stroke(.55f))
    drawCircle(rim, 43.8f, Offset.Zero, .24f, Stroke(.4f))
    val graduations = Path().apply {
        for (angle in 0 until 360 step 3) {
            val r = when {
                angle % 30 == 0 -> 56f
                angle % 15 == 0 -> 54f
                else -> 52.5f
            }
            val x = cos(angle * PI / 180).toFloat()
            val y = sin(angle * PI / 180).toFloat()
            moveTo(x * 50.5f, y * 50.5f)
            lineTo(x * r, y * r)
        }
    }
    drawPath(graduations, rim, .84f, Stroke(.7f))
    repeat(2) { side ->
        val color = if (side == 0) colors.cyan else colors.amber
        scale(if (side == 0) 1f else -1f, 1f, pivot = Offset.Zero) {
            val trace = Path().apply {
                moveTo(-191f, 9.5f)
                lineTo(-107f, 9.5f)
                lineTo(-94f, -2.5f)
                lineTo(-44f, -2.5f)
                repeat(5) {
                    val x = -190f + it * 6
                    moveTo(x, if (it == 0) 3f else 7f)
                    lineTo(x, 13f)
                }
            }
            drawPath(trace, color, .65f, Stroke(.7f))
            drawCircle(color, 1.7f, Offset(-71f, -2.5f))
        }
        rotate(side * 180f, pivot = Offset.Zero) {
            drawArc(rim, -130f, 80f, false, Offset(-56f, -56f), Size(112f, 112f), .67f, Stroke(.8f))
            val marker = Path().apply {
                moveTo(-3f, -59f)
                lineTo(3f, -59f)
                lineTo(0f, -54f)
                close()
            }
            drawPath(marker, colors.ice)
        }
    }
}

/** The disk curves behind the lens, then crosses the foreground in front of its dark centre. */
private fun DrawScope.drawDisk() {
    val plasma = Brush.horizontalGradient(
        0f to Color(0x00295bff), .16f to Color(0xff388eff), .30f to Color(0xff71dcff),
        .39f to Color(0xffe8fcff), .49f to Color(0xffb2b2ff), .54f to Color(0xffffa8b4),
        .63f to Color(0xffffd798), .74f to Color(0xffff923f), 1f to Color(0x00ff6a29),
        startX = -102f, endX = 102f,
    )
    fun orbit(progress: Float, front: Boolean) = Path().apply {
        val outer = 47f + 54f * progress
        val inner = 19f + 8f * progress
        moveTo(-outer, 0f)
        if (front) {
            cubicTo(-outer, 7f + progress * 12f, outer, 10f + progress * 18f, outer, 0f)
        } else {
            cubicTo(-outer, -outer * .1f, -inner * 1.5f, -5f, -inner, -inner * .83f)
            cubicTo(-inner * .52f, -inner * 1.5f, inner * .6f, -inner * 1.4f, inner, -inner * .76f)
            cubicTo(inner * 1.5f, -3f, outer, -outer * .1f, outer, 0f)
            moveTo(-inner * 1.6f, 3f)
            cubicTo(-inner, 3f, -inner, inner * 1.2f, 0f, inner * 1.2f)
            cubicTo(inner, inner * 1.2f, inner, 4f, inner * 1.6f, 4f)
        }
    }
    for (front in listOf(false, true)) {
        val arc = orbit(.24f, front)
        for (i in 1..8) drawPath(arc, plasma, .54f / i, Stroke(i * 3f))
        repeat(31) {
            val t = it / 30f
            drawPath(orbit(t, front), plasma, .65f - t * .62f, Stroke(if (it % 3 == 0) .8f else .42f))
        }
        if (!front) {
            drawCircle(Color(0xff01030c), 21.6f, Offset.Zero)
            drawCircle(plasma, 21.6f, Offset.Zero, style = Stroke(1.1f))
        }
    }
    glow(Color(0xeddbfbff), -27f, 5f, 15f, 3f)
    glow(Color(0xe5ffc279), 28f, 5f, 12f, 3f)
    drawPath(orbit(.08f, true), Color.White, .89f, Stroke(.65f))
}

internal fun Modifier.hudPanel(colors: HudColors, panel: HudPanel) = artwork { w, h ->
    val dark = colors.dark
    val popover = panel == HudPanel.Directory || panel == HudPanel.Effort
    val framed = panel == HudPanel.Reply || popover
    val radius = when (panel) {
        HudPanel.Navbar -> 0f
        HudPanel.Pill, HudPanel.PillOpen -> 11f
        HudPanel.Selected -> 10f
        HudPanel.Effort -> 13f
        HudPanel.Question, HudPanel.Directory, HudPanel.Composer -> 14f
        else -> 12f
    }.let { CornerRadius(it) }
    val corner = if (panel == HudPanel.Question) CornerRadius(5f) else radius
    val outline = Path().apply {
        if (panel == HudPanel.Voice) {
            moveTo(0f, 0f)
            lineTo(w - 9f, 0f)
            lineTo(w, 9f)
            lineTo(w, h)
            lineTo(9f, h)
            lineTo(0f, h - 9f)
            close()
        } else {
            addRoundRect(RoundRect(0f, 0f, w, h, radius, corner, radius, radius))
        }
    }
    fun tones(start: Long, end: Long, dayStart: Long = 0xf5ffffff, dayEnd: Long = 0xf9edf6ff) =
        if (dark) listOf(Color(start), Color(end)) else listOf(Color(dayStart), Color(dayEnd))
    val fill = when (panel) {
        HudPanel.Navbar -> tones(0xce101f36, 0xca0a1428)
        HudPanel.Question -> tones(0xf018335a, 0xeb102445, 0xffdaeeff, 0xffc5def1)
        HudPanel.Reply -> tones(0xf00e1c33, 0xf5080f20)
        HudPanel.Composer -> tones(0xed132039, 0xf7090f20)
        HudPanel.Pill -> tones(0xff153353, 0xff10243e, 0xffe0f1ff, 0xffcce5f7)
        HudPanel.PillOpen -> tones(0xff164466, 0xff102740, 0xffc5def1, 0xffeefaff)
        HudPanel.Directory -> tones(0xfa0f1d33, 0xfa081123)
        HudPanel.Effort -> tones(0xfa132640, 0xfd0b162a)
        HudPanel.Selected, HudPanel.Voice -> tones(0xff433124, 0xff292528, 0xffffe4bc, 0xfffff7e9)
        HudPanel.Shortcut -> tones(0xd9112943, 0xee0b192f)
        HudPanel.Send -> tones(0xffbceeff, 0xff38bdf8, 0xff005172, 0xff00344b)
    }
    val edge = when (panel) {
        HudPanel.Selected, HudPanel.Voice -> colors.amber.copy(.64f)
        HudPanel.Effort, HudPanel.Directory, HudPanel.Pill -> colors.cyan.copy(.61f)
        HudPanel.PillOpen, HudPanel.Send -> colors.cyan
        HudPanel.Navbar -> colors.rule
        HudPanel.Composer -> colors.ice.copy(.46f)
        else -> colors.cyan.copy(.37f)
    }
    if (panel == HudPanel.PillOpen || panel == HudPanel.Send) {
        drawPath(outline, colors.cyan, .08f, Stroke(7f))
    }
    drawPath(outline, Brush.linearGradient(fill, end = Offset(w, h)))
    if (framed || panel == HudPanel.Composer) {
        clipPath(outline) {
            glow(if (dark) Color(0x70215887) else Color(0x409adfff), 12f, 0f, 252f, 123f)
            glow(if (dark) Color(0x27e69956) else Color(0x26ffc278), w, 0f, 166f, 149f)
            if (panel == HudPanel.Reply) drawField(colors, w, h)
        }
    }
    drawPath(outline, edge, style = Stroke(if (panel == HudPanel.PillOpen) 1.4f else 1f))
    if (panel == HudPanel.Voice) {
        val brackets = Path().apply {
            moveTo(1f, 11f)
            lineTo(1f, 1f)
            lineTo(11f, 1f)
            moveTo(w - 11f, h - 1f)
            lineTo(w - 1f, h - 1f)
            lineTo(w - 1f, h - 11f)
        }
        drawPath(brackets, colors.amber, style = Stroke(2f))
    }
    if (framed) drawFrame(colors, panel, w, h)
    if (panel == HudPanel.Question) {
        val light = Brush.horizontalGradient(listOf(colors.ice.copy(0f), colors.ice), w - 86f, w - 12f)
        drawLine(light, Offset(maxOf(10f, w - 86f), .7f), Offset(w - 12f, .7f), 1.5f)
    }
    if (panel == HudPanel.Composer || panel == HudPanel.Navbar || popover) {
        val y = if (panel == HudPanel.Navbar) h - .6f else .7f
        val scan = Brush.horizontalGradient(
            0f to colors.cyan.copy(.25f), .19f to colors.ice, .37f to colors.cyan.copy(.54f),
            .72f to colors.cyan.copy(.08f), 1f to colors.amber.copy(.6f), endX = w,
        )
        drawLine(scan, Offset(18f, y), Offset(w - 18f, y), 1.5f)
    }
}

private fun DrawScope.drawField(colors: HudColors, w: Float, h: Float) {
    val field = Path().apply {
        for (y in listOf(.14f, .28f, .45f, .65f)) {
            moveTo(0f, h * y)
            quadraticTo(w / 2, h * y + minOf(80f, h / 4), w, h * y)
        }
        for (i in -2..2) {
            moveTo(w * (.5f + i * .13f), 0f)
            lineTo(w * (.5f + i * .25f), h)
        }
    }
    drawPath(field, colors.ice, if (colors.dark) .1f else .055f, Stroke(.7f))
}

private fun DrawScope.drawFrame(colors: HudColors, panel: HudPanel, w: Float, h: Float) {
    val reply = panel == HudPanel.Reply
    for (right in listOf(false, true)) {
        val color = if (right) colors.amber else colors.cyan
        val x = if (right) w - .7f else .7f
        for (bottom in listOf(false, true)) {
            val y = if (bottom) h - .7f else .7f
            val dx = if (right) -1f else 1f
            val dy = if (bottom) -1f else 1f
            drawLine(color, Offset(x + dx * 3, y), Offset(x + dx * 14, y), 1.5f, alpha = .72f)
            drawLine(color, Offset(x, y + dy * 3), Offset(x, y + dy * 14), 1.5f, alpha = .72f)
        }
    }
    val start = if (reply) 56 else if (panel == HudPanel.Directory) 69 else 86
    val end = h.toInt() - if (reply) 52 else if (panel == HudPanel.Directory) 100 else 89
    for (y in start..end step 5) {
        val major = (y - start) % 25 == 0
        val length = if (!major) 3 else if (reply) 7 else 5
        drawLine(colors.cyan, Offset(w - 4f - length, y.toFloat()), Offset(w - 4f, y.toFloat()),
            .8f, alpha = if (major) .56f else .32f)
    }
    if (reply) {
        drawLine(colors.ice, Offset(21f, .7f), Offset(minOf(95f, w * .38f), .7f), 1.5f)
        drawLine(colors.amber, Offset(w * .80f, .7f), Offset(w - 25f, .7f), 1.5f, alpha = .7f)
    } else {
        repeat(8) {
            val x = w - 36f - 6f * it
            drawLine(colors.ice, Offset(x, .7f), Offset(x - 3f, 5f), 2.5f, alpha = .6f)
        }
    }
}

/** Decorative only. The containing radio row supplies its localized label and selection state. */
@Composable
internal fun EffortMeter(level: Int, selected: Boolean, modifier: Modifier = Modifier) {
    val colors = hudColors()
    val accent = if (selected) colors.amber else colors.cyan
    Canvas(modifier.size(64.dp, 14.dp)) {
        val stops = when {
            !colors.dark -> listOf(accent.copy(.78f), accent)
            selected -> listOf(Color(0xffffe8bf), accent, Color(0xfff79538))
            else -> listOf(Color(0xffc2efff), accent, Color(0xff20a9f2))
        }
        val lit = Brush.verticalGradient(stops, 0f, 10f)
        scale(size.width / 64f, size.height / 14f, pivot = Offset.Zero) {
            translate(3f, 2f) {
                drawContext.canvas.skew(-.21f, 0f)
                repeat(4) { i ->
                    val origin = Offset(i * 16f, 0f)
                    val cell = Size(12f, 10f)
                    val radius = CornerRadius(1.5f)
                    if (i < level) {
                        drawRoundRect(accent.copy(.18f), origin, cell, radius, Stroke(3f))
                        drawRoundRect(lit, origin, cell, radius)
                    } else {
                        drawRoundRect(accent.copy(.12f), origin, cell, radius)
                    }
                    drawRoundRect(accent.copy(.55f), origin, cell, radius, Stroke(.8f))
                }
            }
        }
    }
}
