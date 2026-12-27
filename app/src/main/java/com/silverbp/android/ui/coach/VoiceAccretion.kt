package com.silverbp.android.ui.coach

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The B1 disk viewed from 30 Schwarzschild radii, rolled 13° and tilted 8.5°.
 * Bake the light paths and periodic plasma once off the main thread. The GPU then
 * samples the two disk crossings at each pixel and advances the orbits in time.
 */
internal class VoiceAccretion {
    private val shader = RuntimeShader(DISK).apply {
        setInputBuffer("rays", lightPaths())
        setInputBuffer("plasma", plasma())
    }
    private val brush = ShaderBrush(shader)

    fun at(seconds: Float): ShaderBrush {
        shader.setFloatUniform("seconds", seconds)
        return brush
    }
}

private fun texture(width: Int, height: Int, pixels: IntArray, wrap: Shader.TileMode) =
    BitmapShader(
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888),
        wrap,
        Shader.TileMode.CLAMP,
    ).apply { setFilterMode(BitmapShader.FILTER_MODE_LINEAR) }

private fun lightPaths(): BitmapShader {
    // Integrate u'' = 1.5u² - u, u = inverse radius. Sample every quarter design
    // pixel in impact radius and every 1/64 radian, up to two half-orbits.
    val width = 1025
    val height = 404
    val pixels = IntArray(width * height)
    for (x in 0 until width) {
        var u = 1.0 / 30.0
        val initialSlope = 22.626642 / (x * .25).coerceAtLeast(.02)
        var last = u - initialSlope / 64 + (1.5 * u * u - u) / 8192
        for (y in 0 until height) {
            // Store u in the green and blue channels at 16-bit precision.
            pixels[y * width + x] = 0xff000000.toInt() or (u * 65_535).roundToInt()
            if (u > 0 && u < 1) {
                val next = 2 * u - last + (1.5 * u * u - u) / 4096
                last = u
                u = next.coerceIn(0.0, 1.0)
            }
        }
    }
    return texture(width, height, pixels, Shader.TileMode.CLAMP)
}

private fun smooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

private class NoiseBand(val rows: Int, val columns: Int, val weight: Float, random: Random) {
    private val grid = FloatArray((rows + 2) * columns) { random.nextFloat() }

    fun sample(angle: Float, radius: Float): Float {
        val x = (angle + radius * .8f) * columns
        val y = radius * rows
        val left = x.toInt() % columns
        val right = (left + 1) % columns
        val fx = smooth(x - floor(x))
        val fy = smooth(y - floor(y))
        val i = y.toInt() * columns
        return (grid[i + left] * (1 - fx) + grid[i + right] * fx) * (1 - fy) +
            (grid[i + columns + left] * (1 - fx) + grid[i + columns + right] * fx) * fy
    }
}

private fun plasma(): BitmapShader {
    val random = Random(20261)
    val bands = arrayOf(
        NoiseBand(9, 5, .90f, random), NoiseBand(22, 9, .80f, random),
        NoiseBand(52, 14, .72f, random), NoiseBand(118, 24, .62f, random),
        NoiseBand(250, 46, .50f, random), NoiseBand(420, 150, .30f, random),
    )
    val width = 512
    val height = 640
    val pixels = IntArray(width * height)
    for (y in 0 until height) {
        for (x in 0 until width) {
            var sum = 0f
            var fine = 0f
            for (band in bands) {
                val noise = band.sample(x / width.toFloat(), y / (height - 1f))
                sum += noise * band.weight
                if (band.rows > 100) fine += noise
            }
            val a = smooth((sum / 3.84f - .30f) / .40f)
            val b = smooth((fine - 1.55f) / .80f)
            val v = .035f + 1.15f * a * a + .55f * b * b * b
            pixels[y * width + x] = 0xff000000.toInt() or (v * 144).roundToInt()
        }
    }
    // Two radially filtered levels keep grazing rays from aliasing across bands.
    fun blur(radius: Int, channel: Int) {
        for (x in 0 until width) {
            fun intensity(y: Int) = pixels[y.coerceIn(0, height - 1) * width + x] and 255
            var sum = (-radius..radius).sumOf { intensity(it) }
            for (y in 0 until height) {
                val i = y * width + x
                pixels[i] = pixels[i] or ((sum / (radius * 2 + 1)) shl channel)
                sum += intensity(y + radius + 1) - intensity(y - radius)
            }
        }
    }
    blur(2, 8)
    blur(10, 16)
    return texture(width, height, pixels, Shader.TileMode.REPEAT)
}

private const val DISK = """
uniform shader rays;
uniform shader plasma;
uniform float seconds;

float inverseRadius(float2 uv) {
    return dot(float2(rays.eval(uv).gb), float2(256., 1.)) / 257.;
}

float3 spectrum(float g) {
    float3 c = mix(float3(.42,.085,.014), float3(.86,.25,.045), smoothstep(.45,.60,g));
    c = mix(c, float3(1.05,.42,.13), smoothstep(.60,.74,g));
    c = mix(c, float3(.82,.26,.52), smoothstep(.74,.88,g));
    c = mix(c, float3(.44,.30,1.), smoothstep(.88,1.,g));
    c = mix(c, float3(.20,.46,1.12), smoothstep(1.,1.12,g));
    c = mix(c, float3(.36,.76,1.2), smoothstep(1.12,1.25,g));
    return mix(c, float3(.8,1.,1.2), smoothstep(1.25,1.45,g));
}

// Crossfade two phases of Keplerian rotation to keep the filaments coherent.
float emission(float r, float phi, float footprint) {
    float rate = 26. * .334225 * pow(3./r, 1.5);
    float a = fract(seconds/26. + .5);
    float b = fract(a + .5);
    float y = log(r/2.75) * (639./1.404313) + .5;
    float x = phi / 6.283185;
    float3 v1 = float3(plasma.eval(float2(512.*(x - (a-.5)*rate), y)).rgb);
    float3 v2 = float3(plasma.eval(float2(512.*(x - (b-.5)*rate), y)).rgb);
    float3 v = mix(v1, v2, abs(2.*a-1.));
    float level = mix(v.b, v.g, smoothstep(.9,3.,footprint));
    return mix(level, v.r, smoothstep(4.,14.,footprint)) * 1.77;
}

half4 main(float2 p) {
    float2 delta = float2(p.x - 215., 138. - p.y);
    float rho = max(.001, length(delta));
    float2 e = delta / rho;
    float ax = dot(e, float2(.974370,.224951));
    float ay = dot(e, float2(-.224951,.974370));
    float psi = atan(.147809, -.989016*ay);
    float phi = atan(ay, .147809*ax);
    float angularMomentum = -30.512858 * rho * .989016 * ax / sqrt(476657. + rho*rho);
    float3 light = float3(0.);
    float transmission = 1.;
    for (int i = 0; i < 2; i++) {
        float2 uv = float2(rho*4., (psi + float(i)*3.141593)*64.) + .5;
        // Unpack before interpolation. Filtering the high and low bytes
        // independently on 8-bit GPUs would quantize the grid and thin filaments.
        float2 xy = floor(uv - .5) + .5;
        float2 f = uv - xy;
        float u00 = inverseRadius(xy);
        float u10 = inverseRadius(xy + float2(1.,0.));
        float u01 = inverseRadius(xy + float2(0.,1.));
        float u11 = inverseRadius(xy + 1.);
        float u0 = mix(u00, u10, f.x);
        float u1 = mix(u01, u11, f.x);
        float u = mix(u0, u1, f.y);
        float r = 1./max(.001, u);
        float dphi = .147809 / max(.001, rho*(.021848*ax*ax + ay*ay));
        float du = length(float2(mix(u10-u00,u11-u01,f.y), (u1-u0)*16.*ax*dphi));
        if (r > 2.75 && r < 11.2) {
            float g = sqrt(1.-1.5*u) / max(.15, 1.-sqrt(.5*u*u*u)*angularMomentum);
            float edge = smoothstep(2.75,3.13,r) * (1.-smoothstep(6.2,11.2,r));
            float power = edge * pow(3.4*u,1.25) * pow(g,2.25) * (i==0 ? 3.1 : 3.875);
            float v = emission(r, phi + float(i)*3.141593, 455.*du*r);
            light += transmission * spectrum(g*(1.1-.025*r)) * power * (v + .09);
            transmission *= 1.-.9*edge;
        } else if (r >= 11.2 && r < 25.) {
            // The grid is in the disk plane, so the same light paths bend its lines.
            float dr = max(.001, 4.*du*r*r);
            float d = min(min(abs(r-12.6),abs(r-15.)),min(abs(r-18.4),abs(r-23.)));
            float grid = max(0., 1.-d/(.66*dr));
            if (r > 12.6 && dphi < .05) {
                float spoke = abs(fract(phi/.174533+.5)-.5)*.174533;
                grid = max(grid, .6-spoke/dphi);
            }
            light += float3(.10,.20,.34) * transmission * grid * (1.-smoothstep(13.,25.,r));
        }
    }
    float d = rho - 59.55;
    float ring = 1.55*exp(-d*d/.42) + .17*exp(-abs(d)/(d>0. ? 3.2 : .9));
    float g = .98-.33*ax;
    light += ring * transmission * pow(g,2.2) * (.85*spectrum(g)+.16);
    light += max(0., dot(light,float3(.3,.5,.2))-.85)*.42;
    float3 rgb = 1.-exp(-1.32*light);
    float alpha = max(max(rgb.r, max(rgb.g,rgb.b)), 1.-transmission*smoothstep(58.5,59.3,rho));
    return half4(half3(rgb), half(alpha));
}
"""
