package com.adguardhome.android.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowInsetsControllerCompat
import com.adguardhome.android.ManagerApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File
import java.io.FileOutputStream

enum class UiStyle { MIUIX, DEFAULT, MATERIAL }

// 自定义背景图固定放在 App 私有目录,每次选图覆盖同一个文件,
// 不产生副本、不堆积缓存,也不需要额外的存储权限。
const val THEME_BACKGROUND_FILE = "theme_background.png"
const val THEME_BACKGROUND_VIDEO = "theme_background.mp4"

data class ThemeSettings(
    val style: UiStyle = UiStyle.MIUIX,
    val dark: Boolean = false,
    val monet: Boolean = false,
    val floatingBar: Boolean = true,
    val blurBars: Boolean = false,
    val predictiveBack: Boolean = false,
    val accent: Int = 0xFF0067C0.toInt(),
    // 背景是否启用(实际文件名固定为 THEME_BACKGROUND_FILE / THEME_BACKGROUND_VIDEO)。
    val backgroundEnabled: Boolean = false,
    // false=静态图片,true=MP4 动态壁纸。
    val backgroundVideo: Boolean = false,
    // 每次换素材自增,用作 produceState / 播放器重启的 key,保证同名覆盖后能重新加载。
    val backgroundRevision: Int = 0,
    // 0..100,背景不透明度百分比。
    val backgroundAlpha: Int = 100,
    // 0..100,功能区块(卡片)不透明度百分比。
    val blockAlpha: Int = 100,
    // 1f..3f,画面放大倍数;放大后配合位移即等于裁切出想展示的区域。
    val backgroundScale: Float = 1f,
    // -1f..1f,相对半屏宽度的水平位移。
    val backgroundOffsetX: Float = 0f,
    // -1f..1f,相对半屏高度的垂直位移。
    val backgroundOffsetY: Float = 0f,
)

val LocalThemeSettings = compositionLocalOf { mutableStateOf(ThemeSettings()) }

@Composable
fun ManagerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val settings = remember { mutableStateOf(readThemeSettings(context, systemDark)) }
    val value = settings.value
    val colors = managerColorScheme(value, value.dark)


    LaunchedEffect(value.dark) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !value.dark
            isAppearanceLightNavigationBars = !value.dark
        }
    }

    val themedContent: @Composable () -> Unit = {
        MaterialTheme(colorScheme = colors) {
            // Miuix 容器只提供它自己的 LocalContentColor,Material 文本拿不到,
            // 会退回默认黑色;这里在根节点补上跟随主题的内容色。
            CompositionLocalProvider(
                LocalContentColor provides colors.onBackground,
                LocalThemeSettings provides settings,
                content = content,
            )
        }
    }
    // Keep one stable theme node around the app. Replacing the root wrapper when
    // switching style disposes the pager and makes the manager appear to restart.
    MiuixTheme(
        controller = ThemeController(
            colorSchemeMode = if (value.dark) ColorSchemeMode.Dark else ColorSchemeMode.Light,
            keyColor = colors.primary,
            isDark = value.dark,
        ),
        content = themedContent,
    )
}


fun readThemeSettings(context: Context, systemDark: Boolean = isNightMode(context)): ThemeSettings {
    val prefs = context.getSharedPreferences("theme_config", 0)
    val isVideo = prefs.getBoolean("bg_video", false)
    val mediaFile = File(context.filesDir, if (isVideo) THEME_BACKGROUND_VIDEO else THEME_BACKGROUND_FILE)
    val backgroundEnabled = prefs.getBoolean("bg_enabled", false) && mediaFile.isFile
    return ThemeSettings(
        style = when (prefs.getString("mode", "miuix")) {
            "default" -> UiStyle.DEFAULT
            "material" -> UiStyle.MATERIAL
            else -> UiStyle.MIUIX
        },
        dark = prefs.getBoolean("dark", systemDark),
        monet = prefs.getBoolean("monet", false),
        floatingBar = prefs.getBoolean("floating", true),
        blurBars = prefs.getBoolean("blur", false),
        predictiveBack = prefs.getBoolean("gesture", false),
        accent = prefs.getInt("accent", 0xFF0067C0.toInt()),
        backgroundEnabled = backgroundEnabled,
        backgroundVideo = isVideo,
        backgroundRevision = prefs.getInt("bg_revision", 0),
        backgroundAlpha = prefs.getInt("bg_alpha", 100).coerceIn(0, 100),
        blockAlpha = prefs.getInt("block_alpha", 100).coerceIn(0, 100),
        backgroundScale = prefs.getFloat("bg_scale", 1f).coerceIn(0.5f, 3f),
        backgroundOffsetX = prefs.getFloat("bg_dx", 0f).coerceIn(-1f, 1f),
        backgroundOffsetY = prefs.getFloat("bg_dy", 0f).coerceIn(-1f, 1f),
    )
}

@Composable
fun managerColorScheme(settings: ThemeSettings, dark: Boolean): androidx.compose.material3.ColorScheme {
    val context = LocalContext.current
    val accent = Color(settings.accent)
    val accentOn = if (accent.luminance() > 0.48f) Color(0xFF111111) else Color.White
    val accentContainer = if (dark) {
        Color(
            red = accent.red * 0.38f + 0.08f,
            green = accent.green * 0.38f + 0.08f,
            blue = accent.blue * 0.38f + 0.08f,
        )
    } else {
        Color(
            red = accent.red * 0.18f + 0.82f,
            green = accent.green * 0.18f + 0.82f,
            blue = accent.blue * 0.18f + 0.82f,
        )
    }
    val fixedLight = lightColorScheme(
        primary = accent,
        onPrimary = accentOn,
        primaryContainer = accentContainer,
        onPrimaryContainer = if (accentContainer.luminance() > 0.48f) Color(0xFF111111) else Color.White,
        secondary = Color(0xFF006C4C),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD8E7DF),
        onSecondaryContainer = Color(0xFF10211A),
        tertiary = Color(0xFF565E71),
        tertiaryContainer = Color(0xFFE1E2E8),
        background = Color(0xFFF6F8FC),
        onBackground = Color(0xFF191C20),
        surface = Color.White,
        onSurface = Color(0xFF191C20),
        surfaceVariant = Color(0xFFE1E3E8),
        onSurfaceVariant = Color(0xFF44474E),
        surfaceTint = Color.Transparent,
        outline = Color(0xFF74777F),
        surfaceContainer = Color.White,
        surfaceContainerLow = Color.White,
        surfaceContainerLowest = Color.White,
        surfaceContainerHigh = Color(0xFFF0F2F6),
        surfaceContainerHighest = Color(0xFFE8EBF0),
    )
    val fixedDark = darkColorScheme(
        primary = accent,
        onPrimary = accentOn,
        primaryContainer = accentContainer,
        onPrimaryContainer = if (accentContainer.luminance() > 0.48f) Color(0xFF111111) else Color.White,
        secondary = Color(0xFF6FDBAF),
        secondaryContainer = Color(0xFF253B33),
        background = Color(0xFF16181C),
        surface = Color(0xFF202329),
        surfaceVariant = Color(0xFF44474E),
        surfaceTint = Color.Transparent,
        surfaceContainer = Color(0xFF202329),
        surfaceContainerLow = Color(0xFF1B1E23),
        surfaceContainerLowest = Color(0xFF121418),
        surfaceContainerHigh = Color(0xFF292D34),
        surfaceContainerHighest = Color(0xFF33373E),
    )
    return if (settings.monet && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) fixedDark else fixedLight
}

private fun isNightMode(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

fun saveTheme(context: android.content.Context, value: ThemeSettings) {
    val prefs = context.getSharedPreferences("theme_config", 0)
    // HiddenApiBypass + 反射只在 predictiveBack 真的变化时才跑一次。
    // 滑块拖动期间不落盘,避免每帧反射与磁盘 IO 造成掉帧。
    val oldGesture = prefs.getBoolean("gesture", false)
    prefs.edit()
        .putString("mode", value.style.name.lowercase())
        .putBoolean("dark", value.dark)
        .putBoolean("monet", value.monet)
        .putBoolean("floating", value.floatingBar)
        .putBoolean("blur", value.blurBars)
        .putBoolean("gesture", value.predictiveBack)
        .putInt("accent", value.accent)
        .putBoolean("bg_enabled", value.backgroundEnabled)
        .putBoolean("bg_video", value.backgroundVideo)
        .putInt("bg_revision", value.backgroundRevision)
        .putInt("bg_alpha", value.backgroundAlpha)
        .putInt("block_alpha", value.blockAlpha)
        .putFloat("bg_scale", value.backgroundScale)
        .putFloat("bg_dx", value.backgroundOffsetX)
        .putFloat("bg_dy", value.backgroundOffsetY)
        .apply()
    if (oldGesture != value.predictiveBack) {
        ManagerApplication.setPredictiveBack(context.applicationInfo, value.predictiveBack)
    }
}

/**
 * 把选中的图片缩放后存到 App 私有目录的固定文件名。
 * 用固定的一个文件反复覆盖,不产生副本、不堆积缓存,也不需要存储权限。
 * 最长边限制到 1600px,避免超大壁纸直接解码造成 OOM。
 */
fun saveThemeBackground(context: Context, uri: Uri): Boolean {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // inJustDecodeBounds=true 时 decodeStream 只填 outWidth/outHeight 并固定返回 null,
        // 这是正常行为;这里只判断输入流能否打开,不能把 decode 的返回值当成败判据。
        val probe = context.contentResolver.openInputStream(uri) ?: return false
        probe.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return false
        var sample = 1
        while (longest / sample > 1600) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return false
        val target = File(context.filesDir, THEME_BACKGROUND_FILE)
        val tmp = File(context.filesDir, "$THEME_BACKGROUND_FILE.tmp")
        FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        // 固定文件名只保留当前类型,切到图片时清掉旧视频,不浪费存储空间。
        runCatching { File(context.filesDir, THEME_BACKGROUND_VIDEO).delete() }
        true
    } catch (e: Throwable) {
        Log.e("ThemeBackground", "saveThemeBackground failed: $uri", e)
        false
    }
}

/** 把选中的视频原样复制到 App 私有目录的固定文件,不需要额外权限。 */
fun saveThemeVideo(context: Context, uri: Uri): Boolean {
    return try {
        val target = File(context.filesDir, THEME_BACKGROUND_VIDEO)
        val tmp = File(context.filesDir, "$THEME_BACKGROUND_VIDEO.tmp")
        val input = context.contentResolver.openInputStream(uri) ?: return false
        input.use { src -> FileOutputStream(tmp).use { dst -> src.copyTo(dst, 1024 * 1024) } }
        if (tmp.length() <= 0) {
            tmp.delete()
            return false
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        // 固定文件名只保留当前类型,切到视频时清掉旧图片。
        runCatching { File(context.filesDir, THEME_BACKGROUND_FILE).delete() }
        true
    } catch (e: Throwable) {
        Log.e("ThemeBackground", "saveThemeVideo failed: $uri", e)
        false
    }
}

/** 自定义背景启用时,页面容器改透明才能透出底层背景图;未启用时保持原色,观感不变。 */
@Composable
fun pageContainerColor(base: Color): Color =
    if (LocalThemeSettings.current.value.backgroundEnabled) Color.Transparent else base

/** 功能区块(卡片)背景的不透明度,文字内容色不受影响。 */
@Composable
fun blockContainerColor(base: Color): Color {
    val alpha = LocalThemeSettings.current.value.blockAlpha.coerceIn(0, 100) / 100f
    return base.copy(alpha = base.alpha * alpha)
}

/**
 * 自定义背景的统一取景容器:图片与视频共用同一套缩放/位移语义。
 *
 * 内容按自身宽高比等比放大到刚好覆盖屏幕,超出部分由容器裁掉。用户缩放作用于"内容尺寸",
 * 水平/垂直位置作用于"内容相对屏幕的位移",也就是在那块比屏幕大的原始画面里框选要展示的区域。
 * 位移如果放在外层背景上,默认已经铺满时只会把整幅画面挪走露出空边,根本取不到被裁掉的周边。
 */
@Composable
fun ThemeMediaBox(
    modifier: Modifier,
    aspect: Float?,
    content: @Composable (Modifier) -> Unit,
) {
    val settings = LocalThemeSettings.current.value
    val scale = settings.backgroundScale.coerceIn(0.5f, 3f)
    val dx = settings.backgroundOffsetX.coerceIn(-1f, 1f)
    val dy = settings.backgroundOffsetY.coerceIn(-1f, 1f)
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier.clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        val screenW = with(density) { maxWidth.toPx() }
        val screenH = with(density) { maxHeight.toPx() }
        val a = aspect
        val (baseW, baseH) = if (a != null && a > 0f && screenW > 0f && screenH > 0f) {
            if (a > screenW / screenH) Pair(screenH * a, screenH) else Pair(screenW, screenW / a)
        } else {
            Pair(screenW, screenH)
        }
        val viewW = baseW * scale
        val viewH = baseH * scale
        // 内容比屏幕多出来的部分才是可框选的余量;缩小时余量为 0,画面居中露出主题底色。
        val slackX = kotlin.math.max(0f, (viewW - screenW) / 2f)
        val slackY = kotlin.math.max(0f, (viewH - screenH) / 2f)

        // requiredSize 而非 size:size 会被父约束夹回屏幕宽高,cover 放大就失效了。
        val child = Modifier
            .requiredSize(
                with(density) { viewW.toDp() },
                with(density) { viewH.toDp() },
            )
            .graphicsLayer {
                translationX = -dx * slackX
                translationY = -dy * slackY
            }
        content(child)
    }
}

/** 全局自定义背景图层:图片或 MP4,统一等比裁切 + 缩放/位移选区,按百分比控制不透明度。 */
@Composable
fun ThemeBackground() {
    val settings = LocalThemeSettings.current.value
    if (!settings.backgroundEnabled || settings.backgroundAlpha <= 0) return

    // 外层只管透明度;缩放与位移由 ThemeMediaBox 作用在内容层上。
    val framing = Modifier
        .fillMaxSize()
        .alpha(settings.backgroundAlpha.coerceIn(0, 100) / 100f)

    if (settings.backgroundVideo) {
        ThemeVideoBackground(modifier = framing, revision = settings.backgroundRevision)
        return
    }

    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(
        initialValue = null,
        settings.backgroundEnabled,
        settings.backgroundRevision,
    ) {
        value = if (!settings.backgroundEnabled) null else withContext(Dispatchers.IO) {
            try {
                val file = File(context.filesDir, THEME_BACKGROUND_FILE)
                if (file.isFile) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
            } catch (_: Throwable) {
                null
            }
        }
    }
    bitmap?.let { bmp ->
        val aspect = if (bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else null
        ThemeMediaBox(modifier = framing, aspect = aspect) { child ->
            Image(
                bitmap = bmp,
                contentDescription = null,
                // child 的宽高比已与图片一致,FillBounds 不会变形。
                contentScale = ContentScale.FillBounds,
                modifier = child,
            )
        }
    }
}

