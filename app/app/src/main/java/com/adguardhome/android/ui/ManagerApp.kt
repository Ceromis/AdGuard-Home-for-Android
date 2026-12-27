package com.adguardhome.android.ui

import android.content.Intent
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import com.adguardhome.android.TunManifest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.zIndex
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import com.adguardhome.android.ApiClient
import com.adguardhome.android.CoreConsoleActivity
import com.adguardhome.android.ModuleControlClient
import com.adguardhome.android.parsePortOutput
import com.adguardhome.android.syncApiPortFromBridge
import com.adguardhome.android.liveisland.LiveIslandSettingsPage
import com.adguardhome.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Card as MiuixCardBase
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.NavigationBarItem as MiuixNavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.basic.TextField as MiuixTextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.window.WindowDialog

private val queryRuleName = Regex("[a-z0-9_-]{1,63}(\\.[a-z0-9_-]{1,63})*")

private data class QueryEntry(val domain: String, val type: String, val client: String, val reason: String) {
    val name = domain.trimEnd('.').lowercase()
    val reverseLookup = type.equals("PTR", ignoreCase = true) &&
        (name.endsWith(".ip6.arpa") || name.endsWith(".in-addr.arpa"))
    val status = when {
        reason == "FilteredInvalid" -> "无效查询"
        reason.startsWith("Rewrite") || reason == "FilteredSafeSearch" -> "已重写"
        reason.startsWith("Filtered") || reason.startsWith("Blocked") -> "已拦截"
        else -> "已放行"
    }
    val blocked = status == "已拦截"
    val canEditRule = name.length <= 253 && queryRuleName.matches(name) &&
        (status == "已放行" || blocked)
    val blockRule = "||$name^\$important"
    val allowRule = "@@$blockRule"
}
private enum class FilterList(val label: String, val key: String, val whitelist: Boolean) {
    BLOCK("拦截列表", "filters", false),
    ALLOW("允许列表", "whitelist_filters", true),
}

private data class FilterEntry(val name: String, val url: String, val rules: Int, val enabled: Boolean, val id: Long = 0)
private data class EditableRule(val id: Long, val value: String)
private const val FILTER_SNAPSHOT_PREFS = "filter_subscription_snapshot"
private const val CEROMIS_RULES = "https://raw.githubusercontent.com/Ceromis/AdGuard-Home-for-Android/main/rules"
private val DEFAULT_FILTERS = listOf(
    FilterEntry("GOODBYEADS", "https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt", 0, true),
    FilterEntry("AdGuard DNS Filter", "https://filters.adtidy.org/android/filters/15_optimized.txt", 0, true),
    FilterEntry("Malicious URL Blocklist (URLHaus)", "https://adguardteam.github.io/HostlistsRegistry/assets/filter_11.txt", 0, true),
    FilterEntry("Ceromis 拦截", "$CEROMIS_RULES/block.txt", 0, true, 1797552001L),
)
private val DEFAULT_ALLOW_FILTERS = listOf(
    FilterEntry("GOODBYEADS", "https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/allow.txt", 0, true, 1721861844L),
    FilterEntry("Ceromis 放行", "$CEROMIS_RULES/allow.txt", 0, true, 1797552002L),
)
private enum class LinkState { CONNECTING, READY, UNAVAILABLE }

private data class Dashboard(val running: Boolean, val protection: Boolean, val total: Long, val blocked: Long, val pauseUntil: Long = 0L,
    val link: LinkState = LinkState.READY, val hasStats: Boolean = false,
    val hasProtection: Boolean = false, val statsFresh: Boolean = false,
) {
    val title: String get() = when (link) {
        LinkState.CONNECTING -> "正在连接模块"
        LinkState.UNAVAILABLE -> "连接异常，运行状态未知"
        LinkState.READY -> if (running) "广告拦截正在运行" else "AdGuard Home 已停止"
    }
    val statsLabel: String get() = when {
        !hasStats -> "最近 24 小时 · 暂无数据"
        !statsFresh || link != LinkState.READY -> "最近 24 小时 · 上次读取"
        else -> "最近 24 小时"
    }
    val canControl: Boolean get() = link == LinkState.READY && running && hasProtection
    val rate: Double get() = if (total == 0L) 0.0 else blocked * 100.0 / total
}

private fun pauseDeadline(status: JSONObject, fallback: Long): Long {
    if (status.optBoolean("protection_enabled")) return 0L
    val now = System.currentTimeMillis()
    for (key in listOf("protection_disabled_until", "protection_until", "disabled_until")) {
        val raw = status.opt(key)
        val parsed = when (raw) {
            is String -> runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
            is Number -> {
                // AGH 在不同版本里既用过绝对 epoch 秒,也曾给过 ms。
                // 10B 之内都按秒,10B 以上按 ms,避免 2286 年前的秒和 ms 混淆。
                val v = raw.toLong()
                if (v in 1 until 10_000_000_000L) v * 1_000L else v
            }
            else -> null
        }
        if (parsed != null && parsed > now) return parsed
    }
    // Keep an expired local deadline long enough for the UI timer to actively restore protection.
    if (fallback > 0L && fallback < Long.MAX_VALUE) return fallback
    // AGH 0.107 的 protection_disabled_duration 单位是微秒;
    // 历史上曾用过毫秒,所以做启发式判断:明显小于一天 ms 的数 (≤ 86_400_000) 当 ms 处理,
    // 其余按微秒 (除以 1000) 转成 ms。
    val rawDuration = status.optLong("protection_disabled_duration", 0L)
    val durationMillis = when {
        rawDuration <= 0L -> 0L
        rawDuration <= 86_400_000L -> rawDuration
        else -> rawDuration / 1_000L
    }
    return if (durationMillis > 0L) now + durationMillis.coerceAtMost(Long.MAX_VALUE - now) else Long.MAX_VALUE
}

private fun requireControlSuccess(result: ModuleControlClient.Result): ModuleControlClient.Result {
    if (result.code == 0) return result
    throw IOException(result.output.trim().ifBlank { "模块控制失败，状态码 ${result.code}" })
}

// Called on Dispatchers.IO after the core has accepted the new rules.
// A cache failure must not roll back or misreport a successful save.
private fun flushDnsCaches(api: ApiClient): Boolean {
    val core = runCatching { api.post("/control/cache_clear", JSONObject()) }.isSuccess
    val system = runCatching {
        requireControlSuccess(ModuleControlClient().execute("dns-flush")).output.trim() == "flushed"
    }.getOrDefault(false)
    return core && system
}

private fun ruleSavedMessage(message: String, flushed: Boolean) =
    if (flushed) message else "$message，部分 DNS 缓存未刷新"

private enum class MainPage(val label: String, val icon: ImageVector) {
    HOME("概览", Icons.Rounded.Home), LOG("查询", Icons.Rounded.ListAlt),
    FILTERS("过滤", Icons.Rounded.FilterAlt), PROXY("代理", Icons.Rounded.NearMe),
    SETTINGS("设置", Icons.Rounded.Settings)
}
private enum class SubPage { NONE, APPS, PLUGINS, PROXY, THEME, DNS, RULES, ABOUT, LIVE_ISLAND, AI }
private enum class ConfirmKind { UPDATE_FILTERS, CLEAR_CACHE, CLEAR_LOGS, RESTART, RECOVER }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdGuardManager() {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("manager_state", 0) }
    var extensionsEnabled by remember(prefs) {
        mutableStateOf(prefs.getBoolean("extensions_enabled", false))
    }
    fun activateExtensions() {
        if (extensionsEnabled) return
        extensionsEnabled = true
        prefs.edit().putBoolean("extensions_enabled", true).apply()
        Toast.makeText(context, "扩展测试功能已激活", Toast.LENGTH_SHORT).show()
    }
    val whitelist = remember { AppSelectionStore(context.applicationContext) }
    var subPage by remember { mutableStateOf(SubPage.NONE) }
    var renderedSubPage by remember { mutableStateOf(SubPage.NONE) }
    var backProgress by remember { mutableFloatStateOf(0f) }
    var predictiveCommit by remember { mutableStateOf(false) }
    val theme = LocalThemeSettings.current.value
    val activity = LocalActivity.current
    val backdrop = rememberLayerBackdrop(theme.style == UiStyle.MIUIX && (theme.blurBars || theme.floatingBar))
    LaunchedEffect(subPage) {
        if (subPage != SubPage.NONE) {
            renderedSubPage = subPage
            predictiveCommit = false
        }
    }
    PredictiveBackHandler(enabled = true) { progress ->
        var committed = false
        try {
            progress.collect { event ->
                backProgress = if (theme.predictiveBack && subPage != SubPage.NONE) event.progress else 0f
            }
            committed = true
            if (subPage != SubPage.NONE) {
                predictiveCommit = theme.predictiveBack
                backProgress = if (theme.predictiveBack) 1f else 0f
                subPage = SubPage.NONE
            } else {
                activity?.finish()
            }
        } finally {
            if (!committed) backProgress = 0f
        }
    }
    LaunchedEffect(subPage, predictiveCommit) {
        if (subPage == SubPage.NONE && predictiveCommit) {
            backProgress = 0f
            delay(450)
            predictiveCommit = false
        }
    }
    var pluginStates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var pluginRefresh by remember { mutableIntStateOf(0) }
    var pluginReady by remember { mutableStateOf(false) }
    var pluginUpdateVersion by remember { mutableStateOf<String?>(null) }
    var pluginCatalogChecked by remember { mutableStateOf(false) }
    val pages by remember { derivedStateOf {
        MainPage.entries.filter { it != MainPage.PROXY || pluginReady }
    } }
    val pager = rememberPagerState(pageCount = { pages.size })
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { pluginRefresh++ }
    LaunchedEffect(pluginRefresh) {
        pluginStates = withContext(Dispatchers.IO) {
            val client = ModuleControlClient()
            pluginCatalog.associate { entry ->
                entry.id to runCatching {
                    requireControlSuccess(client.execute(entry.statusAction)).output.trim()
                }.getOrDefault("offline")
            }
        }
        val result = pluginStates["tun"]?.takeUnless { it == "offline" }
        if (result != null && pluginReady != (result == "ready")) {
            val previous = pages.getOrNull(pager.currentPage)
            pluginReady = result == "ready"
            if (previous == MainPage.SETTINGS || previous == MainPage.PROXY)
                pager.requestScrollToPage(pages.lastIndex)
        }
    }
    LaunchedEffect(pluginStates["tun"], pluginRefresh) {
        if (pluginStates["tun"] != "ready") {
            pluginUpdateVersion = null
            return@LaunchedEffect
        }
        val cache = java.io.File(context.filesDir, "tun-catalog.json")
        val shouldFetch = !pluginCatalogChecked
        val update = withContext(Dispatchers.IO) {
            val installedVer = runCatching {
                requireControlSuccess(ModuleControlClient().execute("plugin-version")).output.trim()
            }.getOrDefault("")
            if (installedVer.isBlank()) return@withContext null
            val manifest = if (shouldFetch) {
                runCatching { TunManifest.fetch().also { cache.writeText(it.raw) } }.getOrNull()
                    ?: runCatching { TunManifest.parse(cache.readText(), Int.MAX_VALUE) }.getOrNull()
            } else {
                runCatching { TunManifest.parse(cache.readText(), Int.MAX_VALUE) }.getOrNull()
            }
            manifest?.takeIf { it.newerThan(installedVer) }?.version
        }
        if (shouldFetch) pluginCatalogChecked = true
        pluginUpdateVersion = update
    }
    val scope = rememberCoroutineScope()
    val primaryPageDepth by animateFloatAsState(
        targetValue = if (subPage == SubPage.NONE) 0f else 1f,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "primary page depth",
    )
    val page by remember(pager, theme.style, theme.floatingBar) {
        derivedStateOf { pages.getOrElse(if (theme.style == UiStyle.MIUIX && theme.floatingBar) pager.targetPage else pager.currentPage) { MainPage.SETTINGS } }
    }
    val touchingBar = remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    // Keep visited pages and their in-flight actions. Only warm the next page at launch.
    var warmNeighbor by remember { mutableStateOf(false) }
    LaunchedEffect(resumed) {
        if (resumed && !warmNeighbor) {
            delay(400)
            warmNeighbor = true
        }
    }
    val bottomBar = @Composable {
        ManagerBottomBar(pages, page, { target -> scope.launch {
            val distance = abs(pager.currentPage - pages.indexOf(target).coerceAtLeast(0))
            pager.animateScrollToPage(pages.indexOf(target).coerceAtLeast(0), animationSpec = tween(
                durationMillis = 330 + 45 * distance.coerceAtMost(2),
                easing = androidx.compose.animation.core.CubicBezierEasing(.22f, .72f, .18f, 1f)))
        } }, theme, backdrop, touchingBar)
    }
    val currentBackdrop by rememberUpdatedState(backdrop)
    val content = remember { movableContentOf<PaddingValues> { padding ->
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().layerBackdrop(currentBackdrop).padding(
                start = padding.calculateStartPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
            ),
            beyondViewportPageCount = pages.lastIndex,
            key = { pages[it].name },
        ) { index ->
            var loaded by remember { mutableStateOf(false) }
            val nearby by remember(pager, index) { derivedStateOf {
                index == pager.currentPage || index == pager.targetPage ||
                    (warmNeighbor && abs(index - pager.currentPage) == 1)
            } }
            if (!loaded && !nearby) {
                Spacer(Modifier.fillMaxSize())
                return@HorizontalPager
            }
            if (!loaded) androidx.compose.runtime.SideEffect { loaded = true }
            val animatePager = LocalThemeSettings.current.value.style == UiStyle.MIUIX
            Box(Modifier.fillMaxSize().graphicsLayer {
                if (animatePager) {
                    val distance = abs(pager.getOffsetDistanceInPages(index)).coerceAtMost(1f)
                    scaleX = 1f - .035f * distance
                    scaleY = scaleX
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                    alpha = 1f - distance * .22f
                }
            }) {
                when (pages[index]) {
                    MainPage.HOME -> ManagerPageScaffold("AdGuard Home") { OverviewPage(resumed && pager.settledPage == index, pluginReady) { subPage = SubPage.APPS } }
                    MainPage.LOG -> ManagerPageScaffold("查询") { QueryLogPage(pager.settledPage == index) }
                    MainPage.FILTERS -> ManagerPageScaffold("过滤") { FiltersPage(pager.settledPage == index) }
                    MainPage.PROXY -> ManagerPageScaffold("代理") { ProxyTabPage(resumed && pager.settledPage == index) }
                    MainPage.SETTINGS -> ManagerPageScaffold("设置") {
                        SettingsPage(
                            { subPage = SubPage.PLUGINS },
                            { subPage = SubPage.PROXY },
                            { subPage = SubPage.THEME },
                            { subPage = SubPage.DNS },
                            { subPage = SubPage.RULES },
                            { subPage = SubPage.ABOUT },
                            { subPage = SubPage.LIVE_ISLAND },
                            openAi = if (extensionsEnabled) ({ subPage = SubPage.AI }) else null,
                            pluginUpdateVersion = pluginUpdateVersion,
                        )
                    }
                }
            }
        }
    } }
    Box(Modifier.fillMaxSize()) {
        if (theme.style == UiStyle.MIUIX) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val depth = if (predictiveCommit) 0f else primaryPageDepth * (1f - backProgress)
                    translationX = -size.width * 0.08f * depth
                    scaleX = 1f - depth * 0.08f
                    scaleY = 1f - depth * 0.08f
                }
            ) {
                content(PaddingValues(0.dp))
                Box(Modifier.align(Alignment.BottomCenter)) { bottomBar() }
            }
        } else {
            Scaffold(
                bottomBar = bottomBar,
                containerColor = pageContainerColor(MaterialTheme.colorScheme.background),
                contentWindowInsets = WindowInsets(0),
            ) { content(it) }
        }
        AnimatedVisibility(
            visible = subPage != SubPage.NONE,
            enter = slideInHorizontally(animationSpec = tween(320, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(200)),
            exit = if (predictiveCommit) ExitTransition.None else
                slideOutHorizontally(animationSpec = tween(220)) { it } + fadeOut(tween(140)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = backProgress * size.width }
                    // 子页面必须保持不透明以遮住主页,自定义背景图叠在底色之上。
                    .background(MaterialTheme.colorScheme.background)
            ) {
            ThemeBackground()
            val title = when (renderedSubPage) { SubPage.APPS -> "应用白名单"; SubPage.PLUGINS -> "插件市场"; SubPage.PROXY -> "订阅兼容"; SubPage.THEME -> "主题设置"; SubPage.DNS -> "系统 DNS"; SubPage.RULES -> "自定义规则"; SubPage.ABOUT -> "关于"; SubPage.LIVE_ISLAND -> "灵动岛"; SubPage.AI -> "AI 引擎"; else -> "" }
            ManagerPageScaffold(title, { subPage = SubPage.NONE }) {
                when (renderedSubPage) { SubPage.APPS -> ApplicationAllowList(whitelist); SubPage.PLUGINS -> PluginsPage(pluginStates) { pluginRefresh++ }; SubPage.PROXY -> ProxySubscriptions(); SubPage.THEME -> ThemePage(); SubPage.DNS -> DnsPage(); SubPage.RULES -> CustomRulesPage(); SubPage.ABOUT -> AboutPage(if (extensionsEnabled) null else ::activateExtensions); SubPage.LIVE_ISLAND -> LiveIslandSettingsPage(); SubPage.AI -> AiPage(); else -> Unit }
            }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManagerPageScaffold(title: String, onBack: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val theme = LocalThemeSettings.current.value
    if (theme.style == UiStyle.MIUIX) {
        val blur = theme.blurBars && supportsBarBlur()
        val backdrop = rememberLayerBackdrop(theme.blurBars)
        Box(Modifier.fillMaxSize().background(pageContainerColor(MaterialTheme.colorScheme.background))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .layerBackdrop(backdrop)
            ) { content() }
            BlurSurface(backdrop, blur, Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) {
                        top.yukonga.miuix.kmp.basic.IconButton(onClick = onBack) { MiuixIcon(Icons.Rounded.ArrowBack, "返回") }
                        Spacer(Modifier.width(4.dp))
                    }
                    top.yukonga.miuix.kmp.basic.Text(title, fontSize = 20.sp, color = MiuixTheme.colorScheme.onSurface)
                }
            }
        }
        /*
        MiuixScaffold(
            topBar = {
                BlurSurface(backdrop, blur) {
                    Row(
                        Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onBack != null) {
                            top.yukonga.miuix.kmp.basic.IconButton(onClick = onBack) { MiuixIcon(Icons.Rounded.ArrowBack, "返回") }
                            Spacer(Modifier.width(4.dp))
                        }
                        top.yukonga.miuix.kmp.basic.Text(title, fontSize = 20.sp, color = MiuixTheme.colorScheme.onSurface)
                    }
                }
            },
            popupHost = { },
            contentWindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal),
            contentWindowInsets = WindowInsets(0),
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                BlurSurface(backdrop, blur) {
                    Row(
                        Modifier.fillMaxWidth().statusBarsPadding().height(44.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onBack != null) {
                            top.yukonga.miuix.kmp.basic.IconButton(onClick = onBack) { MiuixIcon(Icons.Rounded.ArrowBack, "返回") }
                            Spacer(Modifier.width(4.dp))
                        }
                        top.yukonga.miuix.kmp.basic.Text(title, fontSize = 20.sp, color = MiuixTheme.colorScheme.onSurface)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().layerBackdrop(backdrop)) { content() }
            }
        }
        */
    } else {
        Scaffold(
            topBar = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (theme.style == UiStyle.MATERIAL) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background)
                        .statusBarsPadding()
                        .height(if (onBack == null) 36.dp else 44.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "返回") }
                    Text(title, style = if (onBack == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = if (onBack == null) 8.dp else 4.dp))
                }
            },
            containerColor = pageContainerColor(if (theme.style == UiStyle.MATERIAL) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.background),
            contentWindowInsets = WindowInsets(0),
        ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { content() } }
    }
}

@Composable
private fun BlurSurface(
    backdrop: LayerBackdrop,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        if (enabled) modifier.textureBlur(
            backdrop = backdrop,
            shape = RoundedCornerShape(0.dp),
            blurRadius = 25f,
            tint = MaterialTheme.colorScheme.surface.copy(alpha = .82f)
        ) else modifier.background(MaterialTheme.colorScheme.surface)
    ) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManagerBottomBar(pages: List<MainPage>, page: MainPage, onPage: (MainPage) -> Unit, settings: ThemeSettings, backdrop: LayerBackdrop, touchingBar: MutableState<Boolean>) {
    when (settings.style) {
        UiStyle.DEFAULT -> NavigationBar {
            pages.forEach { item -> NavigationBarItem(
                selected = page == item, onClick = { onPage(item) },
                icon = { Icon(item.icon, item.label) }, label = { Text(item.label) }
            ) }
        }
        UiStyle.MATERIAL -> ShortNavigationBar {
            pages.forEach { item -> ShortNavigationBarItem(
                selected = page == item, onClick = { onPage(item) },
                icon = { Icon(item.icon, item.label) }, label = { Text(item.label) }
            ) }
        }
        UiStyle.MIUIX -> if (settings.floatingBar) {
            val base = MaterialTheme.colorScheme.background
            Box(Modifier.fillMaxWidth()) {
                // Fade only the gesture inset. The glass itself samples the pager.
                Box(Modifier.matchParentSize()
                    .padding(top = 76.dp).background(Brush.verticalGradient(listOf(Color.Transparent, base)))
                    .pointerInput(Unit) { detectTapGestures { } })
                JellyFloatingBottomBar(
                    selectedIndex = pages.indexOf(page).coerceAtLeast(0),
                    onPressChange = { touchingBar.value = it },
                    onSelected = { onPage(pages[it]) },
                    tabsCount = pages.size,
                    backdrop = backdrop,
                    blurEnabled = true,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                ) { index, selected ->
                    val item = pages[index]
                    JellyNavigationItem(item.icon, item.label, selected) { onPage(item) }
                }
            }
        } else {
            BlurSurface(backdrop, settings.blurBars && supportsBarBlur()) {
                top.yukonga.miuix.kmp.basic.NavigationBar(
                    color = if (settings.blurBars) Color.Transparent else MiuixTheme.colorScheme.surface
                ) {
                    pages.forEach { item ->
                        MiuixNavigationBarItem(
                            modifier = Modifier.weight(1f), selected = page == item,
                            onClick = { onPage(item) }, icon = item.icon, label = item.label
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewPage(active: Boolean, pluginReady: Boolean, openApps: () -> Unit) {
    val context = LocalContext.current
    val api = remember { ApiClient.getInstance() }
    val control = remember { ModuleControlClient() }
    val scope = rememberCoroutineScope()
    val statePrefs = remember { context.getSharedPreferences("manager_state", 0) }
    val theme = LocalThemeSettings.current.value
    var dashboard by remember { mutableStateOf(Dashboard(false, false, 0, 0, link = LinkState.CONNECTING)) }
    var message by remember { mutableStateOf("正在连接模块") }
    var busy by remember { mutableStateOf(false) }
    var customPauseDialog by remember { mutableStateOf(false) }
    var customPauseHours by rememberSaveable { mutableIntStateOf(0) }
    var customPauseMinutes by rememberSaveable { mutableIntStateOf(30) }
    var pauseUntil by remember { mutableLongStateOf(statePrefs.getLong("pause_until", 0L)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var refreshing by remember { mutableStateOf(false) }
    suspend fun refreshDashboard(): Boolean {
        if (refreshing) return true
        refreshing = true
        suspend fun fetch(): Result<Dashboard> = withContext(Dispatchers.IO) { runCatching {
            val statusResult = control.execute("status")
            if (statusResult.code != 0) throw IOException(statusResult.output.trim().ifBlank { "模块控制桥返回状态码 ${statusResult.code}" })
            val running = when (statusResult.output.trim()) {
                "running", "running (iptables fallback)" -> true
                "stopped" -> false
                else -> throw IOException("控制桥返回了未知的服务状态")
            }
            if (!running) {
                dashboard.copy(running = false, protection = false, link = LinkState.READY, statsFresh = false, hasProtection = false, pauseUntil = pauseUntil)
            } else {
                // 状态接口在部分 AGH 版本或服务刚重启时可能返回 404,逐一探测备用路径;
                // 单个接口失败时保留上一次成功数据,不再把整页误判为模块不可用。
                var status = api.tryGet("/control/status")
                if (status == null) status = api.tryGet("/control/status.json")
                var stats = api.tryGet("/control/stats")
                if (stats == null) stats = api.tryGet("/control/stats.json")
                status = status?.takeIf { it.has("protection_enabled") }
                stats = stats?.takeIf { it.has("num_dns_queries") && it.has("num_blocked_filtering") }
                if (status == null && stats == null) throw IOException("AdGuard Home API 暂不可用")
                Dashboard(
                    true,
                    status?.optBoolean("protection_enabled") ?: dashboard.protection,
                    stats?.optLong("num_dns_queries") ?: dashboard.total,
                    stats?.optLong("num_blocked_filtering") ?: dashboard.blocked,
                    status?.let { pauseDeadline(it, pauseUntil) } ?: pauseUntil,
                    hasStats = stats != null || dashboard.hasStats,
                    hasProtection = status != null, statsFresh = stats != null,
                )
            }
        } }
        val result = try {
            var result = fetch()
            if (result.exceptionOrNull()?.message == "AdGuard Home API 暂不可用") {
                // 端口可能已被修改，先从控制桥读 AdGuardHome.yaml 的实际端口再重试一次。
                syncApiPortFromBridge()
                result = fetch()
            }
            result
        } finally {
            refreshing = false
        }
        return result.fold(
            onSuccess = {
                dashboard = it
                pauseUntil = it.pauseUntil
                message = if (it.running) "管理端口 · " + api.getPort() else "服务已停止"
                true
            },
            onFailure = {
                dashboard = dashboard.copy(link = LinkState.UNAVAILABLE)
                message = friendlyError(it)
                false
            },
        )
    }
    fun reload() = scope.launch { refreshDashboard() }
    fun moduleAction(action: String) = scope.launch {
        if (busy) return@launch
        busy = true
        val actionName = when (action) { "start" -> "启动服务"; "restart" -> "重启服务"; else -> "停止服务" }
        message = "正在$actionName…"
        val result = withContext(Dispatchers.IO) { runCatching { control.execute(action) } }
        message = result.fold({ moduleResultMessage(actionName, it) }, ::friendlyError)
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        busy = false
        // 重启/启停后主动按 YAML 校准端口,避免服务切换期间缓存旧端口。
        syncApiPortFromBridge()
        reload()
    }
    fun setProtection(enabled: Boolean, durationMillis: Long = 0L) = scope.launch {
        if (!dashboard.canControl) return@launch
        val result = withContext(Dispatchers.IO) { runCatching { api.post("/control/protection", JSONObject().put("enabled", enabled).put("duration", durationMillis)) } }
        result.onSuccess {
            pauseUntil = when {
                enabled -> 0L
                durationMillis > 0L -> System.currentTimeMillis() + durationMillis
                else -> Long.MAX_VALUE
            }
            dashboard = dashboard.copy(protection = enabled, pauseUntil = pauseUntil)
            statePrefs.edit().putLong("pause_until", pauseUntil).apply()
        }.onFailure { message = friendlyError(it) }
        reload()
    }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        // 进入首页先按 YAML 校准端口，避免首屏先用默认端口空打一次。
        syncApiPortFromBridge()
        // 单一轮询源,与 reload() 共用 refreshDashboard(),避免两个循环同时请求互相覆盖。
        // 失败时指数退避,成功一次立即回到 1s。
        var failureStreak = 0
        while (true) {
            val ok = refreshDashboard()
            failureStreak = if (ok) 0 else (failureStreak + 1).coerceAtMost(5)
            val backoffMillis = when (failureStreak) {
                0 -> 1_000L
                1 -> 2_000L
                2 -> 5_000L
                3 -> 10_000L
                else -> 30_000L
            }
            delay(backoffMillis)
        }
    }
    LaunchedEffect(dashboard.protection, pauseUntil) {
        if (dashboard.protection) {
            pauseUntil = 0L
            statePrefs.edit().putLong("pause_until", 0L).apply()
            return@LaunchedEffect
        }
        while (pauseUntil in 1 until Long.MAX_VALUE) {
            now = System.currentTimeMillis()
            if (now >= pauseUntil) {
                val resumed = withContext(Dispatchers.IO) {
                    runCatching { api.post("/control/protection", JSONObject().put("enabled", true).put("duration", 0L)) }
                }
                if (resumed.isSuccess) {
                    pauseUntil = 0L
                    statePrefs.edit().putLong("pause_until", 0L).apply()
                    reload()
                    break
                }
                message = friendlyError(resumed.exceptionOrNull()!!)
                delay(5_000)
                continue
            }
            delay(1_000)
        }
    }
    val protectionStatus = when {
        dashboard.link != LinkState.READY -> "等待重新连接后确认保护状态"
        !dashboard.running -> "服务已停止"
        !dashboard.hasProtection -> "暂时无法获取保护状态"
        dashboard.protection -> "保护已开启"
        pauseUntil == Long.MAX_VALUE || pauseUntil == 0L -> "保护已暂停，直到手动恢复"
        else -> "保护已暂停，剩余 ${formatPauseRemaining((pauseUntil - now).coerceAtLeast(0L))}"
    }
    var proxyRunning by remember(pluginReady) { mutableStateOf<Boolean?>(null) }
    var proxyBusy by remember { mutableStateOf(false) }
    suspend fun refreshProxy() {
        proxyRunning = withContext(Dispatchers.IO) {
            runCatching {
                val lines = requireControlSuccess(control.execute("box-status")).output.lineSequence()
                when (lines.firstOrNull { it.startsWith("running=") }) {
                    "running=1" -> true
                    "running=0" -> false
                    else -> null
                }
            }.getOrNull()
        }
    }
    LaunchedEffect(active, pluginReady, proxyBusy) {
        if (active && pluginReady && !proxyBusy) {
            while (true) {
                refreshProxy()
                delay(15000)
            }
        }
    }
    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val miui = theme.style == UiStyle.MIUIX
            ServiceActions(if (pluginReady) "广告拦截" else "", dashboard.running.takeIf { dashboard.link == LinkState.READY },
                miui, busy) { moduleAction(it) }
            if (pluginReady) ServiceActions("代理", proxyRunning, miui, proxyBusy) { action ->
                if (!proxyBusy) scope.launch {
                    proxyBusy = true
                    try {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { requireControlSuccess(control.execute("box-$action")) }
                        }
                        result.onFailure { Toast.makeText(context, friendlyError(it), Toast.LENGTH_LONG).show() }
                        // Only acknowledge an actual completed controller command.
                        result.onSuccess { response ->
                            when (response.output.trim()) {
                                "running" -> proxyRunning = true
                                "stopped" -> proxyRunning = false
                            }
                        }
                    } finally { proxyBusy = false }
                }
            }
        }
    }
    if (theme.style == UiStyle.MIUIX) {
        MiuixOverviewContent(
            dashboard = dashboard,
            message = message,
            protectionStatus = protectionStatus,
            controls = controls,
            openApps = openApps,
            setProtection = { enabled, duration -> setProtection(enabled, duration) },
            openCustomPause = { customPauseDialog = true },
        )
    } else {
        PageList {
        item {
            ManagerCard(dashboard.title, message)
        }
        // AGH 的 /control/stats 在 statistics.interval=1d 下返回的是「最近 24 小时」
        // 的滚动小时桶（桶 23 = 当前小时），不是本地自然日。标题按实际语义写，
        // 避免跨零点不归零被当成计数错误。
        item { SectionLabel(dashboard.statsLabel) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("查询", if (dashboard.hasStats) dashboard.total.toString() else "—", Modifier.weight(1f))
                StatCard("已拦截", if (dashboard.hasStats) dashboard.blocked.toString() else "—", Modifier.weight(1f))
                StatCard("拦截率", if (dashboard.hasStats) "%.1f%%".format(dashboard.rate) else "—", Modifier.weight(1f))
            }
        }
        item { SectionLabel("服务控制") }
        item { Card(Modifier.fillMaxWidth()) { controls() } }
        item { SectionLabel("保护控制") }
        item {
            Card(onClick = openApps, modifier = Modifier.fillMaxWidth()) {
                ListItem(headlineContent = { Text("应用白名单") },
                    supportingContent = { Text("选择跳过 DNS 过滤的应用") },
                    leadingContent = { Icon(Icons.Rounded.Apps, null) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null) })
            }
        }
        item { ManagerCard("广告拦截", protectionStatus) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("过滤保护", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(
                    checked = dashboard.protection,
                    onCheckedChange = { enabled -> setProtection(enabled, 0L) },
                    enabled = dashboard.canControl,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PauseDurationButton("5 分钟", 300_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
                PauseDurationButton("30 分钟", 1_800_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PauseDurationButton("1 小时", 3_600_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
                PauseDurationButton("3 小时", 10_800_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PauseDurationButton("12 小时", 43_200_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
                PauseDurationButton("24 小时", 86_400_000L, dashboard.canControl, ::setProtection, Modifier.weight(1f))
            }
            OutlinedButton(
                onClick = { customPauseDialog = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = dashboard.canControl,
            ) { Icon(Icons.Rounded.Schedule, null); Spacer(Modifier.width(7.dp)); Text("自定义时间") }
        } }
        }
    }
    if (customPauseDialog) {
        CustomPauseSheet(
            initialHours = customPauseHours.coerceIn(0, 23),
            initialMinutes = customPauseMinutes.coerceIn(0, 59),
            onDismiss = { customPauseDialog = false },
            onConfirm = { duration, h, m ->
                customPauseHours = h
                customPauseMinutes = m
                setProtection(false, duration)
                customPauseDialog = false
            },
        )
    }
}

@Composable
private fun ServiceActions(label: String, running: Boolean?, miui: Boolean, working: Boolean,
                           action: (String) -> Unit) {
    if (label.isNotEmpty()) {
        val title = label + when {
            working -> " · 处理中…"
            running == true -> " · 运行中"
            running == false -> " · 已停止"
            else -> " · 状态未知"
        }
        if (miui) MiuixText(title, style = MiuixTheme.textStyles.body2) else Text(title)
    }
    val bounce = remember { androidx.compose.animation.core.Animatable(1f) }
    var previous by remember { mutableStateOf(running) }
    LaunchedEffect(running, working) {
        val changed = previous != null && previous != running
        previous = running
        if (changed) bounce.snapTo(0.84f)
        bounce.animateTo(if (working) 0.94f else 1f, spring(dampingRatio = 0.48f, stiffness = 480f))
    }
    Box(Modifier.fillMaxWidth().graphicsLayer {
        scaleX = bounce.value
        scaleY = 1f + (bounce.value - 1f) * 1.4f
    }) {
        val state = running
        if (state == null) {
            if (label.isEmpty()) Text("等待连接模块")
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val actions = if (state) listOf("restart" to "重启", "stop" to "停止") else listOf("start" to "启动")
            actions.forEach { (key, title) ->
                val icon = when (key) {
                    "start" -> Icons.Rounded.PlayArrow
                    "stop" -> Icons.Rounded.Stop
                    else -> Icons.Rounded.RestartAlt
                }
                val modifier = Modifier.weight(1f).height(46.dp)
                val enabled = !working
                if (miui) {
                    MiuixButton({ action(key) }, modifier, enabled = enabled,
                        colors = if (key == "stop") MiuixButtonDefaults.buttonColors(color = MiuixTheme.colorScheme.errorContainer,
                            contentColor = MiuixTheme.colorScheme.onErrorContainer) else MiuixButtonDefaults.buttonColors()) {
                        MiuixIcon(icon, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        MiuixText(title)
                    }
                } else OutlinedButton({ action(key) }, modifier, enabled = enabled) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(title)
                }
            }
        }
    }
}

@Composable
private fun MiuixOverviewContent(
    dashboard: Dashboard,
    message: String,
    protectionStatus: String,
    controls: @Composable () -> Unit,
    openApps: () -> Unit,
    setProtection: (Boolean, Long) -> Unit,
    openCustomPause: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(
            top = 60.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
            bottom = 96.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MiuixIcon(
                            if (dashboard.link != LinkState.READY) Icons.Rounded.SyncProblem else if (dashboard.running) Icons.Rounded.VerifiedUser else Icons.Rounded.PowerOff,
                            null,
                            Modifier.padding(end = 10.dp),
                            tint = if (dashboard.link == LinkState.READY && dashboard.running) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Column(Modifier.weight(1f)) {
                            MiuixText(dashboard.title, style = MiuixTheme.textStyles.title4)
                            MiuixText(message, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
                        }
                    }
                }
            }
        }
        item { SmallTitle(dashboard.statsLabel) }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(vertical = 18.dp)) {
                    MiuixOverviewMetric("查询", if (dashboard.hasStats) dashboard.total.toString() else "—", Modifier.weight(1f))
                    MiuixOverviewMetric("已拦截", if (dashboard.hasStats) dashboard.blocked.toString() else "—", Modifier.weight(1f))
                    MiuixOverviewMetric("拦截率", if (dashboard.hasStats) "%.1f%%".format(dashboard.rate) else "—", Modifier.weight(1f))
                }
            }
        }
        item { SmallTitle("服务控制") }
        item { MiuixCard(Modifier.fillMaxWidth()) { controls() } }
        item { SmallTitle("保护控制") }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                ArrowPreference(title = "应用白名单", summary = "选择跳过 DNS 过滤的应用",
                    startAction = { MiuixIcon(Icons.Rounded.Apps, null, Modifier.padding(end = 6.dp)) },
                    onClick = openApps)
            }
        }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "过滤保护",
                    summary = protectionStatus,
                    enabled = dashboard.canControl,
                    startAction = { MiuixIcon(Icons.Rounded.Shield, null, Modifier.padding(end = 6.dp)) },
                    checked = dashboard.protection,
                    onCheckedChange = { setProtection(it, 0L) },
                )
            }
        }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiuixTextButton("5 分钟", { setProtection(false, 300_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                        MiuixTextButton("30 分钟", { setProtection(false, 1_800_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiuixTextButton("1 小时", { setProtection(false, 3_600_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                        MiuixTextButton("3 小时", { setProtection(false, 10_800_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiuixTextButton("12 小时", { setProtection(false, 43_200_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                        MiuixTextButton("24 小时", { setProtection(false, 86_400_000L) }, Modifier.weight(1f), enabled = dashboard.canControl)
                    }
                    MiuixTextButton("自定义时间", onClick = openCustomPause, modifier = Modifier.fillMaxWidth(), enabled = dashboard.canControl, colors = MiuixButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
}

@Composable
private fun MiuixOverviewMetric(value: String, label: String, modifier: Modifier = Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    MiuixText(value, style = MiuixTheme.textStyles.title4)
    MiuixText(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
}

@Composable
private fun QueryLogPage(active: Boolean) {
    val context = LocalContext.current
    val api = remember { ApiClient.getInstance() }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<QueryEntry>()) }
    var userRules by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var ruleDialog by remember { mutableStateOf<QueryEntry?>(null) }
    var loading by remember { mutableStateOf(false) }
    var savingRule by remember { mutableStateOf(false) }

    fun readRules(): List<String> {
        val status = api.get("/control/filtering/status")
        if (status.get("user_rules") == JSONObject.NULL) return emptyList()
        val array = status.getJSONArray("user_rules")
        return List(array.length()) { array.getString(it) }
    }

    fun reload() = scope.launch {
        if (loading || savingRule) return@launch
        loading = true
        suspend fun fetch(): Result<Pair<List<QueryEntry>, Set<String>>> = withContext(Dispatchers.IO) {
            runCatching {
                val rows = api.get("/control/querylog?limit=100").optJSONArray("data") ?: JSONArray()
                val log = List(rows.length()) { rows.optJSONObject(it) }.mapNotNull { row ->
                    row?.let {
                        val question = it.optJSONObject("question")
                        QueryEntry(
                            domain = question?.optString("name").orEmpty(),
                            type = question?.optString("type").orEmpty(),
                            client = it.optString("client", "本机"),
                            reason = it.optString("reason")
                        )
                    }
                }
                log to readRules().mapTo(HashSet()) { it.trim().lowercase() }
            }
        }
        var result = fetch()
        if (result.isFailure) {
            syncApiPortFromBridge()
            result = fetch()
        }
        result.onSuccess { (log, rules) ->
            entries = log
            userRules = rules
            error = null
        }.onFailure { error = friendlyError(it) }
        loading = false
    }

    fun saveRule(rule: String, remove: Boolean, success: String) = scope.launch {
        if (savingRule || loading) return@launch
        savingRule = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val current = readRules()
                val updated = when {
                    remove -> current.filterNot { it.trim().equals(rule, ignoreCase = true) }
                    current.any { it.trim().equals(rule, ignoreCase = true) } -> current
                    else -> current + rule
                }
                if (updated != current) {
                    api.post("/control/filtering/set_rules", JSONObject().put("rules", JSONArray(updated)))
                }
                updated to flushDnsCaches(api)
            }
        }
        result.onSuccess { (saved, flushed) ->
            userRules = withContext(Dispatchers.Default) { saved.mapTo(HashSet()) { rule -> rule.trim().lowercase() } }
            error = null
            Toast.makeText(context, ruleSavedMessage(success, flushed), Toast.LENGTH_SHORT).show()
        }.onFailure { error = friendlyError(it) }
        savingRule = false
    }

    val busy = loading || savingRule
    val normalizedRules = userRules
    LaunchedEffect(active) { if (active) reload() }
    PageList(gap = 6.dp) {
        item { PageTitle("查询日志", "最近 100 条 DNS 请求及处理结果") }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirm = true }, enabled = !busy) { Icon(Icons.Rounded.DeleteSweep, null); Spacer(Modifier.width(8.dp)); Text("清空日志") }
            OutlinedButton(onClick = { reload() }, enabled = !busy) { Icon(Icons.Rounded.Refresh, null); Spacer(Modifier.width(8.dp)); Text("刷新") }
        } }
        error?.let { item { ErrorText(it) } }
        if (entries.isEmpty() && error == null && !loading) item { ManagerCard("暂无查询记录") }
        itemsIndexed(entries) { _, row ->
            val queryType = if (row.reverseLookup) "PTR · 反向 DNS 查询" else row.type
            val details = listOf(row.status, row.reason, queryType, row.client).filter(String::isNotEmpty)
            Card(colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(row.domain.ifBlank { "未知域名" }, style = MaterialTheme.typography.bodyMedium)
                        Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                            color = if (row.blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (row.canEditRule) {
                        val hasException = row.allowRule in normalizedRules
                        val canAllow = row.blocked || row.blockRule in normalizedRules
                        TextButton(contentPadding = PaddingValues(horizontal = 6.dp),
                            enabled = !busy,
                            onClick = {
                                when {
                                    hasException -> saveRule(row.allowRule, remove = true, "已撤销放行规则")
                                    canAllow -> saveRule(row.allowRule, remove = false, "已添加放行规则")
                                    else -> ruleDialog = row
                                }
                            },
                        ) {
                            Text(when {
                                hasException -> "撤销放行"
                                canAllow -> "一键放行"
                                else -> "拦截"
                            })
                        }
                    }
                }
            }
        }
    }
    if (confirm) ConfirmDialog("清空查询日志", "此操作会删除当前查询记录。", "确认清空", { confirm = false }) {
        confirm = false; scope.launch { withContext(Dispatchers.IO) { runCatching { api.post("/control/querylog_clear", JSONObject()) } }; reload() }
    }
    ruleDialog?.let { row ->
        ConfirmDialog("拦截此域名", "确认生成并添加以下拦截规则吗?\n\n${row.blockRule}", "确认拦截", { ruleDialog = null }) {
            ruleDialog = null
            saveRule(row.blockRule, remove = false, "拦截规则已添加")
        }
    }
}

private fun parseFilters(rows: JSONArray): List<FilterEntry> =
    List(rows.length()) { rows.optJSONObject(it) }.mapNotNull { row ->
        row?.let {
            FilterEntry(
                name = it.optString("name", "未命名订阅"),
                url = it.optString("url"),
                rules = it.optInt("rules_count", it.optInt("rules")),
                id = it.optLong("id"),
                enabled = it.optBoolean("enabled", true),
            )
        }
    }

@Composable
private fun FilterListTabs(selected: FilterList, onSelect: (FilterList) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val isMiuix = LocalThemeSettings.current.value.style == UiStyle.MIUIX
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(if (isMiuix) colors.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .padding(4.dp),
    ) {
        val tabWidth = maxWidth / FilterList.entries.size
        val indicatorOffset by animateDpAsState(
            tabWidth * selected.ordinal,
            tween(250, easing = FastOutSlowInEasing),
            label = "filter tab position",
        )
        Box(
            Modifier.offset(x = indicatorOffset).width(tabWidth).height(42.dp)
                .background(if (isMiuix) colors.primaryContainer else MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
        )
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            FilterList.entries.forEach { list ->
                val color by animateColorAsState(
                    if (isMiuix) {
                        if (list == selected) colors.onPrimaryContainer else colors.onSurface
                    } else {
                        if (list == selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    },
                    label = "filter tab text",
                )
                Box(
                    Modifier.weight(1f).height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(list == selected, role = Role.Tab, onClick = { onSelect(list) }),
                    contentAlignment = Alignment.Center,
                ) { Text(list.label, color = color, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

private data class DnsApp(val uid: Int, val pkg: String, val label: String, val system: Boolean) {
    val key get() = "$uid:$pkg"
}

@Suppress("DEPRECATION")
private fun dnsApps(context: android.content.Context, profiles: String): List<DnsApp> {
    val pm = context.packageManager
    val local = pm.getInstalledApplications(0).associateBy { it.packageName }
    val systemKeys = profiles.lineSequence().filter { it.startsWith("sys ") }.map { it.removePrefix("sys ") }.toSet()
    val identities = local.values.map { it.uid to it.packageName } + profiles.lineSequence().map { it.removePrefix("sys ") }.mapNotNull {
        val id = it.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
        id to it.substringAfter(':')
    }.toList()
    return identities.distinct().filter { it.first % 100000 in 10000..19999 }.map { (uid, pkg) ->
        val info = local[pkg]
        DnsApp(uid, pkg, info?.let { pm.getApplicationLabel(it).toString() } ?: pkg,
            "$uid:$pkg" in systemKeys || (info != null && (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0))
    }.sortedBy { it.label.lowercase() }
}

// Keep writes alive across page navigation. Only one resolver update can
// run at a time, but each UID shows the most recent choice immediately.
private class AppSelectionStore(private val context: android.content.Context) {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
    private val client = ModuleControlClient()
    var apps by mutableStateOf(emptyList<DnsApp>())
    var committed by mutableStateOf(emptySet<Int>())
    val pending = mutableStateMapOf<Int, Pair<DnsApp, Boolean>>()
    var hits by mutableStateOf(emptyMap<Int, Long>())
    var mode by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var saved by mutableLongStateOf(0L)
    private var writing = false

    private fun applyStatus(lines: List<String>) {
        mode = lines.firstOrNull().orEmpty()
        committed = lines.drop(1).filter { ':' in it }.mapNotNull { it.substringBefore(':').toIntOrNull() }.toSet()
        hits = appDnsHits(lines)
    }

    private suspend fun readStatus() = withContext(Dispatchers.IO) {
        requireControlSuccess(client.execute("apps-get")).output.trim().lines()
    }

    fun refresh() {
        if (loading || writing) return
        loading = true
        error = null
        scope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    dnsApps(context, requireControlSuccess(client.execute("apps-profiles")).output)
                }
                applyStatus(readStatus())
                apps = rows.sortedByDescending { it.uid in committed }
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                loading = false
                drain()
            }
        }
    }

    fun choose(app: DnsApp, on: Boolean) {
        saved = 0
        pending[app.uid] = app to on
        drain()
    }

    private fun drain() {
        if (writing || loading || pending.isEmpty()) return
        writing = true
        error = null
        scope.launch {
            try {
                delay(180)
                var wrote = false
                while (pending.isNotEmpty()) {
                    val (app, on) = pending.values.first()
                    try {
                        if ((app.uid in committed) != on) {
                            val rows = withContext(Dispatchers.IO) {
                                val result = client.execute(if (on) "apps-add" else "apps-remove", app.key)
                                requireControlSuccess(result).output.trim().lines()
                            }
                            applyStatus(rows)
                            check((app.uid in committed) == on) { "请刷新后核对应用状态" }
                            wrote = true
                        }
                    } catch (e: Exception) {
                        error = app.label + " · " + friendlyError(e)
                        runCatching { readStatus() }.onSuccess { applyStatus(it) }
                    } finally {
                        if (pending[app.uid]?.second == on) pending.remove(app.uid)
                    }
                }
                if (wrote && error == null) saved = android.os.SystemClock.elapsedRealtime()
            } finally { writing = false }
        }
    }
}

@Composable
private fun ApplicationAllowList(store: AppSelectionStore) {
    val context = LocalContext.current
    val apps = store.apps
    val selected = store.committed.toMutableSet().apply {
        store.pending.forEach { (uid, choice) -> if (choice.second) add(uid) else remove(uid) }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<DnsApp?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { store.refresh() }
    val groups = remember(apps) { apps.groupBy { it.uid } }
    val visible = remember(apps, selected, search, system) {
        val term = search.trim()
        apps.filter { (system || !it.system || it.uid in selected) &&
            (it.pkg.contains(term, true) || it.label.contains(term, true) || it.uid.toString() == term) }
    }
    val top = if (LocalThemeSettings.current.value.style == UiStyle.MIUIX)
        64.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 12.dp
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(search, system) { grid.scrollToItem(0) }
    val stamp = store.saved
    var showSaved by remember { mutableStateOf(false) }
    LaunchedEffect(stamp) {
        val remaining = stamp + 2000L - android.os.SystemClock.elapsedRealtime()
        showSaved = stamp != 0L && remaining > 0
        if (showSaved) { delay(remaining); showSaved = false }
    }
    Box(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = top)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索应用、包名或 UID") }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = RoundedCornerShape(20.dp),
                trailingIcon = { if (search.isNotEmpty()) IconButton({ search = "" }) { Icon(Icons.Rounded.Clear, "清空") } })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${selected.size} 组", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text("系统应用", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Switch(system, { system = it })
                IconButton({ store.refresh() }) { Icon(Icons.Rounded.Refresh, "刷新") }
            }
            Text(when (store.mode) {
                "direct" -> "仅应用直发的 DNS 可放行，系统代发可能仍被过滤。"
                "stale", "unknown" -> "分流状态尚未确认，请刷新核对。"
                "paused" -> "分流暂不可用，白名单已保留。"
                "stopped" -> "服务已停止，白名单将在启动后应用。"
                else -> "选中后跳过 DNS 过滤。共享 UID 会一起放行，请勿放行代发 DNS 的代理。"
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            store.error?.let { ErrorText(it) }
            if (visible.isEmpty() && !store.loading && store.error == null) SectionLabel("没有匹配的应用")
            LazyVerticalGrid(columns = GridCells.Adaptive(96.dp), state = grid, modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
                gridItems(visible, key = { it.key }) { app ->
                    val checked = app.uid in selected
                    val shade by animateColorAsState(if (checked) MaterialTheme.colorScheme.primaryContainer
                        else blockContainerColor(MaterialTheme.colorScheme.surfaceContainer), label = "selection")
                    val scale by animateFloatAsState(if (checked) 1f else 0.96f,
                        spring(dampingRatio = 0.45f, stiffness = 500f), label = "tile")
                    Column(Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(RoundedCornerShape(20.dp)).background(shade)
                        .toggleable(checked, role = Role.Checkbox) { on ->
                            if (on && groups[app.uid].orEmpty().size > 1) confirm = app else store.choose(app, on)
                        }.padding(horizontal = 5.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, app.key) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { context.packageManager.getApplicationIcon(app.pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                            }
                        }
                        if (image != null) androidx.compose.foundation.Image(image!!, null, Modifier.size(40.dp))
                        else Icon(Icons.Rounded.Apps, null, Modifier.size(40.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                        Text(if (app.uid >= 100000) "用户 ${app.uid / 100000} · ${app.uid}" else "UID ${app.uid}",
                            maxLines = 1, style = MaterialTheme.typography.labelSmall)
                        Row(Modifier.height(22.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (checked) {
                                Icon(Icons.Rounded.CheckCircle, "已选中", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                store.hits[app.uid]?.let { Text(" 放行 $it", style = MaterialTheme.typography.labelSmall, maxLines = 1) }
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(showSaved, modifier = Modifier.align(Alignment.TopCenter),
            enter = androidx.compose.animation.slideInVertically(spring(dampingRatio = 0.68f)) { -it },
            exit = androidx.compose.animation.slideOutVertically { -it }) {
            Surface(color = Color(0xFFCA303B), shape = RoundedCornerShape(16.dp), shadowElevation = 4.dp) {
                Box(Modifier.fillMaxWidth().padding(14.dp), contentAlignment = Alignment.Center) {
                    Text("过滤状态已被保存", color = Color.White, maxLines = 1)
                }
            }
        }
    }
    confirm?.let { app ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("一起放行共享 UID 的应用？") },
            text = { Text(groups[app.uid].orEmpty().joinToString("\n") { it.label }) },
            confirmButton = { TextButton(onClick = { confirm = null; store.choose(app, true) }) { Text("一起放行") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}

@Composable
private fun FiltersPage(active: Boolean) {
    val context = LocalContext.current
    val api = remember { ApiClient.getInstance() }
    val scope = rememberCoroutineScope()
    val snapshot = remember { context.getSharedPreferences(FILTER_SNAPSHOT_PREFS, 0) }
    var selected by rememberSaveable { mutableStateOf(FilterList.BLOCK) }
    var filters by remember {
        mutableStateOf(mapOf(FilterList.BLOCK to DEFAULT_FILTERS, FilterList.ALLOW to DEFAULT_ALLOW_FILTERS))
    }
    var cacheRead by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editList by remember { mutableStateOf<FilterList?>(null) }
    var editing by remember { mutableStateOf<FilterEntry?>(null) }
    var deleting by remember { mutableStateOf<Pair<FilterList, FilterEntry>?>(null) }
    var refreshing by remember { mutableStateOf<FilterList?>(null) }
    var name by remember { mutableStateOf(TextFieldValue("")) }
    var url by remember { mutableStateOf(TextFieldValue("")) }
    var editError by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        if (!cacheRead) {
            filters = withContext(Dispatchers.IO) {
                FilterList.entries.associateWith { list ->
                    val cached = snapshot.getString(list.key, null)
                    cached?.let { runCatching { parseFilters(JSONArray(it)) }.getOrNull() }
                        ?: if (list == FilterList.BLOCK) DEFAULT_FILTERS else DEFAULT_ALLOW_FILTERS
                }
            }
            cacheRead = true
        }
        suspend fun fetch() = withContext(Dispatchers.IO) {
            runCatching {
                val status = api.get("/control/filtering/status")
                val editor = snapshot.edit()
                FilterList.entries.associateWith { list ->
                    val rows = status.optJSONArray(list.key) ?: JSONArray()
                    editor.putString(list.key, rows.toString())
                    parseFilters(rows)
                }.also { editor.apply() }
            }
        }
        var result = fetch()
        if (result.isFailure) {
            syncApiPortFromBridge()
            result = fetch()
        }
        result.onSuccess {
            filters = it
            connected = true
        }.onFailure {
            connected = false
            error = friendlyError(it)
        }
    }

    fun reload() = scope.launch {
        if (busy) return@launch
        busy = true
        error = null
        load()
        busy = false
    }

    fun post(list: FilterList, path: String, body: JSONObject, success: String, seed: Boolean = false) = scope.launch {
        if (busy || !connected) return@launch
        busy = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                if (seed) {
                    val seeded = ModuleControlClient().execute("filter-seed")
                    if (seeded.code != 0 && !(seeded.code == 64 && seeded.output.contains("unsupported control action", true))) {
                        if (seeded.output.contains("filter-cache-failed")) error("内置离线规则缓存初始化失败，请检查模块文件和剩余空间")
                        requireControlSuccess(seeded)
                    }
                }
                api.post("/control/filtering/$path", body.put("whitelist", list.whitelist))
            }
        }
        result.onSuccess {
            Toast.makeText(context, success, Toast.LENGTH_SHORT).show()
            load()
        }.onFailure { error = friendlyError(it) }
        busy = false
    }

    fun edit(list: FilterList, filter: FilterEntry? = null) {
        editing = filter
        name = TextFieldValue(filter?.name.orEmpty())
        url = TextFieldValue(filter?.url.orEmpty())
        editError = null
        editList = list
    }

    fun setSubscription(list: FilterList, filter: FilterEntry, name: String, url: String, enabled: Boolean) {
        val data = JSONObject().put("name", name).put("url", url).put("enabled", enabled)
        post(list, "set_url", JSONObject().put("url", filter.url).put("data", data),
            "订阅已保存", seed = enabled && !filter.enabled && filter.id in setOf(1721861844L, 1721861846L, 1735560833L, 1735560834L, 1797552001L, 1797552002L))
    }

    if (active) LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload() }
    val currentList = selected
    val visibleFilters = filters.getValue(currentList)
    PageList {
        item { FilterListTabs(currentList) { selected = it } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { edit(currentList) }, enabled = connected && !busy) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text("添加订阅")
                }
                OutlinedButton(onClick = { refreshing = currentList }, enabled = connected && !busy) { Text("更新列表") }
                if (!connected && !busy) TextButton(onClick = { reload() }) { Text("重试") }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { ErrorText(it) } }
        if (visibleFilters.isEmpty() && !busy) item { ManagerCard("暂无${currentList.label}订阅") }
        items(visibleFilters, key = { "${currentList.key}:${it.url}" }) { filter ->
            Box(Modifier.animateItem()) {
                ManagerCard(filter.name, "${filter.rules} 条规则\n${filter.url}") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用", Modifier.weight(1f))
                        Switch(
                            checked = filter.enabled,
                            onCheckedChange = { setSubscription(currentList, filter, filter.name, filter.url, it) },
                            enabled = connected && !busy,
                        )
                        IconButton(onClick = { edit(currentList, filter) }, enabled = connected && !busy) {
                            Icon(Icons.Rounded.Edit, "编辑订阅")
                        }
                        IconButton(onClick = { deleting = currentList to filter }, enabled = connected && !busy) {
                            Icon(Icons.Rounded.Delete, "删除订阅")
                        }
                    }
                }
            }
        }
    }

    editList?.let { list ->
        val current = editing
        val title = if (current == null) "添加${list.label}订阅" else "编辑${list.label}订阅"
        val save = {
            val address = url.text.trim()
            if (address.isEmpty() || (address != current?.url && !validUrl(address))) {
                editError = "请输入有效的 HTTP 或 HTTPS 链接"
            } else {
                val label = name.text.trim().ifBlank { address }
                if (current == null) {
                    post(list, "add_url", JSONObject().put("name", label).put("url", address), "订阅已添加")
                } else {
                    setSubscription(list, current, label, address, current.enabled)
                }
                editList = null
            }
        }
        if (LocalThemeSettings.current.value.style == UiStyle.MIUIX) {
            WindowDialog(show = true, title = title, onDismissRequest = { editList = null }) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiuixTextField(name, { name = it }, Modifier.fillMaxWidth(), label = "名称", singleLine = true)
                    MiuixTextField(url, { url = it; editError = null }, Modifier.fillMaxWidth(), label = "HTTP(S) 链接", singleLine = true)
                    editError?.let { ErrorText(it) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        MiuixTextButton("取消", onClick = { editList = null })
                        MiuixTextButton("保存", onClick = save, colors = MiuixButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { editList = null },
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
                        OutlinedTextField(url, { url = it; editError = null }, label = { Text("HTTP(S) 链接") }, singleLine = true)
                        editError?.let { ErrorText(it) }
                    }
                },
                confirmButton = { TextButton(onClick = save) { Text("保存") } },
                dismissButton = { TextButton(onClick = { editList = null }) { Text("取消") } },
            )
        }
    }
    deleting?.let { (list, filter) ->
        ConfirmDialog("删除订阅", "从${list.label}删除“${filter.name}”？", "删除", { deleting = null }) {
            post(list, "remove_url", JSONObject().put("url", filter.url), "订阅已删除")
            deleting = null
        }
    }
    refreshing?.let { list ->
        ConfirmDialog("更新${list.label}", "立即重新检查此列表的订阅更新？", "更新", { refreshing = null }) {
            post(list, "refresh", JSONObject(), "${list.label}已检查更新")
            refreshing = null
        }
    }
}

private data class StorePlugin(
    val id: String, val name: String, val description: String,
    val icon: ImageVector,
    val statusAction: String, val installAction: String, val removeAction: String,
    val dataDescription: String,
)

// Entries bind to explicit, allowlisted bridge actions. No executable paths come from the network.
private val pluginCatalog = listOf(
    StorePlugin("tun", "Mihomo 代理", "订阅管理、节点测速、规则分流和 TUN 代理",
        Icons.Rounded.NearMe,
        "plugin-status", "plugin-install", "plugin-remove", "订阅、节点、规则、设置、缓存和专用日志"),
)

@Composable
private fun PluginsPage(states: Map<String, String>, refresh: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var managed by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<StorePlugin?>(null) }
    var localId by rememberSaveable { mutableStateOf("") }
    val busy = working != null
    var generation by remember { mutableIntStateOf(0) }
    var latest by remember { mutableStateOf<TunManifest?>(null) }
    var installed by remember { mutableStateOf("") }
    var moduleVersionCode by remember { mutableStateOf<Int?>(null) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    val cache = remember { java.io.File(context.filesDir, "tun-catalog.json") }
    LaunchedEffect(generation, states["tun"]) {
        installed = if (states["tun"] == "ready") withContext(Dispatchers.IO) {
            runCatching { requireControlSuccess(ModuleControlClient().execute("plugin-version")).output.trim() }.getOrDefault("")
        } else ""
        moduleVersionCode = withContext(Dispatchers.IO) {
            runCatching { requireControlSuccess(ModuleControlClient().execute("module-version")).output.trim().toIntOrNull() }.getOrNull()
        }
        val fetched = withContext(Dispatchers.IO) {
            runCatching { TunManifest.fetch().also { cache.writeText(it.raw) } }
        }
        latest = fetched.getOrNull() ?: withContext(Dispatchers.IO) {
            runCatching { TunManifest.parse(cache.readText(), Int.MAX_VALUE) }.getOrNull()
        }
        catalogError = if (fetched.isSuccess) null else if (latest != null) "网络不可用或清单无效，显示上次验证的版本" else "无法获取有效的插件清单，请刷新重试"
    }
    val managedStates = setOf("ready", "invalid", "residual")
    val entries = pluginCatalog.filter {
        (!managed || states[it.id] in managedStates) &&
            (query.isBlank() || "${it.name} ${it.description} ${it.id}".contains(query.trim(), ignoreCase = true))
    }
    fun change(entry: StorePlugin, remove: Boolean = false, uri: Uri? = null) {
        if (busy) return
        val isUpgrade = !remove && states[entry.id] == "ready"
        working = entry.id
        progress = 0
        var message = "操作失败"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val client = ModuleControlClient()
                    if (remove) {
                        requireControlSuccess(client.execute(entry.removeAction))
                    } else {
                        val manifest = if (uri == null) TunManifest.fetch().also { cache.writeText(it.raw) }
                            else latest ?: throw IOException("请先联网获取签名清单")
                        val currentModule = moduleVersionCode
                        if (currentModule != null && currentModule < manifest.minModuleVersionCode) {
                            throw IOException("需要主模块版本码 ≥ ${manifest.minModuleVersionCode}，请先更新主模块")
                        }
                        val proof = java.io.File(context.filesDir, "agh-tun.json")
                        val archive = java.io.File(context.filesDir, "agh-${entry.id}.zip")
                        val conn = if (uri != null) null else java.net.URL(
                            TunManifest.ROOT + manifest.file
                        ).openConnection() as javax.net.ssl.HttpsURLConnection
                        try {
                            conn?.apply {
                                connectTimeout = 15000
                                readTimeout = 30000
                                instanceFollowRedirects = false
                                if (responseCode != 200) throw IOException("GitHub 下载失败 (HTTP $responseCode)")
                            }
                            val input = if (uri != null) context.contentResolver.openInputStream(uri) else conn?.inputStream
                            (input ?: throw IOException("无法打开插件包")).use { source ->
                                archive.outputStream().use { out ->
                                    val buf = ByteArray(65536)
                                    var total = 0
                                    while (true) {
                                        val n = source.read(buf)
                                        if (n < 0) break
                                        total += n
                                        if (total > 48 * 1024 * 1024) throw IOException("插件包过大")
                                        out.write(buf, 0, n)
                                        val size = conn?.contentLength ?: -1
                                        if (size > 0) progress = (100L * total / size).toInt().coerceIn(0, 100)
                                    }
                                }
                            }
                            manifest.verify(archive)
                            proof.writeText(manifest.raw)
                            requireControlSuccess(client.execute(entry.installAction))
                        } finally {
                            conn?.disconnect()
                            archive.delete()
                            proof.delete()
                        }
                    }
                }
                generation++
                message = when {
                    remove -> "已移除插件及全部插件数据"
                    isUpgrade -> "${entry.name} 更新完成"
                    else -> "${entry.name} 安装完成"
                }
            } catch (e: IOException) {
                message = e.message ?: "操作失败"
            } catch (e: IllegalArgumentException) {
                message = e.message ?: "插件校验失败"
            } catch (e: JSONException) {
                message = "插件清单格式异常，请刷新重试"
            } catch (e: SecurityException) {
                message = "无法读取插件包，请重新选择"
            } finally {
                working = null
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val entry = pluginCatalog.find { it.id == localId }
        if (uri != null && entry != null) change(entry, uri = uri)
    }
    pending?.let { entry ->
        val action = if (states[entry.id] == "residual") "清理残留" else "卸载"
        ConfirmDialog("$action · ${entry.name}", "将自动停止正在运行的插件，并永久删除该插件的${entry.dataDescription}。此操作无法撤销。", action, { pending = null }) {
            pending = null
            change(entry, remove = true)
        }
    }
    PageList {
        item {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                placeholder = { Text("搜索插件或功能") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "清空") } })
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(selected = !managed, onClick = { managed = false }, label = { Text("全部") })
                FilterChip(selected = managed, onClick = { managed = true }, label = { Text("已安装") })
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { refresh(); generation++ }, enabled = !busy) { Icon(Icons.Rounded.Refresh, "刷新插件状态") }
            }
        }
        catalogError?.let { hint -> item { Text(hint, color = MaterialTheme.colorScheme.error) } }
        if (entries.isEmpty()) item { ManagerCard(if (query.isNotBlank()) "没有匹配的插件" else "暂无已安装插件") }
        items(entries, key = { it.id }) { entry ->
            val state = states[entry.id]
            val residual = state == "residual"
            val tint = MaterialTheme.colorScheme.primary
            val updateAvailable = state == "ready" && installed.isNotBlank() && latest?.newerThan(installed) == true
            val currentModule = moduleVersionCode
            val needsModuleUpgrade = latest != null && currentModule != null && currentModule < latest!!.minModuleVersionCode
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer))) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(52.dp).background(tint, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                            Icon(entry.icon, null, Modifier.size(29.dp), tint = MaterialTheme.colorScheme.onPrimary)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            Text(latest?.let { "云端 v" + it.version + " · %.1f MiB".format(it.size / 1048576.0) } ?: "GitHub 插件", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (state in managedStates) {
                            OutlinedButton(enabled = !busy, onClick = { pending = entry }) {
                                Text(if (residual) "清理残留" else "卸载", color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            Button(enabled = !busy && state == "missing" && !needsModuleUpgrade, onClick = { change(entry) }) { Text("安装") }
                        }
                    }
                    Text(entry.description, style = MaterialTheme.typography.bodyMedium)
                    if (needsModuleUpgrade) {
                        Text(
                            "云端 v${latest!!.version} 需要主模块版本码 ≥ ${latest!!.minModuleVersionCode}（当前 $currentModule），请先更新主模块",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (updateAvailable) {
                        Button(enabled = !busy && !needsModuleUpgrade, onClick = { change(entry) }) { Text("更新插件 · 保留订阅与设置") }
                    }
                    if (working == entry.id) {
                        if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Text(when (state) {
                        "ready" -> "已安装 " + installed + " · 卸载时将自动停止代理"
                        "residual" -> "已卸载 · 保留有旧版订阅或设置"
                        "invalid" -> "插件不完整，请卸载后重新安装"
                        "offline" -> "未连接到主模块，请检查后刷新"
                        "missing" -> "可供安装"
                        else -> "正在检测…"
                    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state == "missing" || residual || state == "ready") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (residual) TextButton(enabled = !busy && !needsModuleUpgrade, onClick = { change(entry) }) { Text("重新安装") }
                            if (state == "missing" || residual || updateAvailable) {
                                TextButton(enabled = !busy && !needsModuleUpgrade, onClick = {
                                    localId = entry.id
                                    picker.launch(arrayOf("*/*"))
                                }) { Text(if (updateAvailable) "本地更新" else "本地安装") }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Ceromis/AdGuard-Home-for-Android/tree/main/${entry.id}"))) }
                                    .onFailure { Toast.makeText(context, "请检查浏览器", Toast.LENGTH_SHORT).show() }
                            }) { Text("GitHub") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(openPlugins: () -> Unit, openProxy: () -> Unit, openTheme: () -> Unit, openDns: () -> Unit, openRules: () -> Unit, openAbout: () -> Unit, openLiveIsland: () -> Unit, openAi: (() -> Unit)?, pluginUpdateVersion: String? = null) {
    val context = LocalContext.current; val theme = LocalThemeSettings.current; val api = remember { ApiClient.getInstance() }; val control = remember { ModuleControlClient() }
    val scope = rememberCoroutineScope(); var message by remember { mutableStateOf<String?>(null) }; var taskFailed by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<ConfirmKind?>(null) }
    var portDialog by remember { mutableStateOf(false) }
    var portValue by remember { mutableStateOf(TextFieldValue("")) }
    var portError by remember { mutableStateOf<String?>(null) }
    fun openPortDialog() {
        portValue = TextFieldValue(api.getPort().toString())
        portError = null
        portDialog = true
    }
    fun task(progress: String, success: String, block: () -> Unit) = scope.launch {
        if (busy) return@launch
        busy = true; taskFailed = false; message = progress
        val result = withContext(Dispatchers.IO) { runCatching(block) }
        message = result.fold({ success }, { taskFailed = true; friendlyError(it) })
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        busy = false
        if (result.isSuccess) syncApiPortFromBridge()
    }
    if (theme.value.style == UiStyle.MIUIX) {
        MiuixSettingsContent(
            openPlugins = openPlugins,
            openProxy = openProxy,
            openTheme = openTheme,
            openDns = openDns,
            openRules = openRules,
            openAbout = openAbout,
            openLiveIsland = openLiveIsland,
            openAi = openAi,
            openCore = { context.startActivity(Intent(context, CoreConsoleActivity::class.java)) },
            predictiveBack = theme.value.predictiveBack,
            onPredictiveBack = {
                theme.value = theme.value.copy(predictiveBack = it)
                saveTheme(context, theme.value)
            },
            port = api.getPort(),
            openPort = { openPortDialog() },
            requestUpdateFilters = { if (!busy) confirmAction = ConfirmKind.UPDATE_FILTERS },
            requestClearCache = { if (!busy) confirmAction = ConfirmKind.CLEAR_CACHE },
            requestRestart = { if (!busy) confirmAction = ConfirmKind.RESTART },
            requestClearLogs = { if (!busy) confirmAction = ConfirmKind.CLEAR_LOGS },
            requestRecover = { if (!busy) confirmAction = ConfirmKind.RECOVER },
            message = message,
            busy = busy,
            pluginUpdateVersion = pluginUpdateVersion,
        )
    } else {
        PageList {
        if (openAi != null) item { EntryCard("AI 引擎", "抓取广告规则、排查故障并生成复现报告", openAi) }
        item { EntryCard("核心管理", "打开 AdGuard Home 自带的完整管理界面。") {
            context.startActivity(Intent(context, CoreConsoleActivity::class.java))
        } }
        item {
            EntryCard(
                title = "插件市场",
                text = if (pluginUpdateVersion != null) "发现新版本 v$pluginUpdateVersion，点击查看并更新。" else "浏览、安装和卸载插件。",
                badge = pluginUpdateVersion?.let { "有更新 v$it" },
                action = openPlugins,
            )
        }
        item { EntryCard("订阅兼容", "管理多个代理订阅链接，支持单条编辑和删除。", openProxy) }
        item { EntryCard("主题", "混合、Miuix 与 Material，支持暗色和自定义配色。", openTheme) }
        item { EntryCard("灵动岛", "ColorOS / 澎湃 OS 顶部胶囊，实时显示过滤状态。", openLiveIsland) }
        item { EntryCard("自定义规则", "逐条新建、编辑、排序和删除过滤规则。", openRules) }
        if (android.os.Build.VERSION.SDK_INT >= 34) item { SwitchCard("预测性返回手势", "Android 14 及以上启用系统预测性返回动画。", theme.value.predictiveBack) {
            theme.value = theme.value.copy(predictiveBack = it); saveTheme(context, theme.value)
        } }
        item { ManagerCard("管理端口", "当前 ${api.getPort()}。修改后自动重启 AdGuard Home 生效。") {
            TextButton(onClick = { openPortDialog() }, enabled = !busy) { Text("修改端口"); Icon(Icons.Rounded.ChevronRight, null) }
        } }
        item { ManagerCard("过滤与缓存", "更新过滤器或清除 AdGuard Home DNS 缓存。") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirmAction = ConfirmKind.UPDATE_FILTERS }, enabled = !busy) { Text("更新拦截列表") }
                OutlinedButton(onClick = { confirmAction = ConfirmKind.CLEAR_CACHE }, enabled = !busy) { Text("清除缓存") }
            }
        } }
        item { ManagerCard("模块日志", "日志集中保存在 /data/adb/agh/logs，并会自动限长。") {
            OutlinedButton(onClick = { confirmAction = ConfirmKind.CLEAR_LOGS }, enabled = !busy) {
                Icon(Icons.Rounded.CleaningServices, null); Spacer(Modifier.width(6.dp)); Text("清理日志")
            }
        } }
        item { EntryCard("Android 系统 DNS", "编辑上游 DNS，或停止模块并恢复系统解析器。", openDns) }
        item { EntryCard("关于", "应用信息、作者与 QQ 交流群。", openAbout) }
        item { ManagerCard("模块维护", "作者 Ceromis 主导开发 / Ling 共创\n配置目录 /data/adb/agh\n管理端口 127.0.0.1:${api.getPort()}") {
            OutlinedButton(onClick = { confirmAction = ConfirmKind.RESTART }, enabled = !busy) { Icon(Icons.Rounded.RestartAlt, null); Spacer(Modifier.width(6.dp)); Text("重启模块") }
            OutlinedButton(onClick = { confirmAction = ConfirmKind.RECOVER }, enabled = !busy) { Icon(Icons.Rounded.SettingsBackupRestore, null); Spacer(Modifier.width(6.dp)); Text("恢复系统网络") }
            Text("恢复原机情况，避免整机断网；该功能在出错紧急情况下使用。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } }
        message?.let { item { OperationMessage(it, taskFailed) } }
    }
    }
    confirmAction?.let { action ->
        val (title, text, confirm) = when (action) {
            ConfirmKind.UPDATE_FILTERS -> Triple("更新拦截列表", "确定立即检查拦截订阅的更新吗？", "确认更新")
            ConfirmKind.CLEAR_CACHE -> Triple("清除 DNS 缓存", "确定清空 AdGuard Home 的 DNS 查询缓存吗？", "确认清除")
            ConfirmKind.CLEAR_LOGS -> Triple("清理模块日志", "确定清空模块控制日志吗？此操作不可撤销。", "确认清理")
            ConfirmKind.RESTART -> Triple("重启模块", "确定重启 AdGuard Home 模块吗？DNS 过滤会短暂中断。", "确认重启")
            ConfirmKind.RECOVER -> Triple("恢复系统网络", "确定恢复系统网络设置吗？模块的 DNS 接管与 iptables 规则将被移除。", "确认恢复")
        }
        ConfirmDialog(title, text, confirm, { confirmAction = null }) {
            confirmAction = null
            when (action) {
                ConfirmKind.UPDATE_FILTERS -> task("正在更新拦截列表…", "拦截列表已检查更新") { api.post("/control/filtering/refresh", JSONObject().put("whitelist", false)) }
                ConfirmKind.CLEAR_CACHE -> task("正在清除 DNS 缓存…", "DNS 缓存已清除") { if (!flushDnsCaches(api)) throw IOException("部分 DNS 缓存未刷新") }
                ConfirmKind.CLEAR_LOGS -> task("正在清理日志…", "模块日志已清理") { val result = control.execute("logs-clean"); check(result.code == 0) { result.output } }
                ConfirmKind.RESTART -> task("正在重启模块…", "模块重启完成") { val result = control.execute("restart"); check(result.code == 0) { result.output } }
                ConfirmKind.RECOVER -> task("正在恢复系统网络…", "系统网络已恢复") { val result = control.execute("recover"); check(result.code == 0) { result.output } }
            }
        }
    }
    fun applyPort() {
        val newPort = portValue.text.toIntOrNull()
        if (newPort == null || newPort !in 1..65535) {
            portError = "请输入 1 到 65535 之间的端口号"
            return
        }
        if (newPort == 3001 || newPort == 5353) {
            portError = "端口 3001/5353 已被模块控制桥或 DNS 监听占用，请更换"
            return
        }
        portDialog = false
        scope.launch {
            if (busy) return@launch
            busy = true; taskFailed = false; message = "正在修改端口并重启模块…"
            val result = withContext(Dispatchers.IO) { runCatching {
                val out = control.execute("port-set", newPort.toString())
                check(out.code == 0) { out.output }
                // 以 AdGuardHome.yaml 实际写入的端口为准，避免用户输入值与管理端不一致。
                val actual = control.execute("port-get")
                check(actual.code == 0) { actual.output }
                parsePortOutput(actual.output) ?: error("读取新端口失败，请检查 AdGuardHome.yaml")
            } }
            result.fold(
                onSuccess = { port ->
                    ApiClient.setPort(port)
                    message = "管理端口已修改为 $port，模块已重启"
                },
                onFailure = { taskFailed = true; message = friendlyError(it) },
            )
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            busy = false
        }
    }
    if (portDialog) {
        if (theme.value.style == UiStyle.MIUIX) {
            WindowDialog(
                show = true,
                title = "修改管理端口",
                summary = "保存后会自动重启 AdGuard Home，使新端口立即生效。",
                onDismissRequest = { if (!busy) portDialog = false },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiuixTextField(
                        value = portValue,
                        onValueChange = { portValue = it.copy(text = it.text.filter(Char::isDigit).take(5)); portError = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = "端口 (1-65535)",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    portError?.let { ErrorText(it) }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        MiuixTextButton("取消", onClick = { portDialog = false }, enabled = !busy)
                        MiuixTextButton("应用并重启", onClick = { applyPort() }, enabled = !busy, colors = MiuixButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { if (!busy) portDialog = false },
                title = { Text("修改管理端口") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("保存后会自动重启 AdGuard Home，使新端口立即生效。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            value = portValue.text,
                            onValueChange = { portValue = portValue.copy(text = it.filter(Char::isDigit).take(5)); portError = null },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("端口 (1-65535)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        portError?.let { ErrorText(it) }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { applyPort() },
                        enabled = !busy,
                    ) { Text("应用并重启") }
                },
                dismissButton = { TextButton(onClick = { portDialog = false }, enabled = !busy) { Text("取消") } },
            )
        }
    }
}

@Composable
private fun MiuixSettingsContent(
    openPlugins: () -> Unit,
    openProxy: () -> Unit,
    openTheme: () -> Unit,
    openDns: () -> Unit,
    openRules: () -> Unit,
    openAbout: () -> Unit,
    openLiveIsland: () -> Unit,
    openAi: (() -> Unit)?,
    openCore: () -> Unit,
    predictiveBack: Boolean,
    onPredictiveBack: (Boolean) -> Unit,
    port: Int,
    openPort: () -> Unit,
    requestUpdateFilters: () -> Unit,
    requestClearCache: () -> Unit,
    requestRestart: () -> Unit,
    requestClearLogs: () -> Unit,
    requestRecover: () -> Unit,
    message: String?,
    busy: Boolean,
    pluginUpdateVersion: String? = null,
) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(
            top = 60.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
            bottom = 96.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                if (openAi != null) ArrowPreference(
                    title = "AI 引擎", summary = "规则抓取与故障排查",
                    startAction = { MiuixIcon(Icons.Rounded.AutoAwesome, null, Modifier.padding(end = 6.dp)) },
                    onClick = openAi,
                )
                ArrowPreference(
                    title = "核心管理", summary = "DNS 设置、重写、客户端与其他核心功能",
                    startAction = { MiuixIcon(Icons.Rounded.AdminPanelSettings, null, Modifier.padding(end = 6.dp)) },
                    onClick = openCore,
                )
                ArrowPreference(
                    title = "插件市场",
                    summary = if (pluginUpdateVersion != null) "发现新版本 v$pluginUpdateVersion，点击查看更新" else "浏览、安装和卸载插件",
                    startAction = { MiuixIcon(Icons.Rounded.Extension, null, Modifier.padding(end = 6.dp)) },
                    endActions = {
                        pluginUpdateVersion?.let { ver ->
                            MiuixText(
                                text = "有更新 v$ver",
                                color = MiuixTheme.colorScheme.primary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    },
                    onClick = openPlugins,
                )
                ArrowPreference(
                    title = "订阅兼容", summary = "管理多个代理订阅链接",
                    startAction = { MiuixIcon(Icons.Rounded.Link, null, Modifier.padding(end = 6.dp)) },
                    onClick = openProxy,
                )
                ArrowPreference(
                    title = "主题", summary = "Miuix 外观、暗色与液态玻璃底栏",
                    startAction = { MiuixIcon(Icons.Rounded.Palette, null, Modifier.padding(end = 6.dp)) },
                    onClick = openTheme,
                )
                ArrowPreference(
                    title = "灵动岛", summary = "ColorOS / 澎湃 OS 顶部胶囊，实时显示过滤状态",
                    startAction = { MiuixIcon(Icons.Rounded.CropFree, null, Modifier.padding(end = 6.dp)) },
                    onClick = openLiveIsland,
                )
                ArrowPreference(
                    title = "自定义规则", summary = "逐条编辑、排序和删除过滤规则",
                    startAction = { MiuixIcon(Icons.Rounded.Rule, null, Modifier.padding(end = 6.dp)) },
                    onClick = openRules,
                )
                ArrowPreference(
                    title = "修改端口", summary = "当前 $port，修改后自动重启模块",
                    startAction = { MiuixIcon(Icons.Rounded.Tune, null, Modifier.padding(end = 6.dp)) },
                    onClick = openPort,
                )
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) item {
            MiuixCard(Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "预测性返回手势", summary = "Android 14 及以上启用系统返回动画",
                    startAction = { MiuixIcon(Icons.Rounded.Swipe, null, Modifier.padding(end = 6.dp)) },
                    checked = predictiveBack, onCheckedChange = onPredictiveBack,
                )
            }
        }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "更新拦截列表", summary = "检查拦截订阅更新",
                    startAction = { MiuixIcon(Icons.Rounded.Sync, null, Modifier.padding(end = 6.dp)) }, onClick = requestUpdateFilters,
                )
                ArrowPreference(
                    title = "清除 DNS 缓存", summary = "清空 AdGuard Home 查询缓存",
                    startAction = { MiuixIcon(Icons.Rounded.DeleteSweep, null, Modifier.padding(end = 6.dp)) }, onClick = requestClearCache,
                )
            }
        }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "Android 系统 DNS", summary = "编辑上游 DNS 或恢复系统解析器",
                    startAction = { MiuixIcon(Icons.Rounded.Dns, null, Modifier.padding(end = 6.dp)) }, onClick = openDns,
                )
                ArrowPreference(
                    title = "关于", summary = "应用信息、作者与 QQ 交流群",
                    startAction = { MiuixIcon(Icons.Rounded.Info, null, Modifier.padding(end = 6.dp)) }, onClick = openAbout,
                )
            }
        }
        item {
            MiuixCard(Modifier.fillMaxWidth()) {
                ArrowPreference(
                    title = "重启模块", summary = "Ceromis 主导开发 / Ling 共创 · 管理端口 127.0.0.1:$port",
                    startAction = { MiuixIcon(Icons.Rounded.RestartAlt, null, Modifier.padding(end = 6.dp)) }, onClick = requestRestart,
                )
                ArrowPreference(
                    title = "恢复系统网络", summary = "恢复原机情况，避免整机断网；出错紧急情况下使用",
                    startAction = { MiuixIcon(Icons.Rounded.SettingsBackupRestore, null, Modifier.padding(end = 6.dp)) }, onClick = requestRecover,
                )
                ArrowPreference(
                    title = "清理模块日志", summary = "日志目录 /data/adb/agh/logs",
                    startAction = { MiuixIcon(Icons.Rounded.CleaningServices, null, Modifier.padding(end = 6.dp)) }, onClick = requestClearLogs,
                )
            }
        }
        message?.let { item { OperationMessage(it, it.startsWith("操作失败")) } }
    }
}

@Composable
private fun ThemePage() {
    val context = LocalContext.current; val state = LocalThemeSettings.current; val value = state.value
    val scope = rememberCoroutineScope()
    var accentText by remember(value.accent) { mutableStateOf("#%08X".format(value.accent.toInt())) }
    // 拖动滑块时只更新内存状态做实时预览,松手才落盘。saveTheme 内含反射,
    // 每帧调用会明显掉帧;落盘推迟到 onValueChangeFinished。
    fun setLive(next: ThemeSettings) { state.value = next }
    fun commit() { saveTheme(context, state.value) }
    fun update(next: ThemeSettings) { setLive(next); commit() }
    fun grant(uri: Uri) {
        // ACTION_OPEN_DOCUMENT 返回的 URI 可取持久读权限,避免异步复制/解码期间授权被回收。
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) { }
    }
    fun onMediaPicked(uri: Uri, video: Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                if (video) saveThemeVideo(context, uri) else saveThemeBackground(context, uri)
            }
            if (ok) {
                val current = state.value
                update(current.copy(
                    backgroundEnabled = true,
                    backgroundVideo = video,
                    backgroundRevision = current.backgroundRevision + 1,
                    backgroundScale = 1f,
                    backgroundOffsetX = 0f,
                    backgroundOffsetY = 0f,
                ))
            } else {
                Toast.makeText(
                    context,
                    if (video) "视频读取失败" else "背景图片读取失败",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        grant(uri)
        onMediaPicked(uri, false)
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        grant(uri)
        onMediaPicked(uri, true)
    }
    PageList {
        item { PageTitle("主题风格", "界面变更会立即应用") }
        item {
            ManagerCard(
                "自定义背景",
                "可选图片或 MP4 动态壁纸。百分比越高越不透明；缩放与位置用于选取画面显示区域（等比裁切，不拉伸变形）。视频在应用退到后台时自动暂停。",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { imagePicker.launch(arrayOf("image/*")) }) { Text("选择图片") }
                    Button(onClick = { videoPicker.launch(arrayOf("video/*")) }) { Text("选择视频") }
                }
                if (value.backgroundEnabled) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(onClick = { update(state.value.copy(backgroundEnabled = false)) }) { Text("清除背景") }
                        Text(
                            "当前：${if (value.backgroundVideo) "动态视频" else "静态图片"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text("背景透明度  ${value.backgroundAlpha}%", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = value.backgroundAlpha.toFloat(),
                    onValueChange = { setLive(state.value.copy(backgroundAlpha = it.roundToInt().coerceIn(0, 100))) },
                    onValueChangeFinished = { commit() },
                    valueRange = 0f..100f,
                    steps = 99,
                )
                Text("功能区块透明度  ${value.blockAlpha}%", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = value.blockAlpha.toFloat(),
                    onValueChange = { setLive(state.value.copy(blockAlpha = it.roundToInt().coerceIn(0, 100))) },
                    onValueChangeFinished = { commit() },
                    valueRange = 0f..100f,
                    steps = 99,
                )
                Text("画面缩放  ${(value.backgroundScale * 100).roundToInt()}%  (可缩小 / 放大)", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = value.backgroundScale,
                    onValueChange = { setLive(state.value.copy(backgroundScale = (it * 100).roundToInt() / 100f)) },
                    onValueChangeFinished = { commit() },
                    valueRange = 0.5f..3f,
                    steps = 24,
                )
                Text(
                    "默认等比铺满：横屏视频在竖屏上只裁左右；把画面缩放拉到 100% 以上，两个方向都能框选。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("水平位置  ${(value.backgroundOffsetX * 100).roundToInt()}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = value.backgroundOffsetX,
                    onValueChange = { setLive(state.value.copy(backgroundOffsetX = (it * 100).roundToInt() / 100f)) },
                    onValueChangeFinished = { commit() },
                    valueRange = -1f..1f,
                    steps = 19,
                )
                Text("垂直位置  ${(value.backgroundOffsetY * 100).roundToInt()}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = value.backgroundOffsetY,
                    onValueChange = { setLive(state.value.copy(backgroundOffsetY = (it * 100).roundToInt() / 100f)) },
                    onValueChangeFinished = { commit() },
                    valueRange = -1f..1f,
                    steps = 19,
                )
            }
        }
        item { ManagerCard("内置主题") { SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            UiStyle.entries.forEachIndexed { index, style -> SegmentedButton(
                selected = value.style == style, onClick = { update(value.copy(style = style)) },
                shape = SegmentedButtonDefaults.itemShape(index, UiStyle.entries.size),
                label = { Text(when (style) { UiStyle.DEFAULT -> "混合"; UiStyle.MIUIX -> "Miuix"; UiStyle.MATERIAL -> "Material" }) }
            ) }
        } } }
        item { SwitchCard("暗色模式", "使用完整暗色配色。", value.dark) { update(value.copy(dark = it)) } }
        if (android.os.Build.VERSION.SDK_INT >= 31) item { SwitchCard("Monet 动态颜色", "关闭时使用固定的默认强调色。", value.monet) { update(value.copy(monet = it)) } }
        item {
            ManagerCard("自定义强调色", "设置混合、Material 和 Miuix 的主题色。") {
                OutlinedTextField(
                    value = accentText,
                    onValueChange = { text ->
                        accentText = text
                        parseAccentColor(text)?.let { update(value.copy(accent = it)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("HEX 颜色，例如 #0067C0") },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0xFF0067C0.toInt(), 0xFF2E7D32.toInt(), 0xFF8E24AA.toInt(), 0xFFD84315.toInt(), 0xFF00838F.toInt()).forEach { color ->
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(Color(color)).clickable {
                                accentText = "#%08X".format(color.toInt())
                                update(value.copy(accent = color))
                            }
                        )
                    }
                }
            }
        }
        if (value.style == UiStyle.MIUIX) {
            item { SwitchCard("液态玻璃悬浮底栏", "按住并拖动水滴切换页面，关闭后使用普通底栏。", value.floatingBar) { update(value.copy(floatingBar = it)) } }
            if (supportsBarBlur()) item { SwitchCard("顶栏和底栏模糊", "实时模糊栏位下方的页面内容。", value.blurBars) { update(value.copy(blurBars = it)) } }
        }
    }
}

private fun parseAccentColor(text: String): Int? {
    val clean = text.trim().removePrefix("#")
    val value = when (clean.length) {
        6 -> "FF$clean"
        8 -> clean
        else -> return null
    }
    return value.toLongOrNull(16)?.toInt()
}

@Composable
private fun DnsPage() {
    val api = remember { ApiClient.getInstance() }; val control = remember { ModuleControlClient() }; val scope = rememberCoroutineScope()
    var upstream by remember { mutableStateOf("") }; var message by remember { mutableStateOf<String?>(null) }; var confirmRecover by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { runCatching { api.get("/control/dns_info").optJSONArray("upstream_dns")?.let { a -> List(a.length()) { a.optString(it) }.joinToString("\n") } ?: "" } }
        result.onSuccess { upstream = it }.onFailure { message = friendlyError(it) }
    }
    PageList {
        item { PageTitle("Android 系统 DNS", "配置 AdGuard Home 上游或恢复系统解析器") }
        item { ManagerCard("上游 DNS") { OutlinedTextField(upstream, { upstream = it }, Modifier.fillMaxWidth(), minLines = 3, label = { Text("每行一个上游地址") }); Button(onClick = {
            scope.launch { val values = upstream.lines().map(String::trim).filter(String::isNotBlank); val result = withContext(Dispatchers.IO) { runCatching { api.post("/control/dns_config", JSONObject().put("upstream_dns", JSONArray(values))) } }; message = result.fold({ "上游 DNS 已保存" }, ::friendlyError) }
        }) { Text("保存") } } }
        item { ManagerCard("恢复系统 DNS", "停止模块、撤销 DNS 接管，并验证域名解析恢复。") { OutlinedButton(onClick = { confirmRecover = true }) { Text("停止并恢复") } } }
        message?.let { item { Text(it, color = MaterialTheme.colorScheme.primary) } }
    }
    if (confirmRecover) ConfirmDialog("恢复系统 DNS", "这会停止 AdGuard Home 服务并撤销 DNS 接管。", "继续", { confirmRecover = false }) {
        confirmRecover = false; scope.launch { val result = withContext(Dispatchers.IO) { runCatching { control.execute("recover") } }; message = result.fold({ it.output.trim().ifBlank { "系统 DNS 已恢复" } }, ::friendlyError) }
    }
}

@Composable
private fun AboutPage(activate: (() -> Unit)?) {
    var logoTaps by remember { mutableIntStateOf(0) }
    val logoModifier = if (activate == null) Modifier else Modifier.clickable {
        if (++logoTaps == 10) activate()
    }
    val context = LocalContext.current
    val versionName = remember(context) {
        com.adguardhome.android.BuildConfig.VERSION_NAME.replace("(", " (")
    }
    val control = remember { ModuleControlClient() }
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    PageList {
        item {
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(modifier = logoModifier, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(
                        painterResource(R.drawable.ic_shield),
                        "AdGuard Home Logo",
                        Modifier.size(92.dp).padding(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Text("AdGuard Home", style = MaterialTheme.typography.headlineSmall)
                Text(versionName, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("团队成员", style = MaterialTheme.typography.titleMedium)
                Text("Ceromis · 主导开发", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Ling · 共创", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            ManagerCard("日志打包", "将当前模块日志导出为 ADGrizhi.zip，便于提交问题。") {
                Button(
                    onClick = {
                        if (exporting) return@Button
                        exporting = true
                        exportMessage = "正在打包日志…"
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching {
                                requireControlSuccess(control.execute("logs-export"))
                            } }
                            exportMessage = result.fold(
                                { "已保存到 内部存储/Download/ADGlogs/ADGrizhi.zip" },
                                ::friendlyError,
                            )
                            Toast.makeText(context, exportMessage, Toast.LENGTH_LONG).show()
                            exporting = false
                        }
                    },
                    enabled = !exporting,
                    modifier = Modifier.fillMaxWidth(),
                ) { Icon(Icons.Rounded.Archive, null); Spacer(Modifier.width(8.dp)); Text(if (exporting) "正在打包" else "打包全部日志") }
                exportMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        item {
            ManagerCard("联系与交流", "加入 QQ 交流群，获取使用交流与问题反馈。") {
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://qm.qq.com/q/vJDf21uGZM")))
                        }.onFailure { Toast.makeText(context, "未找到可打开链接的浏览器", Toast.LENGTH_SHORT).show() }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Icon(Icons.Rounded.Forum, null); Spacer(Modifier.width(8.dp)); Text("加入 QQ 交流群") }
            }
        }
    }
}

@Composable
private fun CustomRulesPage() {
    val context = LocalContext.current
    val api = remember { ApiClient.getInstance() }
    val scope = rememberCoroutineScope()
    val rules = remember { mutableStateListOf<EditableRule>() }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    var nextRuleId by remember { mutableLongStateOf(0L) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var lastQuickIndex by remember { mutableIntStateOf(-1) }

    var rulesReady by remember { mutableStateOf(false) }
    fun load() = scope.launch {
        rulesReady = false
        val result = withContext(Dispatchers.IO) { runCatching {
            fun fetch(): JSONArray {
                val status = api.get("/control/filtering/status")
                return if (status.has("user_rules") && status.isNull("user_rules")) JSONArray()
                else status.getJSONArray("user_rules")
            }
            val array = runCatching { fetch() }.getOrElse {
                syncApiPortFromBridge()
                fetch()
            }
            List(array.length()) { array.optString(it) }.filter(String::isNotBlank)
        } }
        result.onSuccess { values ->
            rulesReady = true
            if (rules.map(EditableRule::value) != values) {
                rules.clear()
                rules.addAll(values.map { EditableRule(nextRuleId++, it) })
            }
            error = null
        }
            .onFailure { error = friendlyError(it) }
    }

    fun save(next: List<EditableRule>, message: String, scrollTo: Int? = null, replaceUi: Boolean = true) = scope.launch {
        if (busy || !rulesReady) return@launch
        busy = true
        val result = withContext(Dispatchers.IO) { runCatching {
            api.post("/control/filtering/set_rules", JSONObject().put("rules", JSONArray(next.map(EditableRule::value))))
            flushDnsCaches(api)
        } }
        result.onSuccess { flushed ->
            if (replaceUi) { rules.clear(); rules.addAll(next) }
            error = null
            Toast.makeText(context, ruleSavedMessage(message, flushed), Toast.LENGTH_SHORT).show()
            if (scrollTo != null && rules.isNotEmpty()) listState.animateScrollToItem(scrollTo.coerceIn(rules.indices))
        }.onFailure { error = friendlyError(it); if (!replaceUi) load() }
        busy = false
    }

    LaunchedEffect(Unit) {
        load()
    }
    val theme = LocalThemeSettings.current.value
    val topInset = if (theme.style == UiStyle.MIUIX) 64.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 16.dp
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = topInset, end = 16.dp, bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { PageTitle("逐条规则", "共 ${rules.size} 条，长按左侧拖动柄调整顺序") }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { editing = -1; value = "" },
                        modifier = Modifier.weight(1f),
                        enabled = !busy && rulesReady,
                    ) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("新建规则") }
                }
            }
            error?.let { item { ErrorText(it) } }
            if (rulesReady && rules.isEmpty() && error == null) item { ManagerCard("暂无自定义规则", "内置拦截和放行由「过滤」中的 Ceromis 订阅管理。这里仅保存你添加的规则。") }
            itemsIndexed(rules, key = { _, rule -> rule.id }) { index, rule ->
                Card(
                    modifier = Modifier
                        .zIndex(if (draggingId == rule.id) 2f else 0f)
                        .graphicsLayer {
                            if (draggingId == rule.id) {
                                translationY = dragDistance
                                scaleX = 1.04f
                                scaleY = 1.04f
                                shadowElevation = 18.dp.toPx()
                            }
                        },
                    colors = CardDefaults.cardColors(containerColor = blockContainerColor(if (draggingId == rule.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)),
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(72.dp).padding(start = 14.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.DragHandle,
                            "长按拖动排序",
                            Modifier
                                .size(40.dp)
                                .padding(8.dp)
                                .pointerInput(rule.id, busy) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { draggingId = rule.id; dragDistance = 0f },
                                        onDragCancel = { draggingId = null; dragDistance = 0f },
                                        onDragEnd = {
                                            if (draggingId != null) save(rules.toList(), "规则顺序已保存", replaceUi = false)
                                            draggingId = null; dragDistance = 0f
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            dragDistance += amount.y
                                            val threshold = with(density) { 80.dp.toPx() }
                                            var current = rules.indexOfFirst { it.id == rule.id }
                                            while (current >= 0 && kotlin.math.abs(dragDistance) >= threshold) {
                                                val direction = if (dragDistance > 0f) 1 else -1
                                                val target = (current + direction).coerceIn(rules.indices)
                                                if (target == current) break
                                                val moved = rules.removeAt(current)
                                                rules.add(target, moved)
                                                dragDistance -= direction * threshold
                                                current = target
                                            }
                                            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == rule.id }
                                            if (visible != null) {
                                                val edge = with(density) { 96.dp.toPx() }
                                                val delta = when {
                                                    visible.offset < listState.layoutInfo.viewportStartOffset + edge -> -24f
                                                    visible.offset + visible.size > listState.layoutInfo.viewportEndOffset - edge -> 24f
                                                    else -> 0f
                                                }
                                                if (delta != 0f) scope.launch { listState.scrollBy(delta) }
                                            }
                                        },
                                    )
                                },
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            rule.value,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { editing = index; value = rule.value }, enabled = !busy) { Icon(Icons.Rounded.Edit, "编辑") }
                        IconButton(onClick = { deleting = index }, enabled = !busy) { Icon(Icons.Rounded.Delete, "删除") }
                    }
                }
            }
        }
        if (rules.size > 1) {
            val firstRuleIndex = (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: 2).minus(2).coerceAtLeast(0)
            val fraction = firstRuleIndex.toFloat() / rules.lastIndex.coerceAtLeast(1)
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 5.dp)
                    .width(18.dp)
                    .fillMaxHeight(.64f)
                    .pointerInput(rules.size) {
                        fun quickMove(y: Float) {
                            val index = (rules.lastIndex * (y / size.height).coerceIn(0f, 1f)).toInt()
                            if (index != lastQuickIndex) {
                                lastQuickIndex = index
                                scope.launch { listState.scrollToItem(index + 2) }
                            }
                        }
                        detectTapGestures { quickMove(it.y) }
                    }
                    .pointerInput(rules.size) {
                        detectVerticalDragGestures(
                            onDragStart = { y ->
                                val index = (rules.lastIndex * (y.y / size.height).coerceIn(0f, 1f)).toInt()
                                lastQuickIndex = index
                                scope.launch { listState.scrollToItem(index + 2) }
                            },
                            onVerticalDrag = { change, _ ->
                                change.consume()
                                val index = (rules.lastIndex * (change.position.y / size.height).coerceIn(0f, 1f)).toInt()
                                if (index != lastQuickIndex) {
                                    lastQuickIndex = index
                                    scope.launch { listState.scrollToItem(index + 2) }
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(Modifier.fillMaxHeight().width(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest))
                Box(
                    Modifier
                        .fillMaxHeight(fraction.coerceIn(0f, 1f))
                        .padding(top = 1.dp)
                        .size(width = 8.dp, height = 36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
    editing?.let { index ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (index < 0) "新建规则" else "编辑规则") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value,
                    { value = if (index < 0) it.replace("\r", "") else it.replace("\n", "").replace("\r", "") },
                    Modifier.fillMaxWidth(),
                    label = { Text(if (index < 0) "每行一条过滤规则" else "单条过滤规则") },
                    singleLine = index >= 0,
                    minLines = if (index < 0) 5 else 1,
                )
                Text("例如：||example.com^", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(onClick = {
                val savedRules = value.lines().map(String::trim).filter(String::isNotBlank)
                if (savedRules.isEmpty()) { error = "规则不能为空"; return@TextButton }
                val next = rules.toMutableList()
                if (index < 0) savedRules.distinct().filterNot { saved -> next.any { it.value == saved } }.forEach { next.add(EditableRule(nextRuleId++, it)) }
                else next[index] = next[index].copy(value = savedRules.first())
                save(next, if (index < 0) "已新建 ${savedRules.size} 条规则" else "规则已更新", if (index < 0) next.lastIndex else index)
                editing = null
            }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }
    deleting?.let { index ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("确定删除本条规则吗？") },
            text = { Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(6.dp)) {
                Text(rules[index].value, Modifier.fillMaxWidth().padding(14.dp))
            } },
            confirmButton = { TextButton(onClick = {
            save(rules.filterIndexed { i, _ -> i != index }, "规则已删除")
            deleting = null
            }) { Text("确认删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ProxySubscriptions() {
    val context = LocalContext.current; val control = remember { ModuleControlClient() }; val scope = rememberCoroutineScope(); val links = remember { mutableStateListOf<String>() }
    val notePrefs = remember { context.getSharedPreferences("proxy_subscription_notes", 0) }
    var noteRevision by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Int?>(null) }; var value by remember { mutableStateOf("") }; var note by remember { mutableStateOf("") }; var deleting by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }; var status by remember { mutableStateOf("正在读取兼容状态") }
    fun persist(next: List<String>, added: Boolean = false, oldUrl: String? = null, savedUrl: String? = null, savedNote: String? = null, removedUrl: String? = null) = scope.launch {
        val subscriptionsChanged = next != links.toList()
        status = when {
            !subscriptionsChanged -> "正在保存备注"
            next.isEmpty() -> "正在关闭代理兼容"
            else -> "正在保存订阅兼容"
        }
        val result = withContext(Dispatchers.IO) { runCatching {
            if (!subscriptionsChanged) {
                null
            } else if (next.isEmpty()) {
                requireControlSuccess(control.execute("proxy-subscription-delete"))
            } else {
                val encoded = Base64.encodeToString(next.joinToString("\n").toByteArray(), Base64.NO_WRAP)
                val applied = control.execute("proxy-subscription-apply", encoded)
                if (applied.code == 64 && applied.output.contains("unsupported control action", true)) {
                    requireControlSuccess(control.execute("proxy-subscription-set", encoded))
                    requireControlSuccess(control.execute("proxy-enable"))
                } else {
                    requireControlSuccess(applied)
                }
            }
        } }
        result.onSuccess {
            notePrefs.edit().apply {
                if (oldUrl != null && oldUrl != savedUrl) remove(oldUrl)
                if (removedUrl != null) remove(removedUrl)
                if (savedUrl != null) {
                    if (savedNote.isNullOrBlank()) remove(savedUrl) else putString(savedUrl, savedNote.trim())
                }
            }.apply()
            noteRevision++
            links.clear(); links.addAll(next); error = null
            status = when {
                !subscriptionsChanged -> "备注已保存"
                next.isEmpty() -> "代理兼容已关闭"
                it?.output?.trim()?.startsWith("active") == true -> "检测到代理运行，兼容已生效"
                else -> "订阅已保存，代理运行时自动启用兼容"
            }
            if (added) Toast.makeText(context, "订阅链接已添加，代理运行时自动生效", Toast.LENGTH_SHORT).show()
        }.onFailure { error = friendlyError(it); status = "代理兼容应用失败" }
    }
    LaunchedEffect(Unit) {
        val subscriptions = withContext(Dispatchers.IO) { runCatching {
            val result = control.execute("proxy-subscription")
            // Older module builds returned code 1 for a valid empty subscription list.
            if (result.code != 0 && !(result.code == 1 && result.output.isBlank())) requireControlSuccess(result)
            result.output
        } }
        subscriptions.onSuccess {
            links.clear()
            links.addAll(it.lines().map(String::trim).filter(::validUrl))
        }.onFailure { error = friendlyError(it) }
        val compat = withContext(Dispatchers.IO) { runCatching { requireControlSuccess(control.execute("proxy-status")) } }
        compat.onSuccess { status = it.output.trim().ifBlank { "代理兼容状态未知" } }
            .onFailure { status = "代理兼容状态暂不可用，仍可添加订阅" }
    }
    PageList {
        item { PageTitle("代理订阅链接", "保存后会立即启用兼容并同步到代理配置") }
        item { ManagerCard("兼容状态", status) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = RoundedCornerShape(6.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("使用前请关闭系统代理", style = MaterialTheme.typography.titleSmall)
                    Text("请关闭代理软件的“系统代理”功能。TUN 和透明代理可独立运行。若代理代发 DNS，应用白名单可能无法识别原应用。")
                    Text("Clash Meta：首页 → 设置 → 网络 → 系统代理")
                    Text("FlClash：下方工具 → 进阶配置 → 网络 → 系统代理")
                }
            }
        } }
        item { Button(onClick = { editing = -1; value = ""; note = "" }, Modifier.fillMaxWidth()) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("新增订阅链接") } }
        error?.let { item { ErrorText(it) } }
        if (links.isEmpty()) item { ManagerCard("暂无订阅链接", "点击上方按钮添加第一条订阅。") }
        itemsIndexed(links) { index, url -> ManagerCard(notePrefs.getString(url, "").orEmpty().also { noteRevision }.ifBlank { "订阅 ${index + 1}" }, url) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            IconButton(onClick = { editing = index; value = url; note = notePrefs.getString(url, "").orEmpty() }) { Icon(Icons.Rounded.Edit, "编辑") }
            IconButton(onClick = { deleting = index }) { Icon(Icons.Rounded.Delete, "删除") }
        } } }
    }
    editing?.let { index -> AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (index < 0) "新增订阅链接" else "编辑订阅链接") }, text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(note, { note = it.take(40) }, label = { Text("备注（选填）") }, singleLine = true)
        OutlinedTextField(value, { value = it }, label = { Text("HTTP(S) 链接") }, singleLine = true)
    } }, confirmButton = { TextButton(onClick = {
        if (validUrl(value)) { val next = links.toMutableList(); val old = if (index >= 0) next[index] else null; val saved = value.trim(); if (index < 0) next.add(saved) else next[index] = saved; persist(next.distinct(), added = index < 0, oldUrl = old, savedUrl = saved, savedNote = note); editing = null } else error = "请输入有效的 HTTP 或 HTTPS 订阅链接"
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } }) }
    deleting?.let { index -> ConfirmDialog("删除订阅链接", "确定删除这条订阅链接吗？此操作无法撤销。", "确认删除", { deleting = null }) {
        persist(links.filterIndexed { i, _ -> i != index }, removedUrl = links[index]); deleting = null
    } }
}

@Composable
private fun PageList(gap: androidx.compose.ui.unit.Dp = 12.dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val navigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val theme = LocalThemeSettings.current.value
    val topInset = if (theme.style == UiStyle.MIUIX) {
        64.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    } else 16.dp
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topInset, end = 16.dp, bottom = 112.dp + navigationBottom),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}
@Composable private fun PageTitle(title: String, subtitle: String) = Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { Text(title, style = MaterialTheme.typography.headlineSmall); Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant) }
@Composable private fun SectionLabel(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
@Composable private fun EndpointMetric(value: String, label: String) = Column(Modifier.padding(end = 8.dp)) { Text(value, style = MaterialTheme.typography.labelLarge); Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
@Composable
private fun PauseDurationButton(
    label: String,
    duration: Long,
    enabled: Boolean,
    setProtection: (Boolean, Long) -> Unit,
    modifier: Modifier = Modifier,
) = OutlinedButton({ setProtection(false, duration) }, modifier, enabled = enabled) { Text(label) }

private fun formatPauseRemaining(duration: Long): String {
    val totalSeconds = ((duration + 999L) / 1_000L).coerceAtLeast(1L)
    val hours = totalSeconds / 3_600L
    val minutes = totalSeconds % 3_600L / 60L
    val seconds = totalSeconds % 60L
    return "${hours} 时 ${minutes} 分 ${seconds} 秒"
}
/**
 * 所有 Miuix 功能区块统一走这里:只改卡片背景色的 alpha,文字与图标的内容色不变,
 * 因此调低透明度时文字仍然清晰。默认 100% 时与原生 Miuix 卡片完全一致。
 */
@Composable
private fun MiuixCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val alpha = LocalThemeSettings.current.value.blockAlpha.coerceIn(0, 100) / 100f
    val base = MiuixCardDefaults.defaultColors()
    val colors = if (alpha >= 1f) base else MiuixCardDefaults.defaultColors(
        color = base.color.copy(alpha = base.color.alpha * alpha),
        contentColor = base.contentColor,
    )
    MiuixCardBase(modifier = modifier, colors = colors, content = content)
}

@Composable private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) = Card(modifier, colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surface))) { Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) { Text(value, style = MaterialTheme.typography.titleLarge); Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) } }
@Composable private fun ManagerCard(title: String, text: String = "", content: (@Composable () -> Unit)? = null) = Card(colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer))) { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); if (text.isNotEmpty()) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant); content?.invoke() } }
@Composable private fun EntryCard(title: String, text: String, action: () -> Unit) =
    EntryCard(title, text, null, action)

@Composable private fun EntryCard(title: String, text: String, badge: String?, action: () -> Unit) =
    Card(colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (badge != null) {
                    Text(
                        badge,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            if (text.isNotEmpty()) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = action) { Text("打开"); Icon(Icons.Rounded.ChevronRight, null) }
        }
    }
@Composable private fun SwitchCard(title: String, text: String, checked: Boolean, enabled: Boolean = true, onChecked: (Boolean) -> Unit) = ManagerCard(title) { Row(verticalAlignment = Alignment.CenterVertically) { Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant); Switch(checked, onChecked, enabled = enabled) } }
@Composable private fun ErrorText(text: String) = Text(text, color = MaterialTheme.colorScheme.error)
@Composable private fun OperationMessage(text: String, failed: Boolean) = Surface(
    color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    shape = RoundedCornerShape(6.dp),
) { Text(text, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), color = if (failed) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface) }
@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, dismiss: () -> Unit, action: () -> Unit) {
    if (LocalThemeSettings.current.value.style == UiStyle.MIUIX) {
        WindowDialog(
            show = true,
            title = title,
            summary = text,
            onDismissRequest = dismiss,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                MiuixTextButton("取消", onClick = dismiss)
                MiuixTextButton(confirm, onClick = action, colors = MiuixButtonDefaults.textButtonColorsPrimary())
            }
        }
    } else {
        AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) }, confirmButton = { TextButton(onClick = action) { Text(confirm) } }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
    }
}
private fun validUrl(value: String) = value.trim().let { it.startsWith("http://") || it.startsWith("https://") }
private fun moduleResultMessage(actionName: String, result: ModuleControlClient.Result): String {
    if (result.code == 0) return "${actionName}完成"
    val output = result.output.trim()
    return when {
        output.isEmpty() -> "${actionName}失败（状态码 ${result.code}）"
        output == "failed" -> "${actionName}失败：进程未能启动，请导出模块日志排查"
        output.startsWith("failed:") -> "${actionName}失败：${output.removePrefix("failed:").trim()}"
        output == "restore-failed" -> "恢复系统 DNS 失败，已保持模块运行以避免断网"
        else -> "${actionName}失败：$output"
    }
}

private fun friendlyError(error: Throwable): String = when {
    error.message.isNullOrBlank() -> "操作失败：${error.javaClass.simpleName}"
    error.message!!.contains("Connection refused", true) -> "无法连接模块，请确认模块已启用且控制桥正在运行"
    else -> when (val message = error.message!!.trim()) {
        "invalid-url" -> "订阅链接无效，仅支持 http/https 链接"
        "sync-failed" -> "订阅已保存，但代理配置应用失败，稍后会自动重试"
        "control bridge rejected unsafe argument" -> "模块控制桥拒绝了订阅参数，请更新模块后重试"
        else -> "操作失败：$message"
    }
}






