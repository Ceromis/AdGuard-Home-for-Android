/*
 * Native Compose adaptation of Ceromis liquid-glass-tab-all-android and the
 * KernelSU Manager floating bar (Apache 2.0). See third_party/liquid-glass/NOTICE.
 */
package com.adguardhome.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val pull by animateFloatAsState(pullTarget,
        spring(if (down) .9f else .62f, if (down) 950f else 360f, .001f), label = "bar pull")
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
    val bloomLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val dropShadowLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val lensSample = if (supportsBarBlur()) rememberGraphicsLayer() else null
    var lensBoxOrigin by remember { mutableStateOf(Offset.Zero) }
    val screenDensity = androidx.compose.ui.platform.LocalDensity.current
    val lensBlur = remember(screenDensity) {
        if (supportsBarBlur()) {
            val r = with(screenDensity) { 1.6.dp.toPx() }
            BlurEffect(r, r, TileMode.Clamp)
        } else null
    }
    DisposableEffect(bloomLayer, dropShadowLayer, screenDensity) {
        val radius = with(screenDensity) { 2.4.dp.toPx() }
        bloomLayer?.renderEffect = BlurEffect(radius, radius, TileMode.Decal)
        val shadowRadius = with(screenDensity) { 6.dp.toPx() }
        dropShadowLayer?.renderEffect = BlurEffect(shadowRadius, shadowRadius, TileMode.Decal)
        onDispose { }
    }
    val surface = MaterialTheme.colorScheme.surface
    val dark = surface.luminance() < .5f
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
    val bar = if (blurEnabled && supportsBarBlur()) {
        Modifier.textureBlur(backdrop, RectangleShape, 13f, surface.copy(alpha = if (dark) .44f else .52f))
    } else Modifier.background(surface.copy(alpha = if (dark) .78f else .84f))

    // Read animated values only in the draw/layer passes, keeping the tab row stable.
    val lens = {
        GlassLens(if (rtl) tabsCount - 1 - position else position, tabsCount,
            pressure.coerceIn(0f, 1f), stretch.coerceIn(-.2f, 1.15f))
    }
    // Prime the GPU with near-zero displacement before the first touch.
    val effectiveLens = {
        val current = lens()
        if (priming && current.pressure < .002f) current.copy(pressure = .002f) else current
    }
    Box(modifier.height(88.dp), contentAlignment = Alignment.Center) {
        // Layer 1: Outer elevation shadow for the rail (clipped outside rail and droplet).
        Box(Modifier.matchParentSize().graphicsLayer {
            translationX = maxPull.toPx() * pull
        }.drawWithCache {
            val rail = Path().apply { addRoundRect(railBounds(size, density)) }
            val aperture = Path()
            onDrawWithContent {
                val drop = lens()
                val r = drop.onBackdrop(size, density)
                val radius = CornerRadius(min(r.width, r.height) / 2)
                aperture.reset()
                aperture.addRoundRect(RoundRect(r, radius))
                clipPath(rail, ClipOp.Difference) {
                    clipPath(aperture, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
                }
            }
        }.graphicsLayer {
            shape = RailOutline
            shadowElevation = 7.dp.toPx()
        })
        // Layer 2: Base frosted rail backing. Cross-fades cleanly out under the expanded
        // droplet before the droplet exits the 64dp rail so no milky seam crosses the lens.
        Box(Modifier.matchParentSize().graphicsLayer {
            translationX = maxPull.toPx() * pull
            compositingStrategy = CompositingStrategy.Offscreen
        }.drawWithCache {
            val rail = Path().apply { addRoundRect(railBounds(size, density)) }
            onDrawWithContent {
                val drop = lens()
                clipPath(rail) {
                    this@onDrawWithContent.drawContent()
                    if (drop.pressure > .001f) {
                        val r = drop.onBackdrop(size, density)
                        val radius = CornerRadius(min(r.width, r.height) / 2)
                        val fade = (drop.pressure / .30f).coerceIn(0f, 1f)
                        drawRoundRect(Color.Black, r.topLeft, r.size, radius,
                            alpha = fade, blendMode = BlendMode.DstOut)
                    }
                }
            }
        }.then(bar))
        // Layer 2.5: Soft 360-degree outer elevation shadow cast by the raised droplet
        // onto both the page (top/bottom overhang) and the rail beneath (left/right edges).
        Box(Modifier.matchParentSize().graphicsLayer {
            translationX = maxPull.toPx() * pull
        }.drawWithCache {
            val aperture = Path()
            onDrawBehind {
                val drop = lens()
                if (drop.pressure <= .001f || size.width < 1f || size.height < 1f) return@onDrawBehind
                val r = drop.onBackdrop(size, density)
                val radius = CornerRadius(min(r.width, r.height) / 2)
                aperture.reset()
                aperture.addRoundRect(RoundRect(r, radius))
                clipPath(aperture, ClipOp.Difference) {
                    val shadowColor = Color.Black.copy(alpha = (if (dark) .34f else .18f) * drop.pressure)
                    val yOffset = 2.dp.toPx() * drop.pressure
                    if (dropShadowLayer != null) {
                        val inset = 12.dp.roundToPx()
                        dropShadowLayer.record(
                            androidx.compose.ui.unit.Density(density, fontScale),
                            layoutDirection,
                            IntSize(size.width.roundToInt() + inset * 2, size.height.roundToInt() + inset * 2),
                        ) {
                            translate(inset.toFloat(), inset.toFloat()) {
                                drawRoundRect(
                                    color = shadowColor,
                                    topLeft = r.topLeft + Offset(0f, yOffset),
                                    size = r.size,
                                    cornerRadius = radius,
                                )
                            }
                        }
                        translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(dropShadowLayer) }
                    } else {
                        val spread = 3.dp.toPx() * drop.pressure
                        val expanded = r.inflate(spread).translate(0f, yOffset)
                        drawRoundRect(
                            color = shadowColor.copy(alpha = shadowColor.alpha * .45f),
                            topLeft = expanded.topLeft,
                            size = expanded.size,
                            cornerRadius = CornerRadius(min(expanded.width, expanded.height) / 2),
                        )
                    }
                }
            }
        })
        // Layer 3: Dedicated magnified droplet glass layer.
        // Keeps the refracted optical backdrop 100% opaque (or frosted glass body when blur is off)
        // with a luminous light/dark glass sheen so light mode never turns into a transparent cutout.
        Box(Modifier.matchParentSize()
            .onGloballyPositioned { lensBoxOrigin = it.positionInRoot() }
            .graphicsLayer {
                val drop = lens()
                val fade = (drop.pressure / .30f).coerceIn(0f, 1f)
                translationX = maxPull.toPx() * pull
                alpha = if (drop.pressure > .001f) fade else if (priming) .004f else 0f
                compositingStrategy = CompositingStrategy.Offscreen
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
                    clipPath(aperture) {
                        this@onDrawWithContent.drawContent()
                        val hasLiveBackdrop = blurEnabled && backdrop.layer != null && lensSample != null
                        if (hasLiveBackdrop) {
                            val sheen = if (dark) {
                                Brush.verticalGradient(
                                    0f to Color.White.copy(.11f),
                                    .38f to surface.copy(.18f),
                                    1f to Color.White.copy(.06f),
                                    startY = r.top,
                                    endY = r.bottom,
                                )
                            } else {
                                Brush.verticalGradient(
                                    0f to Color.White.copy(.46f),
                                    .36f to Color.White.copy(.20f),
                                    .76f to Color(0xFFEAF0F8).copy(.26f),
                                    1f to Color(0xFFDCE6F4).copy(.36f),
                                    startY = r.top,
                                    endY = r.bottom,
                                )
                            }
                            drawRect(sheen, r.topLeft, r.size)
                        } else {
                            val body = if (dark) {
                                Brush.verticalGradient(
                                    0f to lerp(surface, Color.White, .14f).copy(.86f),
                                    .45f to surface.copy(.72f),
                                    1f to lerp(surface, Color.White, .07f).copy(.82f),
                                    startY = r.top,
                                    endY = r.bottom,
                                )
                            } else {
                                Brush.verticalGradient(
                                    0f to Color.White.copy(.93f),
                                    .42f to Color(0xFFF3F6FB).copy(.80f),
                                    .80f to Color(0xFFE8EEF8).copy(.86f),
                                    1f to Color(0xFFDCE5F3).copy(.90f),
                                    startY = r.top,
                                    endY = r.bottom,
                                )
                            }
                            drawRect(body, r.topLeft, r.size)
                        }
                        if (p > .001f) {
                            val lensLight = light.value + PI.toFloat() / 2
                            val spot = r.center + Offset(
                                cos(lensLight) * r.width * .32f,
                                sin(lensLight) * r.height * .30f,
                            )
                            drawRect(
                                Brush.radialGradient(
                                    0f to Color.White.copy((if (dark) .14f else .42f) * p),
                                    .55f to Color.White.copy((if (dark) .04f else .14f) * p),
                                    1f to Color.Transparent,
                                    center = spot,
                                    radius = max(r.width, r.height) * .72f,
                                ),
                                r.topLeft,
                                r.size,
                            )
                        }
                    }
                }
            }.graphicsLayer {
                val eff = effectiveLens()
                renderEffect = if (blurEnabled && backdrop.layer != null && eff.pressure >= .001f) {
                    shaders?.backdrop?.effect(size, density, eff, accent)
                } else null
            }.drawBehind {
                val eff = effectiveLens()
                if (eff.pressure <= .001f || size.width < 1f || size.height < 1f) return@drawBehind
                val source = if (blurEnabled) backdrop.layer else null
                if (source != null && lensSample != null) {
                    val pullPx = maxPull.toPx() * pull
                    val delta = backdrop.origin - lensBoxOrigin - Offset(pullPx, 0f)
                    lensSample.record {
                        translate(delta.x, delta.y) { drawLayer(source) }
                    }
                    lensSample.renderEffect = lensBlur
                    drawRect(surface)
                    drawLayer(lensSample)
                }
            })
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
            Box(Modifier.matchParentSize().drawBehind {
                val drop = lens()
                val rect = drop.rect(size, density)
                val p = drop.pressure
                val angle = light.value
                val rail = Rect(Offset.Zero, size)
                val radius = CornerRadius(min(rect.width, rect.height) / 2)
                val railLight = angle - PI.toFloat() / 4
                val lensLight = angle + PI.toFloat() / 2
                val mask = Path().apply { addRoundRect(RoundRect(rect, radius)) }
                // The rim of the bar must not cross the expanded lens.
                clipPath(mask, ClipOp.Difference) {
                    drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(if (dark) .31f else .92f),
                        Color.White.copy(if (dark) .13f else .50f), if (dark) Color.White.copy(.19f) else Color.Black.copy(.085f))),
                        cornerRadius = CornerRadius(size.height / 2), style = Stroke(1.dp.toPx()))
                    glint(rail, railLight, .75f, 1.35f, false, false)
                    glint(rail, railLight + PI.toFloat(), .30f, 1.2f, false, false)
                }
                drawRoundRect(if (dark) Color.White else Color.Black, rect.topLeft, rect.size, radius,
                    alpha = (if (dark) .11f else .095f) * (1f - p))
                if (p > .001f) {
                    val bevel = Brush.verticalGradient(
                        0f to Color(0xFF0D1926).copy(if (dark) .12f else .14f),
                        .20f to Color.Transparent,
                        .74f to Color.Transparent,
                        1f to Color(0xFF0D1926).copy(if (dark) .04f else .09f),
                        startY = rect.top,
                        endY = rect.bottom,
                    )
                    drawRoundRect(bevel, rect.topLeft, rect.size, radius, alpha = p)
                    val rimStroke = if (dark) {
                        Brush.verticalGradient(
                            0f to Color.Black.copy(.24f),
                            1f to Color.Black.copy(.18f),
                            startY = rect.top,
                            endY = rect.bottom,
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color(0xFF0F172A).copy(.14f),
                            .5f to Color(0xFF0F172A).copy(.09f),
                            1f to Color(0xFF0F172A).copy(.24f),
                            startY = rect.top,
                            endY = rect.bottom,
                        )
                    }
                    drawRoundRect(rimStroke, rect.topLeft, rect.size, radius,
                        alpha = p, style = Stroke(1.25.dp.toPx()))
                    // Light-mode inner luminous meniscus ring sits inside the dark contour so
                    // bright white glass edges stay crisp against bright white pages.
                    if (!dark) {
                        val innerRim = rect.deflate(1.3.dp.toPx())
                        val innerRadius = CornerRadius(min(innerRim.width, innerRim.height) / 2)
                        val innerBrush = Brush.verticalGradient(
                            0f to Color.White.copy(.95f),
                            .45f to Color.White.copy(.32f),
                            1f to Color.White.copy(.72f),
                            startY = innerRim.top,
                            endY = innerRim.bottom,
                        )
                        drawRoundRect(innerBrush, innerRim.topLeft, innerRim.size, innerRadius,
                            alpha = p, style = Stroke(1.2.dp.toPx()))
                    }
                }
                // Bloom extends outside both outlines, with a sharp reflection above it.
                drawBloom(bloomLayer) {
                    clipPath(mask, ClipOp.Difference) {
                        glint(rail, railLight, .75f, 1.35f, true, false, dark)
                        glint(rail, railLight + PI.toFloat(), .30f, 1.2f, true, false, dark)
                    }
                    if (p > .001f) {
                        glint(rect, lensLight, p, .82f, true, true, dark)
                        glint(rect, lensLight + PI.toFloat(), p * .68f, .80f, true, true, dark)
                    }
                }
                if (p > .001f) {
                    glint(rect, lensLight, p, .82f, false, true, dark)
                    glint(rect, lensLight + PI.toFloat(), p * .68f, .80f, false, true, dark)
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
    Column(Modifier.fillMaxHeight().weight(1f).selectable(selected,
        interactionSource = remember { MutableInteractionSource() }, indication = null,
        role = Role.Tab, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        top.yukonga.miuix.kmp.basic.Icon(icon, null, Modifier.size(21.dp), tint = tint)
        top.yukonga.miuix.kmp.basic.Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}



// Port of the two opposing radial highlights in Ceromis _GlassLighting.
private fun DrawScope.glint(rect: Rect, direction: Float, strength: Float,
                            spread: Float, bloom: Boolean, lens: Boolean, dark: Boolean = true) {
    val light = rect.center + Offset(cos(direction) * rect.width * .47f,
        sin(direction) * rect.height * .46f)
    val midTint = if (dark || !lens) Color.White else Color(0xFFD8E8FF)
    val brush = Brush.radialGradient(
        0f to Color.White.copy(strength), .30f to midTint.copy(.78f * strength),
        1f to midTint.copy(0f), center = light, radius = rect.height * spread)
    val edge = rect.deflate(1.2.dp.toPx())
    val width = if (bloom) 3.5f else if (lens) 1.65f else 1f
    drawRoundRect(brush, edge.topLeft, edge.size, CornerRadius(min(edge.width, edge.height) / 2),
        style = Stroke(width.dp.toPx()))
}

private fun DrawScope.drawBloom(layer: GraphicsLayer?, lights: DrawScope.() -> Unit) {
    if (layer == null) {
        // Older Android releases have no RenderEffect. Use a soft, wider reflection.
        drawContext.canvas.saveLayer(Rect(Offset.Zero, size).inflate(12.dp.toPx()), Paint().apply { alpha = .30f })
        lights()
        drawContext.canvas.restore()
        return
    }
    val inset = 12.dp.roundToPx()
    layer.record(androidx.compose.ui.unit.Density(density, fontScale), layoutDirection, IntSize(size.width.roundToInt() + inset * 2, size.height.roundToInt() + inset * 2)) {
        translate(inset.toFloat(), inset.toFloat()) { lights() }
    }
    translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(layer) }
}
