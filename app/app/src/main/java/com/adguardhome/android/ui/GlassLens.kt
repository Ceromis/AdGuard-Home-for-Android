// Native adaptation of SukiSU / Kyant0 AndroidLiquidGlass & Ceromis liquid-glass-tab-all-android (Apache 2.0).
// See third_party/liquid-glass/NOTICE.
package com.adguardhome.android.ui

import android.graphics.RuntimeShader
import android.hardware.*
import android.os.Build
import android.view.Surface
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.*

internal data class GlassLens(val index: Float, val count: Int, val pressure: Float, val speed: Float) {
    // The backdrop includes the 12dp gutter around the 64dp navigation row.
    fun onBackdrop(size: Size, density: Float): Rect {
        val margin = (12 * density).roundToInt().toFloat()
        return rect(Size(max(1f, size.width - margin * 2), size.height), density)
            .translate(Offset(margin, 0f))
    }

    fun rect(size: Size, density: Float): Rect {
        val slot = (size.width - 8 * density).coerceAtLeast(1f) / count
        val expanded = min(size.width, slot * (1 + .30f * pressure) * (1 + .15f * speed * pressure))
        val height = (56 + 22 * pressure) * density * (1 - .13f * speed * pressure)
        // Keep the optical axis on the icon. Limit expansion, never push the lens inward.
        val x = 4 * density + (index.coerceIn(0f, count - 1f) + .5f) * slot
        val width = min(expanded, 2 * (min(x, size.width - x) + 6 * density))
        return Rect(x - width / 2, (size.height - height) / 2, x + width / 2, (size.height + height) / 2)
    }
}

@Composable
internal fun rememberGlassLight(): State<Float> {
    val view = LocalView.current
    val light = remember { mutableFloatStateOf(-PI.toFloat() / 2) }
    LifecycleResumeEffect(view) {
        val manager = view.context.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            var x = 0f
            var y = 0f
            override fun onSensorChanged(event: SensorEvent) {
                val weight = if (event.sensor.type == Sensor.TYPE_GRAVITY) 1f else .22f
                x += (event.values[0] - x) * weight
                y += (event.values[1] - y) * weight
                val angle = if (x * x + y * y < 1f) -PI.toFloat() / 2 else when (view.display?.rotation) {
                    Surface.ROTATION_90 -> atan2(x, y)
                    Surface.ROTATION_180 -> atan2(y, -x)
                    Surface.ROTATION_270 -> atan2(-x, -y)
                    else -> atan2(-y, x)
                }
                if (abs(light.floatValue - angle) > .05f) light.floatValue = angle
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onPauseOrDispose { manager?.unregisterListener(listener) }
    }
    return light
}

internal fun interface LensFilter {
    fun effect(size: Size, density: Float, lens: GlassLens, accent: Color): RenderEffect?
}

internal class GlassShaders(
    val tabs: LensFilter,
    val rail: LensFilter,
    val droplet: LensFilter,
) {
    companion object {
        fun create(): GlassShaders? {
            if (Build.VERSION.SDK_INT < 33) return null
            return runCatching {
                GlassShaders(
                    tabs = AgslIconsFilter(),
                    rail = AgslRailFilter(),
                    droplet = AgslDropletFilter(),
                )
            }.onFailure { android.util.Log.w("GlassTabs", "Using scale fallback", it) }.getOrNull()
        }
    }
}

// Keep API 33 symbols isolated from the legacy verifier.
@RequiresApi(33)
private class AgslIconsFilter : LensFilter {
    private val shader = RuntimeShader(ICONS_SHADER)
    override fun effect(size: Size, density: Float, lens: GlassLens, accent: Color): RenderEffect? {
        if (size.width <= 8 * density || size.height <= 0 || lens.pressure < .001f) return null
        val rect = lens.rect(size, density)
        shader.setFloatUniform("drop", rect.center.x, rect.center.y, rect.width / 2, rect.height / 2)
        shader.setFloatUniform("press", lens.pressure)
        shader.setFloatUniform("dp", density)
        shader.setFloatUniform("slot", (size.width - 8 * density) / lens.count)
        shader.setFloatUniform("accent", accent.red, accent.green, accent.blue)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "image").asComposeRenderEffect()
    }
}

// SukiSU FloatingBottomBar base rail: 24dp rounded-rect refraction + vibrancy saturation.
@RequiresApi(33)
private class AgslRailFilter : LensFilter {
    private val shader = RuntimeShader(RAIL_REFRACTION_SHADER)
    override fun effect(size: Size, density: Float, lens: GlassLens, accent: Color): RenderEffect? {
        if (size.width <= 8 * density || size.height <= 0) return null
        val margin = (12 * density).roundToInt().toFloat()
        val halfW = max(1f, size.width / 2f - margin)
        val halfH = max(1f, size.height / 2f - margin)
        shader.setFloatUniform("bounds", size.width, size.height)
        shader.setFloatUniform("bar", size.width / 2f, size.height / 2f, halfW, halfH)
        shader.setFloatUniform("dp", density)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

// SukiSU FloatingBottomBar magnified droplet: 10dp/14dp refraction + depthEffect + 7-band chromatic dispersion.
@RequiresApi(33)
private class AgslDropletFilter : LensFilter {
    private val shader = RuntimeShader(DROPLET_DISPERSION_SHADER)
    override fun effect(size: Size, density: Float, lens: GlassLens, accent: Color): RenderEffect? {
        if (size.width <= 8 * density || size.height <= 0 || lens.pressure < .001f) return null
        val rect = lens.onBackdrop(size, density)
        shader.setFloatUniform("bounds", size.width, size.height)
        shader.setFloatUniform("drop", rect.center.x, rect.center.y, rect.width / 2f, rect.height / 2f)
        shader.setFloatUniform("refractionHeight", 10f * density * lens.pressure)
        shader.setFloatUniform("refractionAmount", -14f * density * lens.pressure)
        shader.setFloatUniform("chromaticAberration", 0.5f)
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

private const val ICONS_SHADER = """
uniform shader image;
uniform float4 drop;
uniform float press;
uniform float dp;
uniform float slot;
uniform float3 accent;
half4 main(float2 p) {
    half4 base = image.eval(p);
    float2 q = p - drop.xy;
    float2 span = max(drop.zw - min(drop.z, drop.w), float2(0.0));
    float2 n = q - clamp(q, -span, span);
    float d = length(n) - min(drop.z, drop.w);
    if (d > 0.75) return base;
    float rim = clamp(1.0 + d / max(10.0 * dp * press, 0.01), 0.0, 1.0);
    float bend = 1.0 - sqrt(max(1.0 - rim * rim, 0.0));
    float2 dir = normalize(n / max(length(n), 0.01) + q / max(length(q), 0.01) + float2(0.0001));
    float2 shift = dir * (14.0 * dp * press * bend);
    float2 split = shift * (q.x * q.y / (drop.z * drop.w));
    float mask = 1.0 - smoothstep(-0.75, 0.75, d);
    float tab = floor((p.x - 4.0 * dp) / slot);
    float2 center = float2(4.0 * dp + (tab + 0.5) * slot, drop.y);
    float2 src = center + (p - center - shift) / (1.0 + 0.20 * press);
    float3 coverage = float3(image.eval(src - 0.26 * split).a,
        image.eval(src).a, image.eval(src + 0.26 * split).a);
    float a = max(coverage.r, max(coverage.g, coverage.b));
    return mix(base, half4(float3(a) - (float3(1.0) - accent) * coverage, a), mask * press);
}
"""

private const val SUKISU_SDF = """
float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        float2 clamped = max(cornerCoord, 0.0);
        float len = max(length(clamped), 0.0001);
        return sign(coord) * (clamped / len);
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}

float circleMap(float x) {
    return 1.0 - sqrt(max(1.0 - x * x, 0.0));
}
"""

// Direct AGSL port of SukiSU Lens.kt ROUNDED_RECT_REFRACTION_SHADER + Vibrancy.kt.
private const val RAIL_REFRACTION_SHADER = """
uniform shader content;
uniform float2 bounds;
uniform float4 bar;
uniform float dp;

$SUKISU_SDF

half4 sampleClamped(float2 pt) {
    return content.eval(clamp(pt, float2(0.5), bounds - float2(0.5)));
}

half4 main(float2 coord) {
    float2 halfSize = bar.zw;
    float2 centered = coord - bar.xy;
    float radius = min(halfSize.x, halfSize.y);
    float refractionHeight = 24.0 * dp;
    float refractionAmount = -24.0 * dp;

    float sd = sdRoundedRect(centered, halfSize, radius);
    half4 color;
    if (-sd >= refractionHeight) {
        color = sampleClamped(coord);
    } else {
        sd = min(sd, 0.0);
        float d = circleMap(1.0 - -sd / max(refractionHeight, 0.01)) * refractionAmount;
        float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
        float2 grad = gradSdRoundedRect(centered, halfSize, gradRadius);
        color = sampleClamped(coord + d * grad);
    }
    half luma = dot(color.rgb, half3(0.2126, 0.7152, 0.0722));
    color.rgb = clamp(mix(half3(luma), color.rgb, half(1.35)), half3(0.0), half3(color.a));
    return color;
}
"""

// Direct AGSL port of SukiSU Lens.kt ROUNDED_RECT_REFRACTION_WITH_DISPERSION_SHADER (7-band spectral dispersion).
private const val DROPLET_DISPERSION_SHADER = """
uniform shader content;
uniform float2 bounds;
uniform float4 drop;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float chromaticAberration;

$SUKISU_SDF

half4 sampleClamped(float2 pt) {
    return content.eval(clamp(pt, float2(0.5), bounds - float2(0.5)));
}

half4 main(float2 coord) {
    float2 halfSize = drop.zw;
    float2 centeredCoord = coord - drop.xy;
    float radius = min(halfSize.x, halfSize.y);

    float sd = sdRoundedRect(centeredCoord, halfSize, radius);
    if (refractionHeight <= 0.01 || -sd >= refractionHeight) {
        return sampleClamped(coord);
    }
    sd = min(sd, 0.0);

    float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 radial = centeredCoord / max(length(centeredCoord), 0.0001);
    float2 rawGrad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + radial;
    float2 grad = rawGrad / max(length(rawGrad), 0.0001);

    float2 refractedCoord = coord + d * grad;
    float dispersionIntensity = chromaticAberration *
        clamp((centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 1.0), -1.0, 1.0);
    float2 dispersedCoord = d * grad * dispersionIntensity;

    half4 color = half4(0.0);

    half4 red = sampleClamped(refractedCoord + dispersedCoord);
    color.r += red.r / half(3.5);
    color.a += red.a / half(7.0);

    half4 orange = sampleClamped(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / half(3.5);
    color.g += orange.g / half(7.0);
    color.a += orange.a / half(7.0);

    half4 yellow = sampleClamped(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / half(3.5);
    color.g += yellow.g / half(3.5);
    color.a += yellow.a / half(7.0);

    half4 green = sampleClamped(refractedCoord);
    color.g += green.g / half(3.5);
    color.a += green.a / half(7.0);

    half4 cyan = sampleClamped(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / half(3.5);
    color.b += cyan.b / half(3.0);
    color.a += cyan.a / half(7.0);

    half4 blue = sampleClamped(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / half(3.0);
    color.a += blue.a / half(7.0);

    half4 purple = sampleClamped(refractedCoord - dispersedCoord);
    color.r += purple.r / half(7.0);
    color.b += purple.b / half(3.0);
    color.a += purple.a / half(7.0);

    color.rgb = clamp(color.rgb, half3(0.0), half3(color.a));
    return color;
}
"""
