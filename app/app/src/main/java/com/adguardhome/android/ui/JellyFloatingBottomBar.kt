/*
 * Native Compose adaptation of SukiSU FloatingBottomBar (Kyant0/AndroidLiquidGlass)
 * and Ceromis liquid-glass-tab-all-android (Apache 2.0). See third_party/liquid-glass/NOTICE.
 */
package com.adguardhome.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

@Composable
private fun tabAccent(): Color {
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    return when {
        colors.surface.luminance() < .5f && primary.luminance() < .33f -> lerp(primary, Color.White, .42f)
        colors.surface.luminance() >= .5f && primary.luminance() > .15f -> lerp(primary, Color.Black, .32f)
        else -> primary
    }
}

@Composable
fun JellyFloatingBottomBar(
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    onPressChange: (Boolean) -> Unit,
    tabsCount: Int,
    backdrop: LayerBackdrop,
    blurEnabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.(index: Int, selected: Boolean) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(onSelected)
    val pressChange by rememberUpdatedState(onPressChange)
    var down by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var speed by remember { mutableFloatStateOf(0f) }
    var pullTarget by remember { mutableFloatStateOf(0f) }
    val pull by animateFloatAsState(
        pullTarget,
        spring(if (down) .9f else .62f, if (down) 950f else 360f, .001f),
        label = "bar pull",
    )
    val maxPull = 4.5.dp
    val pressure by animateFloatAsState(if (down) 1f else 0f, spring(.74f, 340f), label = "lens pressure")
    // Sample touch coordinates directly. Spring only when snapping to a tab.
    val springPosition = remember { androidx.compose.animation.core.Animatable(selectedIndex.toFloat()) }
    var releasedAt by remember { mutableStateOf<Float?>(null) }
    val position by remember { derivedStateOf { drag ?: releasedAt ?: springPosition.value } }
    LaunchedEffect(selectedIndex, down) {
        if (!down) {
            releasedAt?.let { springPosition.snapTo(it) }
            releasedAt = null
            springPosition.animateTo(selectedIndex.toFloat(), spring(.82f, 480f, .001f))
        }
    }
    val stretch by animateFloatAsState(speed, spring(.65f, 310f), label = "lens stretch")
    val light = rememberGlassLight()
    val railShadowLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val railSample = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val railLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val innerShadowLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val bloomLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    var barBoxOrigin by remember { mutableStateOf(Offset.Zero) }
    val screenDensity = androidx.compose.ui.platform.LocalDensity.current
    val railBlur = remember(screenDensity) {
        if (supportsBarBlur()) {
            // SukiSU FloatingBottomBar line 385: blur(4.dp, 4.dp) on the base rail.
            val sigma = with(screenDensity) { 4.dp.toPx() }
            BlurEffect(sigma, sigma, TileMode.Clamp)
        } else null
    }
    DisposableEffect(railShadowLayer, innerShadowLayer, bloomLayer, screenDensity) {
        // SukiSU FloatingBottomBar line 364: soft symmetric 10.dp outer shadow (alpha 0.10 light / 0.20 dark).
        val outerShadowRadius = with(screenDensity) { 10.dp.toPx() }
        railShadowLayer?.renderEffect = BlurEffect(outerShadowRadius, outerShadowRadius, TileMode.Decal)
        // SukiSU FloatingBottomBar line 509: silky 8.dp InnerShadow inside the magnified droplet.
        val innerRadius = with(screenDensity) { 8.dp.toPx() }
        innerShadowLayer?.renderEffect = BlurEffect(innerRadius, innerRadius, TileMode.Clamp)
        // SukiSU iosIndicatorSpecular: 2.0.dp inner bloom stroke.
        val bloomRadius = with(screenDensity) { 2.0.dp.toPx() }
        bloomLayer?.renderEffect = BlurEffect(bloomRadius, bloomRadius, TileMode.Decal)
        onDispose { }
    }
    val surface = MaterialTheme.colorScheme.surface
    val dark = surface.luminance() < .5f
    val glassTint = if (dark) surface else Color.White
    val accent = tabAccent()
    var shaders by remember { mutableStateOf<GlassShaders?>(null) }
    var priming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val compiled = withContext(Dispatchers.Default) { GlassShaders.create() } ?: return@LaunchedEffect
        withFrameNanos { }
        priming = true
        shaders = compiled
        repeat(2) { withFrameNanos { } }
        priming = false
    }

    // Read animated values only in the draw/layer passes, keeping the tab row stable.
    val lens = {
        GlassLens(
            if (rtl) tabsCount - 1 - position else position,
            tabsCount,
            pressure.coerceIn(0f, 1f),
            stretch.coerceIn(-.2f, 1.15f),
        )
    }
    // Prime the GPU with near-zero displacement before the first touch.
    val effectiveLens = {
        val current = lens()
        if (priming && current.pressure < .002f) current.copy(pressure = .002f) else current
    }
    Box(modifier.height(88.dp), contentAlignment = Alignment.Center) {
        // Layer 1: Airy SukiSU outer shadow (10.dp blur, alpha 0.10 light / 0.20 dark),
        // clipped strictly outside rail and droplet so it stays light and clean with no dark bar smudge.
        if (railShadowLayer != null) {
            Box(Modifier.matchParentSize().graphicsLayer {
                translationX = maxPull.toPx() * pull
            }.drawWithCache {
                val railRr = railBounds(size, density)
                val rail = Path().apply { addRoundRect(railRr) }
                val aperture = Path()
                onDrawBehind {
                    if (size.width < 1f || size.height < 1f) return@onDrawBehind
                    val drop = lens()
                    val r = drop.onBackdrop(size, density)
                    aperture.reset()
                    aperture.addRoundRect(RoundRect(r, CornerRadius(min(r.width, r.height) / 2)))
                    clipPath(rail, ClipOp.Difference) {
                        clipPath(aperture, ClipOp.Difference) {
                            val inset = 16.dp.roundToPx()
                            val shadowColor = Color.Black.copy(alpha = if (dark) .20f else .10f)
                            railShadowLayer.record(
                                androidx.compose.ui.unit.Density(density, fontScale),
                                layoutDirection,
                                IntSize(size.width.roundToInt() + inset * 2, size.height.roundToInt() + inset * 2),
                            ) {
                                translate(inset.toFloat(), inset.toFloat()) {
                                    drawRoundRect(
                                        color = shadowColor,
                                        topLeft = Offset(railRr.left, railRr.top),
                                        size = Size(railRr.width, railRr.height),
                                        cornerRadius = railRr.topLeftCornerRadius,
                                    )
                                }
                            }
                            translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(railShadowLayer) }
                        }
                    }
                }
            })
        } else {
            Box(Modifier.matchParentSize().graphicsLayer {
                translationX = maxPull.toPx() * pull
            }.drawWithCache {
                val rail = Path().apply { addRoundRect(railBounds(size, density)) }
                val aperture = Path()
                onDrawWithContent {
                    val r = lens().onBackdrop(size, density)
                    aperture.reset()
                    aperture.addRoundRect(RoundRect(r, CornerRadius(min(r.width, r.height) / 2)))
                    clipPath(rail, ClipOp.Difference) {
                        clipPath(aperture, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
                    }
                }
            }.graphicsLayer {
                shape = RailOutline
                shadowElevation = 4.dp.toPx()
            })
        }

        // Layer 2: SukiSU frosted base rail — 4.dp blur + 24.dp edge refraction + 0.40 pure white/surface tint.
        // Recorded into railLayer so Layer 3 composites (raw sharp page + frosted rail) with zero double-blur.
        Box(Modifier.matchParentSize()
            .onGloballyPositioned { barBoxOrigin = it.positionInRoot() }
            .graphicsLayer {
                translationX = maxPull.toPx() * pull
            }.drawWithCache {
                val rail = Path().apply { addRoundRect(railBounds(size, density)) }
                onDrawWithContent {
                    if (size.width < 1f || size.height < 1f) return@onDrawWithContent
                    val hasLiveBackdrop = blurEnabled && backdrop.layer != null && railSample != null
                    val tintAlpha = if (hasLiveBackdrop) .40f else .78f
                    if (railLayer != null) {
                        railLayer.record {
                            clipPath(rail) {
                                this@onDrawWithContent.drawContent()
                                drawRect(glassTint.copy(alpha = tintAlpha))
                            }
                        }
                        drawLayer(railLayer)
                    } else {
                        clipPath(rail) {
                            this@onDrawWithContent.drawContent()
                            drawRect(glassTint.copy(alpha = tintAlpha))
                        }
                    }
                }
            }.graphicsLayer {
                val source = if (blurEnabled) backdrop.layer else null
                renderEffect = if (source != null) {
                    shaders?.rail?.effect(size, density, lens(), accent)
                } else null
            }.drawBehind {
                if (size.width < 1f || size.height < 1f) return@drawBehind
                val source = if (blurEnabled) backdrop.layer else null
                if (source != null && railSample != null) {
                    val pullPx = maxPull.toPx() * pull
                    val delta = backdrop.origin - barBoxOrigin - Offset(pullPx, 0f)
                    railSample.record {
                        translate(delta.x, delta.y) { drawLayer(source) }
                    }
                    railSample.renderEffect = railBlur
                    drawRect(glassTint)
                    drawLayer(railSample)
                }
            })

        // Layer 3: SukiSU crystal-clear magnified water droplet — samples (raw SHARP unblurred page + railLayer)
        // through the 7-band dispersive Lens.kt shader (10.dp/14.dp, depthEffect=true, chromaticAberration=0.5),
        // then applies exact SukiSU onDrawSurface (0.03 neutral) + InnerShadow(8.dp, 0.15) with zero muddy smudges.
        Box(Modifier.matchParentSize().graphicsLayer {
            val drop = lens()
            translationX = maxPull.toPx() * pull
            alpha = if (drop.pressure > .001f) 1f else if (priming) .004f else 0f
        }.drawWithCache {
            val aperture = Path()
            onDrawWithContent {
                val eff = effectiveLens()
                if (eff.pressure <= .001f || size.width < 1f || size.height < 1f) return@onDrawWithContent
                val drop = lens()
                val p = drop.pressure
                val r = eff.onBackdrop(size, density)
                val radius = CornerRadius(min(r.width, r.height) / 2)
                aperture.reset()
                aperture.addRoundRect(RoundRect(r, radius))
                val hasLiveBackdrop = blurEnabled && backdrop.layer != null && railLayer != null
                clipPath(aperture) {
                    if (hasLiveBackdrop) {
                        this@onDrawWithContent.drawContent()
                    } else {
                        drawRect(glassTint.copy(alpha = .84f), r.topLeft, r.size)
                    }
                    if (p > .001f) {
                        // SukiSU FloatingBottomBar line 504: subtle 3% neutral wash (yields crisp ~247 center).
                        drawRect(Color.Black.copy(alpha = .03f * p), r.topLeft, r.size)
                        // SukiSU FloatingBottomBar lines 508-512: silky 8.dp neutral InnerShadow (0.15 alpha),
                        // shifted slightly downward (+1.5.dp) to reproduce SukiSU's ~227 top / ~240 side / ~247 center.
                        val shadowAlpha = .15f * p
                        if (innerShadowLayer != null) {
                            val inset = 28.dp.roundToPx()
                            val layerW = size.width.roundToInt() + inset * 2
                            val layerH = size.height.roundToInt() + inset * 2
                            val yShift = 1.5.dp.toPx() * p
                            innerShadowLayer.alpha = shadowAlpha
                            innerShadowLayer.record(
                                androidx.compose.ui.unit.Density(density, fontScale),
                                layoutDirection,
                                IntSize(layerW, layerH),
                            ) {
                                translate(inset.toFloat(), inset.toFloat()) {
                                    translate(0f, yShift) {
                                        clipPath(aperture, ClipOp.Difference) {
                                            drawRect(
                                                Color.Black,
                                                topLeft = Offset(-inset.toFloat(), -inset.toFloat() - yShift),
                                                size = Size(layerW.toFloat(), layerH.toFloat() + yShift),
                                            )
                                        }
                                    }
                                }
                            }
                            translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(innerShadowLayer) }
                        } else {
                            for (step in 1..3) {
                                drawRoundRect(
                                    Color.Black,
                                    r.topLeft,
                                    r.size,
                                    radius,
                                    alpha = shadowAlpha * .24f,
                                    style = Stroke((step * 2.4f).dp.toPx()),
                                )
                            }
                        }
                    }
                }
            }
        }.graphicsLayer {
            val eff = effectiveLens()
            val source = if (blurEnabled) backdrop.layer else null
            renderEffect = if (source != null && railLayer != null && eff.pressure >= .001f) {
                shaders?.droplet?.effect(size, density, eff, accent)
            } else null
        }.drawBehind {
            val eff = effectiveLens()
            if (eff.pressure <= .001f || size.width < 1f || size.height < 1f) return@drawBehind
            val source = if (blurEnabled) backdrop.layer else null
            if (source != null && railLayer != null) {
                val pullPx = maxPull.toPx() * pull
                val delta = backdrop.origin - barBoxOrigin - Offset(pullPx, 0f)
                drawRect(glassTint)
                // Draw RAW SHARP unblurred page behind, then the frosted 64dp rail on top:
                // exact equivalent of SukiSU combinedBackdrop so overhangs refract razor-sharp page text!
                translate(delta.x, delta.y) { drawLayer(source) }
                drawLayer(railLayer)
            }
        })

        // Layer 4 & 5: Touch gesture host, SukiSU BloomStroke specular rims, and magnified tab items.
        Box(Modifier.fillMaxSize().padding(12.dp).pointerInput(tabsCount, rtl) {
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val inset = 4.dp.toPx()
                val slot = ((size.width - 2 * inset) / tabsCount).coerceAtLeast(1f)
                var lastX = first.position.x
                var lastTime = first.uptimeMillis
                down = true
                pressChange(true)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == first.id } ?: break
                        if (change.isConsumed) break
                        if (!change.pressed) {
                            drag?.let {
                                change.consume()
                                select(it.roundToInt())
                            }
                            break
                        }
                        // Follow the original pointer even when it crosses the vertical edge.
                        val dx = change.position.x - first.position.x
                        if (drag == null && abs(dx) < viewConfiguration.touchSlop) continue
                        // Claim horizontal motion before selectable receives it. Taps and
                        // accessibility actions remain owned by the individual tab.
                        change.consume()

                        pullTarget = tanh(dx / (slot * 1.4f))
                        val localX = change.position.x - maxPull.toPx() * pull
                        val x = ((localX - inset) / slot - .5f).coerceIn(0f, tabsCount - 1f)
                        drag = if (rtl) tabsCount - 1f - x else x
                        val dt = (change.uptimeMillis - lastTime).coerceAtLeast(1)
                        speed = (abs(change.position.x - lastX) * 100f / (slot * dt)).coerceAtMost(1f)
                        lastX = change.position.x
                        lastTime = change.uptimeMillis
                    }
                } finally {
                    down = false
                    pressChange(false)
                    releasedAt = drag
                    drag = null
                    speed = 0f
                    pullTarget = 0f
                }
            }
        }.graphicsLayer {
            translationX = maxPull.toPx() * pull
        }) {
            Box(Modifier.matchParentSize().drawWithCache {
                val rail = Rect(Offset.Zero, size)
                val railClip = Path().apply { addRoundRect(RoundRect(rail, CornerRadius(size.height / 2))) }
                val mask = Path()
                onDrawBehind {
                    val drop = lens()
                    val rect = drop.rect(size, density)
                    val p = drop.pressure
                    val angle = light.value
                    val radius = CornerRadius(min(rect.width, rect.height) / 2)
                    val railLight = angle - PI.toFloat() / 4
                    val lensLight = angle + PI.toFloat() / 2
                    mask.reset()
                    mask.addRoundRect(RoundRect(rect, radius))
                    // Base rail specular bevel (clipped outside the expanded droplet).
                    clipPath(railClip) {
                        clipPath(mask, ClipOp.Difference) {
                            val bevelRect = rail.deflate(.5.dp.toPx())
                            drawRoundRect(
                                Brush.verticalGradient(
                                    0f to Color.White.copy(if (dark) .28f else .90f),
                                    .48f to Color.White.copy(if (dark) .12f else .46f),
                                    1f to if (dark) Color(0x28FFFFFF) else Color(0x14000000),
                                ),
                                topLeft = bevelRect.topLeft,
                                size = bevelRect.size,
                                cornerRadius = CornerRadius(bevelRect.height / 2),
                                style = Stroke(1.dp.toPx()),
                            )
                            glint(rail, railLight, .75f, 1.35f, false, false)
                            glint(rail, railLight + PI.toFloat(), .30f, 1.2f, false, false)
                        }
                    }
                    // Idle selected tab neutral pill (exact SukiSU 0.10 alpha).
                    drawRoundRect(
                        if (dark) Color.White else Color.Black,
                        rect.topLeft,
                        rect.size,
                        radius,
                        alpha = .10f * (1f - p),
                    )
                    // SukiSU iosIndicatorSpecular: 1.dp crisp pure-white rim + 2.0.dp inner bloom
                    // sitting right along the droplet's outer edge over the silky 8.dp InnerShadow.
                    if (p > .001f) {
                        val edge = rect.deflate(.6.dp.toPx())
                        val edgeRadius = CornerRadius(min(edge.width, edge.height) / 2)
                        drawRoundRect(
                            Color.White.copy(alpha = (if (dark) .16f else .55f) * p),
                            edge.topLeft,
                            edge.size,
                            edgeRadius,
                            style = Stroke(1.dp.toPx()),
                        )
                    }
                    drawBloom(bloomLayer) {
                        clipPath(railClip) {
                            clipPath(mask, ClipOp.Difference) {
                                glint(rail, railLight, .75f, 1.35f, true, false)
                                glint(rail, railLight + PI.toFloat(), .30f, 1.2f, true, false)
                            }
                        }
                        if (p > .001f) {
                            clipPath(mask) {
                                glint(rect, lensLight, p, .85f, true, true)
                                glint(rect, lensLight + PI.toFloat(), p * .55f, .80f, true, true)
                            }
                        }
                    }
                    if (p > .001f) {
                        glint(rect, lensLight, p, .85f, false, true)
                        glint(rect, lensLight + PI.toFloat(), p * .55f, .80f, false, true)
                    }
                }
            })
            Row(Modifier.fillMaxSize().selectableGroup().graphicsLayer {
                renderEffect = shaders?.tabs?.effect(size, density, effectiveLens(), accent)
            }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(tabsCount) { i ->
                    Box(Modifier.weight(1f).fillMaxHeight().graphicsLayer {
                        if (shaders == null) {
                            val zoom = 1f + .2f * pressure * (1f - abs(position - i)).coerceAtLeast(0f)
                            scaleX = zoom
                            scaleY = zoom
                        }
                    }) {
                        Row(Modifier.fillMaxSize()) { content(i, i == selectedIndex) }
                    }
                }
            }
        }
    }
}

private fun railBounds(size: Size, scale: Float): RoundRect {
    val rail = Rect(Offset.Zero, size).deflate((12 * scale).roundToInt().toFloat())
    return RoundRect(rail, CornerRadius(rail.height / 2))
}

private object RailOutline : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(railBounds(size, density.density))
}

@Composable
fun RowScope.JellyNavigationItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) tabAccent() else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxHeight().weight(1f).selectable(
            selected,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Tab,
            onClick = onClick,
        ),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        top.yukonga.miuix.kmp.basic.Icon(icon, null, Modifier.size(21.dp), tint = tint)
        top.yukonga.miuix.kmp.basic.Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}

// Crisp edge-hugging pure-white radial specular glint (matches SukiSU BloomStroke dual-peak rim).
private fun DrawScope.glint(
    rect: Rect,
    direction: Float,
    strength: Float,
    spread: Float,
    bloom: Boolean,
    lens: Boolean,
) {
    val light = rect.center + Offset(
        cos(direction) * rect.width * .48f,
        sin(direction) * rect.height * .48f,
    )
    val brush = Brush.radialGradient(
        0f to Color.White.copy(strength),
        .32f to Color.White.copy(.78f * strength),
        1f to Color.White.copy(0f),
        center = light,
        radius = rect.height * spread,
    )
    val edge = rect.deflate((if (lens) .6f else 1.0f).dp.toPx())
    val width = if (bloom) 2.6f else if (lens) 1.2f else 1.0f
    drawRoundRect(
        brush,
        edge.topLeft,
        edge.size,
        CornerRadius(min(edge.width, edge.height) / 2),
        style = Stroke(width.dp.toPx()),
    )
}

private fun DrawScope.drawBloom(layer: GraphicsLayer?, lights: DrawScope.() -> Unit) {
    if (layer == null) {
        drawContext.canvas.saveLayer(Rect(Offset.Zero, size).inflate(12.dp.toPx()), Paint().apply { alpha = .30f })
        lights()
        drawContext.canvas.restore()
        return
    }
    val inset = 12.dp.roundToPx()
    layer.record(
        androidx.compose.ui.unit.Density(density, fontScale),
        layoutDirection,
        IntSize(size.width.roundToInt() + inset * 2, size.height.roundToInt() + inset * 2),
    ) {
        translate(inset.toFloat(), inset.toFloat()) { lights() }
    }
    translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(layer) }
}
