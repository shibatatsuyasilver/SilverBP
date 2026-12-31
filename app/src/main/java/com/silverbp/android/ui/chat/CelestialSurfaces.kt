package com.silverbp.android.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// Leave a 12-unit margin for the surface to move under the spherical mask.
private val sphere by lazy { Path().apply { addOval(Rect(Offset.Zero, 100f)) } }

// A shared cloud mask. Successive finer grains break up the edges of the broad patches.
private val grain by lazy {
    celestialTexture(112) {
        val random = Random(61)
        repeat(5) { octave ->
            val radius = 24f / (1 shl octave)
            val brush = Brush.radialGradient(
                listOf(Color.White.copy(.55f), Color.Transparent), Offset.Zero, radius,
            )
            repeat(96 shl octave) {
                translate(random.nextFloat() * 240 - 120, random.nextFloat() * 240 - 120) {
                    drawCircle(brush, radius, Offset.Zero)
                }
            }
        }
    }
}

private val lunarSurface by lazy {
    celestialTexture(112) {
        drawRect(Color(0xFFE1E2E8), Offset(-112f, -112f), Size(224f, 224f))
        val basalt = Brush.radialGradient(
            0f to Color(0xA042444D), .48f to Color(0x8F484852), 1f to Color(0x00484852),
            center = Offset.Zero, radius = 1f,
        )
        fun mare(x: Float, y: Float, rx: Float, ry: Float) {
            translate(x, y) { scale(rx, ry, Offset.Zero) { drawCircle(basalt, 1f, Offset.Zero) } }
        }
        mare(-34f, -24f, 42f, 34f) // Imbrium
        mare(10f, -26f, 35f, 28f) // Serenitatis
        mare(33f, -2f, 32f, 32f) // Tranquillitatis
        mare(-53f, 6f, 30f, 45f) // Procellarum
        mare(54f, -20f, 18f, 17f) // Crisium
        drawCelestialTexture(grain, .19f, Color(0xFF383A43))
        rotate(83f, Offset.Zero) { drawCelestialTexture(grain, .22f, Color.White) }

        val random = Random(108)
        val crater = Brush.radialGradient(
            0f to Color(0x641A1A21), .44f to Color(0x3C1A1A21), .68f to Color(0x001A1A21),
            .78f to Color(0x66FFFFFF), 1f to Color(0x00FFFFFF), center = Offset.Zero, radius = 1f,
        )
        repeat(136) { index ->
            val angle = random.nextFloat() * 360f
            val r = sqrt(random.nextFloat()) * 99f
            val depth = sqrt(1f - r * r / 10000f)
            val radius = if (index < 42) 3f + random.nextFloat() * 11f else 1f + random.nextFloat() * 2f
            // Craters facing away from the viewer are foreshortened along the radius.
            rotate(angle, Offset.Zero) {
                translate(r, 0f) {
                    scale(radius * depth, radius, Offset.Zero) {
                        drawCircle(crater, 1f, Offset.Zero, alpha = .4f + .55f * random.nextFloat())
                    }
                }
            }
        }
        val tycho = Offset(-14f, 53f)
        val ejecta = celestialGlow(Color.White)
        repeat(9) { i ->
            rotate(i * 40f + random.nextFloat() * 8f, tycho) {
                scale(1f, .12f, tycho) {
                    drawCelestialGlow(ejecta, tycho + Offset(11f, 0f), 17f + random.nextFloat() * 12f, .47f)
                }
            }
        }
        drawCelestialGlow(ejecta, tycho, 8f)
    }
}

private val lunarLimb = Brush.radialGradient(
    .23f to Color.Transparent, .84f to Color(0x14101C31), 1f to Color(0x41101C31),
    center = Offset.Zero, radius = 100f,
)

private val lunarHalo = Brush.radialGradient(
    .79f to Color(0xFFDDE5FF), .85f to Color(0x40ABBDE4), 1f to Color(0x00ABBDE4),
    center = Offset.Zero, radius = 125f,
)

internal fun DrawScope.drawMoon(progress: Float, time: Float) {
    drawCircle(lunarHalo, 125f, Offset.Zero, alpha = .06f + .30f * progress)
    clipPath(sphere) {
        translate(9f - 18f * progress + sin(time * .26f), 0f) { drawCelestialTexture(lunarSurface) }
        drawCircle(lunarLimb, 100f, Offset.Zero)
        // The projected day/night boundary is a half ellipse with signed width R cos(phase).
        // Sample a small fan of sun directions for a penumbra that narrows at both cusps.
        val phase = (.8f - .15f * progress) * (1f - progress) * PI.toFloat()
        if (phase > 0f) rotate(3f, Offset.Zero) {
            val shadow = Path()
            val bounds = Rect(Offset.Zero, 100f)
            var coverage = 0f
            for (i in 1..20) {
                val t = i / 20f
                val x = 100f * cos((phase + .09f - .18f * t).coerceAtLeast(0f))
                shadow.reset()
                shadow.arcTo(bounds, -90f, 180f, true)
                shadow.cubicTo(.552285f * x, 100f, x, 55.2285f, x, 0f)
                shadow.cubicTo(x, -55.2285f, .552285f * x, -100f, 0f, -100f)
                shadow.close()
                // Smoothstep the cumulative shadow, retaining 10% earthshine.
                val target = .9f * t * t * (3f - 2f * t)
                drawPath(shadow, Color(0xFF03060C), alpha = (target - coverage) / (1f - coverage))
                coverage = target
            }
        }
    }
    drawCircle(Color.White.copy(.06f + progress * .3f), 99.7f, Offset.Zero, style = Stroke(.6f))
}

private val continents by lazy {
    celestialTexture(112) {
        val random = Random(41)
        // Subdivide each segment and displace its midpoint to form irregular coastlines.
        fun coast(vararg points: Int) {
            val path = Path()
            fun edge(x: Float, y: Float, u: Float, v: Float, jitter: Float) {
                if (jitter < .2f) {
                    path.lineTo(u, v)
                    return
                }
                val mx = (x + u) * .5f + (random.nextFloat() - .5f) * jitter
                val my = (y + v) * .5f + (random.nextFloat() - .5f) * jitter
                edge(x, y, mx, my, jitter * .45f)
                edge(mx, my, u, v, jitter * .45f)
            }
            path.moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) {
                edge(
                    points[i - 2].toFloat(), points[i - 1].toFloat(),
                    points[i].toFloat(), points[i + 1].toFloat(), 4f,
                )
            }
            path.close()
            drawPath(path, Color(0x40213238), style = Stroke(3f))
            drawPath(path, Color(0xFF212933))
        }
        coast(
            -65, -41, -50, -57, -35, -71, -14, -62, 15, -69, 50, -65, 76, -46,
            70, -37, 76, -21, 56, -9, 59, 5, 51, 11, 43, -8, 32, 9, 21, -14,
            8, -17, 14, -10, 2, -5, -12, -23, -34, -31, -43, -40, -55, -35,
        )
        coast(
            -74, 4, -60, -26, -34, -26, -15, -20, -6, -4, 1, -3, -17, 24,
            -23, 46, -42, 60, -53, 29, -54, 13, -68, 14,
        )
        coast(76, -31, 82, -48, 84, -38, 80, -30)
        coast(9, 18, 7, 36, 2, 40, 3, 27)
        coast(46, 15, 68, 19, 72, 25, 61, 24)
    }
}

private class City(x: Float, y: Float, val radius: Float) {
    val at = Offset(x, y)
}

private val cities = listOf(
    City(-43f, -50f, 8f), City(-23f, -47f, 9f), City(-30f, -35f, 5f), // Europe
    City(-16f, -17f, 4f), City(-17f, -10f, 2f), City(-17f, -3f, 2.5f), // Nile
    City(6f, -24f, 6.5f), City(30f, -18f, 10f), City(32f, -3f, 6f), // Gulf and India
    City(56f, -34f, 9f), City(67f, -21f, 6f), City(79f, -38f, 4f), // East Asia
    City(53f, 6f, 5f), City(-30f, 34f, 5f),
)

private val cityLights by lazy {
    celestialTexture(112) {
        val random = Random(77)
        val cluster = celestialGlow(Color(0x97FFA832))
        for (city in cities) {
            fun scatter() = (random.nextFloat() - random.nextFloat()) * city.radius * 1.45f
            repeat((city.radius * 1.5f).toInt()) {
                val centre = city.at + Offset(scatter(), scatter())
                drawCelestialGlow(cluster, centre, city.radius * .64f)
                repeat(9) {
                    val at = centre + Offset(scatter(), scatter()) * .42f
                    val r = .23f + .75f * random.nextFloat()
                    drawCircle(Color(0x52FFB737), r * 1.7f, at)
                    drawCircle(Color(0xFFFFF4BE), r, at)
                }
            }
        }
    }
}

private val cityBloom = celestialGlow(Color(0xFFFFB337))

private val atmosphere = Brush.radialGradient(
    .75f to Color(0xFF60A5FA), .795f to Color(0xAE3B82F6),
    .87f to Color(0x302365EF), 1f to Color(0x002365EF),
    center = Offset.Zero, radius = 131f,
)

private val fresnel = Brush.radialGradient(
    .72f to Color.Transparent, .87f to Color(0x191651AA), .94f to Color(0x4B1763DA),
    .985f to Color(0xCC1081FF), 1f to Color(0xFF48CFFF),
    center = Offset.Zero, radius = 101f,
)

internal fun DrawScope.drawPlanet(progress: Float, time: Float) {
    drawCircle(atmosphere, 131f, Offset.Zero, alpha = .42f + .58f * progress)
    drawCircle(Color(0xFF071025), 100f, Offset.Zero)
    clipPath(sphere) {
        translate(6f - 12f * progress - 5f * sin(.31f * time), 0f) {
            drawCelestialTexture(continents)
            drawCelestialTexture(grain, .12f, Color(0xFF566080))
            for ((i, city) in cities.withIndex()) {
                val pulse = sin(time * 2f + i * 1.2f)
                drawCelestialGlow(
                    cityBloom, city.at, city.radius * (1.2f + 1.3f * progress),
                    alpha = .07f + progress * (.38f + .04f * pulse),
                )
            }
            drawCelestialTexture(cityLights, .20f + .80f * progress)
        }
    }
    drawCircle(fresnel, 101f, Offset.Zero, alpha = .49f + .51f * progress)
    drawCircle(
        Color(0xFF65ECFF).copy(.28f + .65f * progress), 99f, Offset.Zero,
        style = Stroke(1.2f + 2.1f * progress),
    )
}

private val prominenceAngles = floatArrayOf(20f, 81f, 146f, 221f, 301f)
private val prominenceLayers = arrayOf(
    Color(0x3DFF5205) to Stroke(16f),
    Color(0x60FF660A) to Stroke(10f),
    Color(0xAFFF880E) to Stroke(6f),
    Color(0xDEFFBE38) to Stroke(2.5f),
    Color(0xFFFFE968) to Stroke(.7f),
)

private val corona = Brush.radialGradient(
    .64f to Color(0xFFFF9A12), .68f to Color(0xF5FF7210), .71f to Color(0x95FF610B),
    .77f to Color(0x39F85606), 1f to Color(0x00F44808),
    center = Offset.Zero, radius = 150f,
)

private val photosphere = Brush.radialGradient(
    0f to Color(0xFFFFFA66), .68f to Color(0xFFFFF549), .93f to Color(0xFFFFD22A),
    1f to Color(0xFFFF9412), center = Offset.Zero, radius = 100f,
)

private val eclipse = Brush.radialGradient(
    0f to Color(0xFF020306), .77f to Color(0xFF020306), 1f to Color(0x00020306),
    center = Offset.Zero, radius = 132f,
)

internal fun DrawScope.drawSun(progress: Float, time: Float) {
    val intensity = .56f + .44f * progress
    drawCircle(corona, 150f, Offset.Zero, alpha = intensity)
    val arc = Path()
    prominenceAngles.forEachIndexed { i, angle ->
        rotate(angle + 1.5f * time, Offset.Zero) {
            val height = 107f + 3f * sin(1.8f * time + 4f * i)
            arc.reset()
            arc.moveTo(90f, -30f)
            arc.cubicTo(height + 6f, -21f, height + 7f, 19f, 90f, 32f)
            for ((color, stroke) in prominenceLayers) {
                drawPath(arc, color, alpha = intensity, style = stroke)
            }
        }
    }
    drawCircle(photosphere, 100f, Offset.Zero)
    clipPath(sphere) {
        // Convection from drifting layers at different scales and angular velocities.
        rotate(time * 3f, Offset.Zero) {
            translate(sin(time * .41f) * 8f, 0f) { drawCelestialTexture(grain, .66f, Color(0xFFFF7C0E)) }
        }
        rotate(-time * 2f + 49f, Offset.Zero) {
            scale(1.4f, 1.4f, Offset.Zero) { drawCelestialTexture(grain, .79f, Color(0xFFFFFE77)) }
        }
        rotate(time * 1.5f + 120f, Offset.Zero) { drawCelestialTexture(grain, .56f, Color(0xFFFFFF42)) }
    }
    if (progress < .96f) {
        // Fade the occluder beyond the corona so it never covers the neighbouring model.
        val at = Offset(20f + progress * 215f, 4f)
        drawCircle(eclipse, 95f, at, alpha = .42f)
        drawCircle(eclipse, 94f, at)
    }
}
