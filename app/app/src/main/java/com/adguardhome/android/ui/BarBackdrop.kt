package com.adguardhome.android.ui

import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

internal fun supportsBarBlur() = Build.VERSION.SDK_INT >= 31

class LayerBackdrop(val layer: GraphicsLayer?) {
    var origin by mutableStateOf(Offset.Zero)
}

@Composable
internal fun rememberLayerBackdrop(enabled: Boolean): LayerBackdrop {
    val layer = if (enabled && supportsBarBlur()) rememberGraphicsLayer() else null
    return remember(layer) { LayerBackdrop(layer) }
}

internal fun Modifier.layerBackdrop(backdrop: LayerBackdrop): Modifier {
    val layer = backdrop.layer ?: return this
    return onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

// Blur only the sampled region. Foreground text and icons stay crisp.
internal fun Modifier.textureBlur(backdrop: LayerBackdrop, shape: Shape, blurRadius: Float, tint: Color) =
    this.composed {
        val source = backdrop.layer ?: return@composed Modifier
        var origin by remember { mutableStateOf(Offset.Zero) }
        val sample = rememberGraphicsLayer()
        val blur = remember(blurRadius) { BlurEffect(blurRadius, blurRadius, TileMode.Clamp) }
        Modifier.onGloballyPositioned { origin = it.positionInRoot() }.clip(shape).drawWithContent {
            val delta = backdrop.origin - origin
            sample.record {
                translate(delta.x, delta.y) { drawLayer(source) }
            }
            sample.renderEffect = blur
            drawRect(tint.copy(alpha = 1f))
            drawLayer(sample)
            drawRect(tint)
            drawContent()
        }
    }

