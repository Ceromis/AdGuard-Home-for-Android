package com.adguardhome.android.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "ThemeBackground"

/**
 * 读取视频显示宽高比(含旋转),用来把 TextureView 摆成与视频相同的比例。
 * 只要 View 与视频比例一致,MediaPlayer 无论采用 SCALE_TO_FIT / WITH_CROPPING
 * 还是某些 ROM 上直接拉伸的实现,结果都不会变形。
 */
private fun readVideoAspect(path: String): Float? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (w <= 0 || h <= 0) {
            null
        } else {
            val swapped = rotation == 90 || rotation == 270
            val vw = if (swapped) h else w
            val vh = if (swapped) w else h
            if (vw <= 0 || vh <= 0) null else vw.toFloat() / vh.toFloat()
        }
    } catch (e: Throwable) {
        Log.w(TAG, "readVideoAspect failed", e)
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * 全局视频时钟 + 单一解码器仲裁。
 *
 * 主页和子页面各有独立的不透明背景层,会各创建一个 ThemeVideoView / MediaPlayer。
 * 若放任它们各自播放,每次进子页面都从头开始,切回主页又是另一个进度,用户就会看到
 * "各个页面视频进度不一样";而且多个解码器同时跑更耗电。
 *
 * 这里让所有实例共享播放位置,并且只允许最上层的实例解码:attach 顺序即 Z 序,
 * 后来者成为 top,前者暂停并交出进度;top 销毁后由下面的实例从共享位置接着播。
 * 所有操作都在主线程(View attach/detach、Compose factory/update),无需加锁。
 */
private object ThemeVideoClock {
    @Volatile
    var positionMs: Int = 0
    private val stack = ArrayList<ThemeVideoView>(2)

    fun onAttach(view: ThemeVideoView) {
        stack.lastOrNull()?.onYield()
        stack.add(view)
        view.onBecomeTop()
    }

    fun onDetach(view: ThemeVideoView) {
        stack.remove(view)
        stack.lastOrNull()?.onBecomeTop()
    }

    fun reset() {
        positionMs = 0
    }
}

class ThemeVideoView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {

    private var player: MediaPlayer? = null
    private var source: String? = null
    private var revision = -1
    private var wantPlaying = false
    private var isTop = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (!isTop) return
            savePosition()
            handler.postDelayed(this, 400L)
        }
    }

    /** 拿不到视频元数据时用播放器上报的尺寸兜底。 */
    var onVideoSize: ((Int, Int) -> Unit)? = null

    init {
        surfaceTextureListener = this
    }

    fun attach(path: String, rev: Int) {
        if (source == path && revision == rev) return
        // 换了素材才归零;新页面首次 attach 不能清掉共享进度,否则又变成从头播。
        if (revision != -1 && rev != revision) ThemeVideoClock.reset()
        releasePlayer()
        source = path
        revision = rev
        if (surfaceTexture != null) startPlayer()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        startPlayer()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (isTop) savePosition()
        releasePlayer()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) resume() else pause()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ThemeVideoClock.onAttach(this)
    }

    override fun onDetachedFromWindow() {
        if (isTop) savePosition()
        pause()
        ThemeVideoClock.onDetach(this)
        isTop = false
        handler.removeCallbacks(ticker)
        releasePlayer()
        super.onDetachedFromWindow()
    }

    private fun startPlayer() {
        val surface = surfaceTexture ?: return
        val path = source ?: return
        if (player != null) return
        val media = MediaPlayer()
        try {
            media.setSurface(Surface(surface))
            media.setDataSource(path)
            media.isLooping = true
            media.setVolume(0f, 0f)
            media.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) onVideoSize?.invoke(w, h)
            }
            media.setOnPreparedListener { mp ->
                // 不依赖 VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING:部分 ROM 会忽略它,
                // 视频被直接拉伸铺满 Surface。等比由外层把 View 摆成视频比例来保证。
                runCatching { mp.seekTo(ThemeVideoClock.positionMs) }
                if (wantPlaying && isTop) runCatching { mp.start() }
            }
            media.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                true
            }
            media.prepareAsync()
            player = media
        } catch (e: Throwable) {
            Log.e(TAG, "startPlayer failed: $path", e)
            runCatching { media.release() }
        }
    }

    internal fun onBecomeTop() {
        isTop = true
        player?.let { p ->
            runCatching {
                val target = ThemeVideoClock.positionMs
                if (kotlin.math.abs(p.currentPosition - target) > 300) p.seekTo(target)
            }
            if (wantPlaying) runCatching { if (!p.isPlaying) p.start() }
        }
        startTicker()
    }

    internal fun onYield() {
        savePosition()
        isTop = false
        runCatching { player?.takeIf { it.isPlaying }?.pause() }
        handler.removeCallbacks(ticker)
    }

    private fun savePosition() {
        runCatching { player?.let { ThemeVideoClock.positionMs = it.currentPosition } }
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        if (isTop) handler.postDelayed(ticker, 400L)
    }

    private fun resume() {
        wantPlaying = true
        if (!isTop) return
        player?.let { p -> runCatching { if (!p.isPlaying) p.start() } }
    }

    private fun pause() {
        wantPlaying = false
        player?.let { p -> runCatching { if (p.isPlaying) p.pause() } }
    }

    private fun releasePlayer() {
        player?.let { p -> runCatching { p.release() } }
        player = null
    }
}

@Composable
fun ThemeVideoBackground(modifier: Modifier, revision: Int) {
    val context = LocalContext.current
    val file = remember { File(context.filesDir, THEME_BACKGROUND_VIDEO) }

    val metaAspect by produceState<Float?>(initialValue = null, file, revision) {
        value = withContext(Dispatchers.IO) { readVideoAspect(file.absolutePath) }
    }
    var liveSize by remember(file, revision) { mutableStateOf<Pair<Int, Int>?>(null) }
    val aspect = metaAspect ?: liveSize?.let { (w, h) ->
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else null
    }

    ThemeMediaBox(modifier = modifier, aspect = aspect) { child ->
        AndroidView(
            modifier = child,
            factory = { ctx ->
                ThemeVideoView(ctx).also { view ->
                    view.onVideoSize = { w, h -> liveSize = w to h }
                }
            },
            update = { view -> view.attach(file.absolutePath, revision) },
        )
    }
}
