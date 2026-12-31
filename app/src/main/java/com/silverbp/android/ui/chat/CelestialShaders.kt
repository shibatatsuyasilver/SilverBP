package com.silverbp.android.ui.chat

import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas

/**
 * Only the moving fine detail is shaded. Coordinates are local to the body with radius 100,
 * just like the Canvas artwork. Keep shader instances local to the picker and reuse uniforms.
 */
internal class CelestialShaders {
    private val programs = mutableMapOf<CelestialBody, RuntimeShader?>()
    private val paint = Paint()

    fun draw(canvas: Canvas, body: CelestialBody, tint: Color, progress: Float, time: Float, spin: Float) {
        val native = canvas.nativeCanvas
        if (Build.VERSION.SDK_INT < 33 || !native.isHardwareAccelerated) return
        val source = when (body) {
            CelestialBody.Sun -> SOLAR
            CelestialBody.Planet -> ATMOSPHERE
            CelestialBody.Galaxy -> SPIRAL
            CelestialBody.BlackHole -> LENS
            CelestialBody.ElementTile -> EXCITATION
            else -> return
        }
        try {
            if (body !in programs) programs[body] = RuntimeShader(PREAMBLE + source)
            val shader = programs[body] ?: return
            shader.setFloatUniform("motion", if (body == CelestialBody.BlackHole) spin else progress, time)
            if (body == CelestialBody.ElementTile) shader.setFloatUniform("tint", tint.red, tint.green, tint.blue)
            paint.shader = shader
            native.drawRect(-180f, -180f, 180f, 180f, paint)
        } catch (_: RuntimeException) {
            // Some device drivers reject a shader. Don't compile it again on every frame.
            programs[body] = null
        }
    }
}

private const val PREAMBLE = """
    uniform float2 motion;

    half4 light(float3 rgb, float alpha) {
        float a = clamp(alpha, 0.0, 1.0);
        return half4(rgb * a, a);
    }

    float hash21(float2 v) {
        float3 p = fract(v.xyx * float3(.1031, .1030, .0973));
        p += dot(p, p.yzx + 33.33);
        return fract((p.x + p.y) * p.z);
    }

    float grain(float2 q) {
        float2 i = floor(q);
        float2 f = fract(q);
        f = f * f * (3.0 - 2.0 * f);
        float a = mix(hash21(i), hash21(i + float2(1, 0)), f.x);
        float b = mix(hash21(i + float2(0, 1)), hash21(i + float2(1, 1)), f.x);
        return mix(a, b, f.y);
    }
"""

private const val SOLAR = """
    half4 main(float2 xy) {
        float2 q = xy * .01;
        float r = length(q);
        float p = motion.x;
        float t = motion.y;
        float eclipse = smoothstep(.935, .952, length(q - float2(.20 + 2.15*p, .04)));
        float2 drift = float2(cos(t * .29), sin(t * .35));
        float n = grain(q*8.0 + drift) * .58 + grain(q*22.0 - drift) * .29 + grain(q*59.0) * .13;
        float cells = (1.0 - smoothstep(.96, 1.0, r)) * .28;
        float stream = grain(q/max(.01, r) * 30.0 + drift);
        float corona = exp(-abs(r - 1.0) * (9.0 + 16.0*stream));
        float3 color = mix(float3(1,.32,.02), float3(1,1,.55), smoothstep(.25,.76,n));
        return light(color, eclipse * (cells + corona * (.2 + .46*stream)) * (.65 + .35*p));
    }
"""

private const val ATMOSPHERE = """
    half4 main(float2 xy) {
        float2 q = xy * .01;
        float r = length(q);
        float wind = grain(q * 7.0 + motion.y * .12);
        float fresnel = pow(min(r, 1.0), 15.0) * exp(-max(0.0, r-1.0)*23.0);
        float rim = exp(-abs(r-.998)*85.0);
        float3 tint = mix(float3(.07,.32,1), float3(.48,.98,1), rim);
        return light(tint, (rim*.54 + fresnel*(.21 + .27*wind)) * (.45+.55*motion.x));
    }
"""

private const val SPIRAL = """
    half4 main(float2 xy) {
        float2 q = float2(dot(xy,float2(.921,.389)), dot(xy,float2(-.389,.921))/.56);
        q /= 146.0 * (.36 + .68*motion.x);
        float u = length(q);
        float theta = atan(q.y, q.x+.0001) - 3.5*log(u+.13) + motion.y*.30;
        float dust = grain(q*24.0 + motion.y*.10);
        float arm = exp(-abs(sin(theta+.13*dust)) * 9.0);
        float halo = (1.0 - smoothstep(.16, 1.0, u)) * smoothstep(.09,.32,u);
        return light(mix(float3(.22,.37,1),float3(.88,.8,1),dust), arm * halo * (.24 + .6*dust));
    }
"""

private const val LENS = """
    half4 main(float2 xy) {
        float2 q = float2(dot(xy,float2(.995,-.100)), dot(xy,float2(.100,.995))) * .01;
        float r = length(q);
        float2 disk = float2(q.x, q.y/.36);
        float radius = length(disk);
        float phase = atan(disk.y, disk.x+.0001) - motion.y*.50;
        float turbulence = grain(float2(cos(phase)*3.0, sin(phase)*3.0) + radius*12.0);
        float filament = .5 + .5*sin(78.0*radius + 5.0*turbulence);
        float band = smoothstep(.46,.57,radius) * (1.0 - smoothstep(1.02,1.62,radius));
        float doppler = .73 + .26*q.x;
        float lens = exp(-42.0*abs(length(q*float2(.82,1.0))-.41)) * (.68-.3*q.y);
        float flare = (band*(.16 + .32*filament)*doppler + lens) * (1.0 + .8*motion.x);
        return light(float3(1,.93,.86), flare * smoothstep(.36,.38,r));
    }
"""

private const val EXCITATION = """
    uniform float3 tint;

    half4 main(float2 xy) {
        float2 q = xy * .01;
        float2 d = abs(q) - float2(.57,.67);
        float edge = length(max(d,float2(0))) + min(max(d.x,d.y),0.0) - .18;
        float pulse = .85 + .15*cos(atan(q.y,q.x+.0001)*3.0 - motion.y*1.8);
        float aura = exp(-abs(edge)*12.0) * smoothstep(-.09,.01,edge);
        return light(tint, aura * pulse * (.16 + .48*motion.x));
    }
"""
