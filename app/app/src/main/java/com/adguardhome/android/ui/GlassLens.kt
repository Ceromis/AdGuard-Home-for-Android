// Native adaptation of Ceromis liquid-glass-tab-all-android. See third_party/liquid-glass/NOTICE.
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

internal class GlassShaders(val tabs: LensFilter, val backdrop: LensFilter) {
    companion object {
        fun create(): GlassShaders? {
            if (Build.VERSION.SDK_INT < 33) return null
            return runCatching { GlassShaders(AgslFilter(true), AgslFilter(false)) }
                .onFailure { android.util.Log.w("GlassTabs", "Using scale fallback", it) }.getOrNull()
        }
    }
}

// Keep API 33 symbols isolated from the legacy verifier.
@RequiresApi(33)
private class AgslFilter(private val content: Boolean) : LensFilter {
    private val shader = RuntimeShader(if (content) ICONS_SHADER else BACKDROP_SHADER)
    override fun effect(size: Size, density: Float, lens: GlassLens, accent: Color): RenderEffect? {
        if (size.width <= 8 * density || size.height <= 0) return null
        if (content) {
            if (lens.pressure < .001f) return null
            val rect = lens.rect(size, density)
            shader.setFloatUniform("drop", rect.center.x, rect.center.y, rect.width / 2, rect.height / 2)
            shader.setFloatUniform("press", lens.pressure)
            shader.setFloatUniform("dp", density)
            shader.setFloatUniform("slot", (size.width - 8 * density) / lens.count)
            shader.setFloatUniform("accent", accent.red, accent.green, accent.blue)
        } else {
            val margin = (12 * density).roundToInt().toFloat()
            val halfW = max(1f, size.width / 2f - margin)
            val halfH = max(1f, size.height / 2f - margin)
            val rect = lens.onBackdrop(size, density)
            shader.setFloatUniform("bounds", size.width, size.height)
            shader.setFloatUniform("bar", size.width / 2f, size.height / 2f, halfW, halfH)
            shader.setFloatUniform("drop", rect.center.x, rect.center.y, rect.width / 2, rect.height / 2)
            shader.setFloatUniform("press", lens.pressure)
            shader.setFloatUniform("dp", density)
        }
        return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "image").asComposeRenderEffect()
    }
}

// 1:1 AGSL port of Ceromis/liquid-glass-tab-all-android shaders/nav_content.frag.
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

// 1:1 AGSL port of Ceromis/liquid-glass-tab-all-android shaders/nav_backdrop.frag.
private const val BACKDROP_SHADER = """
uniform shader image;
uniform float2 bounds;
uniform float4 bar;
uniform float4 drop;
uniform float press;
uniform float dp;

float3 capsule(float2 local, float2 halfSize) {
    float radius = min(halfSize.x, halfSize.y);
    float2 span = max(halfSize - float2(radius), float2(0.0));
    float2 normal = local - clamp(local, -span, span);
    float dist = length(normal);
    return float3(dist - radius, normal / max(dist, 0.01));
}

float lensBend(float signedDistance, float bevel) {
    float rim = clamp(1.0 + signedDistance / max(bevel, 0.01), 0.0, 1.0);
    return 1.0 - sqrt(max(1.0 - rim * rim, 0.0));
}

half4 sampleClamped(float2 pt) {
    return image.eval(clamp(pt, float2(0.5), bounds - float2(0.5)));
}

half4 main(float2 p) {
    float2 dropletSample = p;
    float2 dispersion = float2(0.0);
    if (press > 0.001 && drop.z > 0.0 && drop.w > 0.0) {
        float2 dropPoint = p - drop.xy;
        float3 profile = capsule(dropPoint, drop.zw);
        if (profile.x <= 0.0) {
            float bevel = 10.0 * dp * press;
            float bend = lensBend(profile.x, bevel);
            float2 normal = normalize(profile.yz + dropPoint / max(length(dropPoint), 0.01) + float2(0.0001));
            float2 offset = normal * (14.0 * dp * press * bend);
            dropletSample -= offset;
            float corner = clamp(dropPoint.x * dropPoint.y / (drop.z * drop.w), -1.0, 1.0);
            dispersion = offset * (0.5 * corner);
        }
    }
    float3 barProfile = capsule(dropletSample - bar.xy, bar.zw);
    float baseAmount = 24.0 * dp;
    float baseBend = lensBend(barProfile.x, baseAmount);
    float2 focused = dropletSample - barProfile.yz * (baseAmount * baseBend);

    half4 glass = sampleClamped(focused);
    if (dot(dispersion, dispersion) > 0.04) {
        half4 warm = sampleClamped(focused - dispersion);
        half4 cool = sampleClamped(focused + dispersion);
        glass.rgb = half3(
            mix(glass.r, warm.r, half(0.85)),
            (warm.g + half(2.0) * glass.g + cool.g) * half(0.25),
            mix(glass.b, cool.b, half(0.85))
        );
    }
    half luma = dot(glass.rgb, half3(0.2126, 0.7152, 0.0722));
    glass.rgb = clamp(mix(half3(luma), glass.rgb, half(1.12)), half3(0.0), half3(glass.a));
    return glass;
}
"""
