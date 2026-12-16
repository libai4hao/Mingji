// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect

/**
 * Bends what is behind a capsule of glass near its rim, as a thick lens would: within [band] pixels
 * of the edge, each point shows what lies a little further out, pulled in more strongly the closer it
 * is to the rim. Colour is never split: parting the channels fringes white edges in cyan, which
 * real glass this thin does not do. The middle is untouched.
 * Coordinates are those of the recorded backdrop, which reaches [margin] pixels past the capsule on
 * every side so the rim has something beyond the edge to show.
 */
private const val REFRACTION = """
uniform shader content;
uniform float2 size;
uniform float margin;
uniform float band;
uniform float strength;

float capsule(float2 p, float2 hs, float r) {
    float2 q = abs(p) - hs + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float2 hs = size * 0.5;
    float2 p = coord - margin - hs;
    float r = min(hs.x, hs.y);
    float inside = -capsule(p, hs, r);
    if (inside <= 0.0 || inside >= band) return content.eval(coord);
    float e = 0.5;
    float2 n = normalize(float2(
        capsule(p + float2(e, 0.0), hs, r) - capsule(p - float2(e, 0.0), hs, r),
        capsule(p + float2(0.0, e), hs, r) - capsule(p - float2(0.0, e), hs, r)));
    float t = 1.0 - inside / band;
    // The slope of a rounded bevel: flat where the band begins, rising smoothly to the rim.
    float k = strength * (1.0 - sqrt(1.0 - t * t));
    half4 bent = content.eval(coord + n * k);
    // Where the bent sample falls outside what was recorded, keep the straight one.
    return mix(content.eval(coord), bent, bent.a);
}
"""

/**
 * The glass's effect on its backdrop: refraction at the rim, then a frosted blur. Null before
 * Android 13, which has no runtime shaders; the caller blurs only.
 *
 * Building one compiles a shader program, and the caller asks for it on every frame the glass is
 * redrawn, so an effect is kept and handed out again for as long as the shape it was built for is
 * asked for. A running app only ever holds a few: the tab bar at each window size.
 */
fun liquidGlassEffect(widthPx: Float, heightPx: Float, marginPx: Float, bandPx: Float, strengthPx: Float, blurPx: Float): RenderEffect? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) cached(widthPx, heightPx, marginPx, bandPx, strengthPx, blurPx) else null

private class GlassShape(
    val width: Float, val height: Float, val margin: Float, val band: Float, val strength: Float, val blur: Float
) {
    override fun equals(other: Any?) = other is GlassShape && other.width == width && other.height == height &&
        other.margin == margin && other.band == band && other.strength == strength && other.blur == blur

    override fun hashCode() = listOf(width, height, margin, band, strength, blur).hashCode()
}

private const val KEPT_SHAPES = 8

private val effects = object : LinkedHashMap<GlassShape, RenderEffect>(KEPT_SHAPES, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<GlassShape, RenderEffect>) = size > KEPT_SHAPES
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun cached(w: Float, h: Float, margin: Float, band: Float, strength: Float, blur: Float): RenderEffect {
    val shape = GlassShape(w, h, margin, band, strength, blur)
    // The layer is drawn on the main thread; the lock only keeps two of them from racing on it.
    return synchronized(effects) {
        effects[shape] ?: refraction(w, h, margin, band, strength, blur).also { effects[shape] = it }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun refraction(w: Float, h: Float, margin: Float, band: Float, strength: Float, blur: Float): RenderEffect {
    val shader = RuntimeShader(REFRACTION).apply {
        setFloatUniform("size", w, h)
        setFloatUniform("margin", margin)
        setFloatUniform("band", band)
        setFloatUniform("strength", strength)
    }
    val bend = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
    val frost = android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.CLAMP)
    // The blur is applied to the bent image, so the bending stays smooth rather than sharp-edged.
    return android.graphics.RenderEffect.createChainEffect(frost, bend).asComposeRenderEffect()
}
