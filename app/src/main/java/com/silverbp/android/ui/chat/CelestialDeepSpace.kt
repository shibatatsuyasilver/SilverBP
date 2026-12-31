package com.silverbp.android.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

private val cobalt = celestialGlow(Color(0xFF426AFF))
private val lavender = celestialGlow(Color(0xFFB3A6FF))
private val ice = celestialGlow(Color(0xFFD1EDFF))
private val ember = celestialGlow(Color(0xFFFFBC8D))

private fun spiralPoint(u: Float, offset: Float, twist: Float = 3.5f): Offset {
    val angle = twist * ln(u + .13f) + offset
    return Offset(cos(angle), sin(angle)) * (146f * u)
}

private val galacticDust by lazy {
    celestialTexture(175) {
        val random = Random(101)
        drawCelestialGlow(cobalt, Offset.Zero, 150f, .25f)
        // Two dominant logarithmic ribbons, crossed by four fainter, tighter arms.
        repeat(6) { arm ->
            val primary = arm < 2
            val phase = if (primary) arm * PI.toFloat() else arm * PI.toFloat() / 2f - .55f
            val steps = if (primary) 260 else 155
            repeat(steps) { i ->
                val u = .04f + .96f * i / steps
                val fog = spiralPoint(u, phase, if (primary) 3.5f else 3.64f)
                val knot = fog + Offset(random.nextFloat() - .5f, random.nextFloat() - .5f) * (7f + u * 15f)
                val light = (if (primary) .20f else .072f) * (1f - .92f * u)
                drawCelestialGlow(cobalt, fog, 21f + 6f * u, light * .55f)
                drawCelestialGlow(if (i % 3 == 0) ice else lavender, knot, 5f + 12f * random.nextFloat(), light)
                drawCelestialGlow(ice, knot, 1.5f + 3f * random.nextFloat(), light * .75f)
            }
        }
    }
}

private class Star(val position: Offset, val size: Float, val light: Float)

private val spiralStars by lazy {
    val random = Random(99)
    List(380) { i ->
        val u = .055f + .94f * random.nextFloat()
        val scatter = (random.nextFloat() + random.nextFloat() + random.nextFloat() - 1.5f) * (.18f + .50f * u)
        val point = spiralPoint(u, (i % 2) * PI.toFloat() + scatter)
        Star(point, if (i % 7 == 0) 1.16f else .68f, (.65f + .35f * random.nextFloat()) * (1f - .48f * u))
    }
}

private val stellarCore = Brush.radialGradient(
    0f to Color.White, .37f to Color.White, .50f to Color(0xFDF2F6FF),
    .62f to Color(0xD5C7D5FF), .79f to Color(0x616F91FF), 1f to Color(0x004365FF),
    center = Offset.Zero, radius = 68f,
)

internal fun DrawScope.drawGalaxy(progress: Float, time: Float) {
    val expansion = .36f + .68f * progress
    val turn = -.30f * time
    val c = cos(turn)
    val s = sin(turn)
    rotate(22.92f, Offset.Zero) {
        scale(expansion, expansion * .56f, Offset.Zero) {
            rotate(turn * 180f / PI.toFloat(), Offset.Zero) {
                drawCelestialTexture(galacticDust, .46f + .54f * progress)
            }
        }
        // Project each star individually so even a nearly edge-on arm has round, sharp stars.
        spiralStars.forEachIndexed { i, star ->
            val visibility = ((240f + 160f * progress - i) / 20f).coerceIn(0f, 1f)
            if (visibility > 0f) {
                val p = star.position
                val at = Offset(p.x * c - p.y * s, (p.x * s + p.y * c) * .56f) * expansion
                val alpha = star.light * visibility * (.88f + .12f * sin(i * 2.7f + time * 1.6f))
                if (i % 21 == 0) drawCelestialGlow(ice, at, 4.8f, alpha * .7f)
                drawCircle(if (i % 7 == 0) Color.White else Color(0xFFAFBEFF), star.size, at, alpha)
            }
        }
        scale(expansion, expansion * .56f, Offset.Zero) {
            drawCircle(stellarCore, 68f, Offset.Zero)
        }
    }
    drawCelestialGlow(ice, Offset.Zero, 24f, .45f)
}

private val diskHeat = Brush.radialGradient(
    0f to Color.Transparent, .28f to Color(0x00FFDCBD), .36f to Color(0xFFFFFAF7),
    .58f to Color(0xFFFFF6F2), .74f to Color(0xDFEACFC4), .88f to Color(0x73B37F68),
    1f to Color(0x00D58659), center = Offset.Zero, radius = 162f,
)

private val accretionDisk by lazy {
    celestialTexture(170) {
        val random = Random(47)
        drawCircle(diskHeat, 162f, Offset.Zero)
        // Broad turbulent streams. Angular harmonics meet at the seam after one orbit.
        val streams = Brush.sweepGradient(
            listOf(Color(0x00FFEBE4), Color.White, Color(0x52FFD8BE), Color.White, Color(0x00FFEBE4)),
            Offset.Zero,
        )
        repeat(12) { i ->
            val lane = Path()
            for (j in 0..180) {
                val a = j * PI.toFloat() / 90f
                val radius = 64f + i * 8f + 4f * sin(3f * a + i) + 1.6f * cos(7f * a - i)
                val x = radius * cos(a)
                val y = radius * sin(a)
                if (j == 0) lane.moveTo(x, y) else lane.lineTo(x, y)
            }
            lane.close()
            rotate(47f * i, Offset.Zero) {
                drawPath(lane, Color(0x44392725), style = Stroke(10f))
                drawPath(lane, streams, alpha = .90f - i * .055f, style = Stroke(7f))
                drawPath(lane, Color(0x66FFFAF8), style = Stroke(1.3f))
            }
        }
        // Dust lanes break up the white-hot inner annulus. Narrow streaks catch the light.
        repeat(420) { i ->
            val u = random.nextFloat()
            val r = 60f + 96f * u
            val width = if (i < 60) 3f + 7f * random.nextFloat() else .5f + 1.6f * random.nextFloat()
            val dark = i % 4 == 0
            val tint = when {
                dark -> Color(0xFF341F21)
                i % 3 == 0 -> Color(0xFFFFCEB0)
                else -> Color.White
            }
            drawArc(
                tint, random.nextFloat() * 360f, 4f + 73f * random.nextFloat(), false,
                Offset(-r, -r), Size(2f * r, 2f * r),
                alpha = (.10f + random.nextFloat() * .55f) * (if (dark) u else 1f - u * u),
                style = Stroke(width, cap = StrokeCap.Round),
            )
        }
    }
}

private val photonGlow = Brush.radialGradient(
    0f to Color.Transparent, .50f to Color.Transparent, .54f to Color.White,
    .57f to Color(0xFFFFF8F0), .62f to Color(0xAAD7AB93), .70f to Color(0x32F7B890),
    1f to Color(0x00FFDFC2), center = Offset.Zero, radius = 68f,
)

internal fun DrawScope.drawBlackHole(spin: Float, time: Float) {
    val flare = spin.coerceIn(0f, 1f)
    drawCelestialGlow(ember, Offset.Zero, 150f, .12f + flare * .20f)
    rotate(-5.73f, Offset.Zero) {
        scale(1f, .36f, Offset.Zero) {
            drawCelestialGlow(ember, Offset.Zero, 184f, .4f + .4f * flare)
            rotate(time * 28.65f, Offset.Zero) {
                drawCelestialTexture(accretionDisk)
                drawCelestialGlow(ice, Offset(100f, 0f), 62f, .48f + .5f * flare)
            }
            // Doppler brightening stays on the approaching side as the filaments rotate.
            drawCelestialGlow(ice, Offset(88f, -8f), 85f, .69f + .30f * flare)
            if (flare > 0f) drawCircle(diskHeat, 162f, Offset.Zero, flare * .9f)
        }
        drawCircle(photonGlow, 68f, Offset.Zero)
        // The far side folds around the shadow into a bright upper and a dimmer lower arc.
        repeat(2) { side ->
            val y = if (side == 0) -1f else 1f
            val intensity = (if (side == 0) .8f else .42f) + .18f * flare
            repeat(5) { band ->
                val rx = 47f + band * 1.4f
                val ry = 39f + band * 1.5f
                drawArc(
                    Color(0xFFFFF4E8), -6f * y, 192f * y, false, Offset(-rx, -ry), Size(2f * rx, 2f * ry),
                    alpha = intensity * (1f - band * .19f), style = Stroke(if (band < 2) 3.5f else 1.1f),
                )
            }
        }
    }
    drawCircle(Color.Black, 36f, Offset.Zero)
    drawCircle(Color(0xFFFFFEFC), 37f, Offset.Zero, style = Stroke(2f))
}

private fun nebulaRidge(x: Float) = sin(x * .038f) * 26f

private val nebula by lazy {
    celestialTexture(164) {
        val random = Random(381)
        val gas = listOf(celestialGlow(Color(0xFF28D8FF)), celestialGlow(Color(0xFFD54AFF)), lavender, cobalt)
        val shadow = celestialGlow(Color(0xFF100928))
        repeat(720) { i ->
            val x = (random.nextFloat() - .5f) * 236f
            val envelope = 1f - x * x / (118f * 118f)
            val channel = nebulaRidge(x)
            val dy = (random.nextFloat() - .5f) * (45f + 76f * envelope)
            val center = Offset(x, channel + dy)
            val color = when {
                i % 5 < 2 -> gas[if (x + dy > 0f) 0 else 1]
                else -> gas[2 + i % 2]
            }
            drawCelestialGlow(color, center, 7f + random.nextFloat() * 31f, .16f * envelope)
            if (i % 4 == 0) drawCelestialGlow(shadow, Offset(x, channel + dy * .42f), 20f, .33f * envelope)
        }
    }
}

private val embeddedStars by lazy {
    val random = Random(7)
    List(146) {
        val x = (random.nextFloat() - .5f) * 210f
        val p = Offset(x, nebulaRidge(x) + (random.nextFloat() - random.nextFloat()) * 70f)
        Star(p, .45f + random.nextFloat(), .38f + .62f * random.nextFloat())
    }
}

internal fun DrawScope.drawNebula(time: Float) {
    rotate(-26f + 3f * sin(time * .17f), Offset.Zero) {
        drawCelestialTexture(nebula)
        embeddedStars.forEachIndexed { i, star ->
            val light = star.light * (.79f + .21f * sin(time * 1.7f + i * 3.8f))
            if (i % 6 == 0) drawCelestialGlow(ice, star.position, star.size * 6f, light)
            drawCircle(Color(0xFFEDF1FF), star.size, star.position, light)
        }
    }
}
