/*
 * Native Compose adaptation of Ceromis liquid-glass-tab-all-android and the
 * KernelSU Manager floating bar (Apache 2.0). See third_party/liquid-glass/NOTICE.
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
    val bloomLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val innerShadowLayer = if (supportsBarBlur()) rememberGraphicsLayer() else null
    val glassSample = if (supportsBarBlur()) rememberGraphicsLayer() else null
    var barBoxOrigin by remember { mutableStateOf(Offset.Zero) }
    val screenDensity = androidx.compose.ui.platform.LocalDensity.current
    // Matches Ceromis/liquid-glass-tab-all-android _lensBlur (sigma = 4 logical px).
    val glassBlur = remember(screenDensity) {
        if (supportsBarBlur()) {
            val sigma = with(screenDensity) { 4.dp.toPx() }
            BlurEffect(sigma, sigma, TileMode.Clamp)
        } else null
    }
    DisposableEffect(bloomLayer, innerShadowLayer, screenDensity) {
        val radius = with(screenDensity) { 2.3.dp.toPx() }
        bloomLayer?.renderEffect = BlurEffect(radius, radius, TileMode.Decal)
        // SukiSU FloatingBottomBar InnerShadow radius = 8.dp.
        val innerRadius = with(screenDensity) { 8.dp.toPx() }
        innerShadowLayer?.renderEffect = BlurEffect(innerRadius, innerRadius, TileMode.Clamp)
        onDispose { }
    }
    val surface = MaterialTheme.colorScheme.surface
    val dark = surface.luminance() < .5f
    // Exact Ceromis glassTint: pure Color.White in light mode, surface in dark mode.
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
        // Layer 1: Outer elevation shadow strictly outside the translucent glass (rail union droplet).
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
            shadowElevation = 7.dp.toPx()
        })

        // Layer 2: Unified (rail union droplet) glass body + live backdrop refraction.
        // Mirrors Ceromis _GlassClipper + BackdropFilter(nav_backdrop.frag) + _GlassLighting tint:
        // one seamless PathOperation.Union with zero DstOut hole and zero rail seam across the droplet.
        Box(Modifier.matchParentSize()
            .onGloballyPositioned { barBoxOrigin = it.positionInRoot() }
            .graphicsLayer {
                translationX = maxPull.toPx() * pull
            }.drawWithCache {
                val rail = Path().apply { addRoundRect(railBounds(size, density)) }
                val aperture = Path()
                val union = Path()
                onDrawWithContent {
                    if (size.width < 1f || size.height < 1f) return@onDrawWithContent
                    val drop = lens()
                    val clipShape = if (drop.pressure <= .001f) {
                        rail
                    } else {
                        val r = drop.onBackdrop(size, density)
                        aperture.reset()
                        aperture.addRoundRect(RoundRect(r, CornerRadius(min(r.width, r.height) / 2)))
                        union.reset()
                        union.op(rail, aperture, PathOperation.Union)
                        union
                    }
                    val hasLiveBackdrop = blurEnabled && backdrop.layer != null && glassSample != null
                    clipPath(clipShape) {
                        this@onDrawWithContent.drawContent()
                        // Ceromis _GlassLighting line 633: uniform pure glassTint (0.39 over blurred
                        // refracted backdrop, or 0.78 clean frosted glass when blur is turned off).
                        drawRect(glassTint.copy(alpha = if (hasLiveBackdrop) .39f else .78f))
                    }
                }
            }.graphicsLayer {
                val source = if (blurEnabled) backdrop.layer else null
                renderEffect = if (source != null) {
                    shaders?.backdrop?.effect(size, density, effectiveLens(), accent)
                } else null
            }.drawBehind {
                if (size.width < 1f || size.height < 1f) return@drawBehind
                val source = if (blurEnabled) backdrop.layer else null
                if (source != null && glassSample != null) {
                    val pullPx = maxPull.toPx() * pull
                    val delta = backdrop.origin - barBoxOrigin - Offset(pullPx, 0f)
                    glassSample.record {
                        translate(delta.x, delta.y) { drawLayer(source) }
                    }
                    glassSample.renderEffect = glassBlur
                    drawRect(glassTint)
                    drawLayer(glassSample)
                }
            })

        // Layer 3 & 4: Lighting, bevels, opposing white glints, and magnified/dispersed tab items.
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
            // 1:1 port of Ceromis _GlassLighting (rail inner bevel, idle neutral pill,
            // droplet top/bottom inner shadow bevel, and opposing pure-white radial glints).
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
                    // The rim of the bar must not cross the expanded lens.
                    clipPath(railClip) {
                        clipPath(mask, ClipOp.Difference) {
                            val bevelRect = rail.deflate(.5.dp.toPx())
                            drawRoundRect(
                                Brush.verticalGradient(
                                    0f to Color.White.copy(if (dark) .31f else .92f),
                                    .48f to Color.White.copy(if (dark) .13f else .50f),
                                    1f to if (dark) Color(0x30FFFFFF) else Color(0x160D1924),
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
                    drawRoundRect(
                        if (dark) Color.White else Color.Black,
                        rect.topLeft,
                        rect.size,
                        radius,
                        alpha = .11f * (1f - p),
                    )
                    if (p > .001f) {
                        // SukiSU FloatingBottomBar: neutral body tint + 8dp 360-degree inner shadow
                        // plus localized neutral-gray contrast pockets in light mode so pure-white
                        // specular highlights pop cleanly without introducing any color cast.
                        drawRoundRect(
                            Color.Black,
                            rect.topLeft,
                            rect.size,
                            radius,
                            alpha = (if (dark) .03f else .04f) * p,
                        )
                        clipPath(mask) {
                            val shadowAlpha = (if (dark) .15f else .22f) * p
                            if (innerShadowLayer != null && size.width >= 1f && size.height >= 1f) {
                                val inset = 28.dp.roundToPx()
                                val layerW = size.width.roundToInt() + inset * 2
                                val layerH = size.height.roundToInt() + inset * 2
                                innerShadowLayer.alpha = shadowAlpha
                                innerShadowLayer.record(
                                    androidx.compose.ui.unit.Density(density, fontScale),
                                    layoutDirection,
                                    IntSize(layerW, layerH),
                                ) {
                                    translate(inset.toFloat(), inset.toFloat()) {
                                        clipPath(mask, ClipOp.Difference) {
                                            drawRect(
                                                Color.Black,
                                                topLeft = Offset(-inset.toFloat(), -inset.toFloat()),
                                                size = Size(layerW.toFloat(), layerH.toFloat()),
                                            )
                                        }
                                    }
                                }
                                translate(-inset.toFloat(), -inset.toFloat()) { drawLayer(innerShadowLayer) }
                            } else {
                                for (step in 1..4) {
                                    val strokeWidth = (step * 2.2f).dp.toPx()
                                    drawRoundRect(
                                        Color.Black,
                                        rect.topLeft,
                                        rect.size,
                                        radius,
                                        alpha = shadowAlpha * .22f,
                                        style = Stroke(strokeWidth),
                                    )
                                }
                            }
                            if (!dark) {
                                val primaryAnchor = rect.center + Offset(
                                    cos(lensLight) * rect.width * .44f,
                                    sin(lensLight) * rect.height * .42f,
                                )
                                drawRect(
                                    Brush.radialGradient(
                                        0f to Color.Black.copy(.14f * p),
                                        .45f to Color.Black.copy(.07f * p),
                                        1f to Color.Transparent,
                                        center = primaryAnchor,
                                        radius = rect.height * .62f,
                                    ),
                                    rect.topLeft,
                                    rect.size,
                                )
                                val secondaryAngle = lensLight + PI.toFloat()
                                val secondaryAnchor = rect.center + Offset(
                                    cos(secondaryAngle) * rect.width * .44f,
                                    sin(secondaryAngle) * rect.height * .42f,
                                )
                                drawRect(
                                    Brush.radialGradient(
                                        0f to Color.Black.copy(.10f * p),
                                        .45f to Color.Black.copy(.05f * p),
                                        1f to Color.Transparent,
                                        center = secondaryAnchor,
                                        radius = rect.height * .58f,
                                    ),
                                    rect.topLeft,
                                    rect.size,
                                )
                            }
                        }
                    }
                    // Bloom extends outside both outlines, with a sharp pure-white reflection above it.
                    drawBloom(bloomLayer) {
                        clipPath(railClip) {
                            clipPath(mask, ClipOp.Difference) {
                                glint(rail, railLight, .75f, 1.35f, true, false)
                                glint(rail, railLight + PI.toFloat(), .30f, 1.2f, true, false)
                            }
                        }
                        if (p > .001f) {
                            glint(rect, lensLight, p, .82f, true, true)
                            glint(rect, lensLight + PI.toFloat(), p * .68f, .80f, true, true)
                        }
                    }
                    if (p > .001f) {
                        glint(rect, lensLight, p, .82f, false, true)
                        glint(rect, lensLight + PI.toFloat(), p * .68f, .80f, false, true)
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

// 1:1 port of the two opposing pure-white radial highlights in Ceromis _GlassLighting.
private fun DrawScope.glint(
    rect: Rect,
    direction: Float,
    strength: Float,
    spread: Float,
    bloom: Boolean,
    lens: Boolean,
) {
    val light = rect.center + Offset(
        cos(direction) * rect.width * .47f,
        sin(direction) * rect.height * .46f,
    )
    val brush = Brush.radialGradient(
        0f to Color.White.copy(strength),
        .30f to Color.White.copy(.78f * strength),
        1f to Color.White.copy(0f),
        center = light,
        radius = rect.height * spread,
    )
    val edge = rect.deflate(1.2.dp.toPx())
    val width = if (bloom) 2.8f else if (lens) 1.35f else 1f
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
        // Older Android releases have no RenderEffect. Use a soft, wider reflection.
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
