package com.adguardhome.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Base64
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.adguardhome.android.ClashApiClient
import com.adguardhome.android.ModuleControlClient
import com.adguardhome.android.ProxyConnectionItem
import com.adguardhome.android.ProxyConnectionsSnapshot
import com.adguardhome.android.ProxyGroupInfo
import com.adguardhome.android.ProxyNodeInfo
import com.adguardhome.android.ProxyProviderInfo
import com.adguardhome.android.ProxyRuleInfo
import com.adguardhome.android.ProxyRuleProviderInfo
import com.adguardhome.android.ProxyRuntimeSnapshot
import com.adguardhome.android.ProxyTrafficSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton as MiuixTextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private enum class ProxySection(val label: String) {
    OVERVIEW("概览"),
    PROXIES("节点"),
    CONNECTIONS("连接"),
    RULES("规则"),
    SETTINGS("设置"),
}

private enum class RulesSubTab(val label: String) {
    SUBS("订阅管理"),
    RULES("分流规则"),
    PROVIDERS("规则集"),
    CUSTOM("自定义规则"),
}

private enum class SettingsSubTab(val label: String) {
    CORE("核心设置"),
    APPS("分应用代理"),
    DIAG("日志与自检"),
}

private enum class ConnSort(val label: String) {
    RECENT("最新"),
    DOWN("下载↓"),
    UP("上传↑"),
}

private data class BoxStatus(
    val running: Boolean = false,
    val pid: Int = 0,
    val uptime: String = "",
    val memKb: Long = 0L,
    val method: String = "TPROXY",
    val effectiveMethod: String = "TPROXY",
    val proxyMode: String = "blacklist",
    val ipv6: Boolean = true,
    val apProxy: Boolean = true,
    val autoStart: Boolean = false,
    val allowLan: Boolean = false,
    val mixedPort: Int = 0,
    val dnsPort: Int = 1053,
    val userAgent: String = "ClashMetaForAndroid/2.11.2.Meta",
    val dnsSynergy: String = "inactive",
    val externalCompat: String = "disabled",
    val subCount: Int = 0,
    val appCount: Int = 0,
    val rulesOk: Boolean = false,
    val coreVersion: String = "v1.19.35",
)

private data class BoxSubItem(
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val prefix: String = "",
)

private data class ProxyAppItem(
    val uid: Int,
    val userId: Int,
    val pkg: String,
    val label: String,
    val system: Boolean,
) {
    val key: String get() = "$userId:$pkg"
}

private val PRESET_USER_AGENTS = listOf(
    "ClashMetaForAndroid/2.11.2.Meta",
    "clash-verge/v2.2.3",
    "ClashforWindows/0.19.23",
    "clash.meta",
    "mihomo",
)

private fun parseBoxStatus(output: String): BoxStatus {
    val map = HashMap<String, String>()
    output.lineSequence().forEach { line ->
        val idx = line.indexOf('=')
        if (idx > 0) map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
    }
    return BoxStatus(
        running = map["running"] == "1",
        pid = map["pid"]?.toIntOrNull() ?: 0,
        uptime = map["uptime"].orEmpty(),
        memKb = map["mem_kb"]?.toLongOrNull() ?: 0L,
        method = map["method"]?.ifBlank { "TPROXY" } ?: "TPROXY",
        effectiveMethod = map["effective_method"]?.ifBlank { map["method"] ?: "TPROXY" } ?: "TPROXY",
        proxyMode = map["proxy_mode"]?.ifBlank { "blacklist" } ?: "blacklist",
        ipv6 = map["ipv6"] != "disable",
        apProxy = map["ap_proxy"] != "false",
        autoStart = map["auto_start"] == "true",
        allowLan = map["allow_lan"] == "true",
        mixedPort = map["mixed_port"]?.toIntOrNull() ?: 0,
        dnsPort = map["dns_port"]?.toIntOrNull() ?: 1053,
        userAgent = map["user_agent"]?.ifBlank { PRESET_USER_AGENTS.first() } ?: PRESET_USER_AGENTS.first(),
        dnsSynergy = map["dns_synergy"] ?: "inactive",
        externalCompat = map["external_compat"] ?: "disabled",
        subCount = map["sub_count"]?.toIntOrNull() ?: 0,
        appCount = map["app_count"]?.toIntOrNull() ?: 0,
        rulesOk = map["rules_ok"] == "1",
        coreVersion = map["core_version"]?.ifBlank { "v1.19.35" } ?: "v1.19.35",
    )
}

private fun parseBoxSubs(output: String): List<BoxSubItem> =
    output.lineSequence().mapNotNull { raw ->
        if (raw.isBlank()) return@mapNotNull null
        val p = raw.split('\t')
        if (p.size < 2) return@mapNotNull null
        val url = p[1].trim()
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return@mapNotNull null
        BoxSubItem(
            name = p[0].trim().ifBlank { "未命名订阅" },
            url = url,
            enabled = p.getOrNull(2)?.trim() != "0",
            prefix = p.getOrNull(3)?.trim().orEmpty(),
        )
    }.toList()

private fun encodeBoxPayload(text: String): String {
    val safe = if (text.isEmpty()) "\n" else text
    return Base64.encodeToString(safe.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
}

private fun requireBoxOk(result: ModuleControlClient.Result): String {
    if (result.code == 0) return result.output
    val msg = result.output.trim()
    throw IOException(
        when {
            msg.isEmpty() -> "代理控制失败（状态码 ${result.code}）"
            msg.startsWith("failed:") -> msg.removePrefix("failed:").trim()
            else -> msg
        }
    )
}

private fun boxFriendlyError(error: Throwable): String {
    val msg = error.message?.trim().orEmpty()
    return when {
        msg.isEmpty() -> "操作失败：${error.javaClass.simpleName}"
        msg.contains("Connection refused", true) -> "无法连接模块控制桥，请确认模块已启用"
        msg.contains("unsupported control action", true) -> "当前运行的模块版本不支持内置代理，请刷入最新模块并重启"
        else -> msg
    }
}

private fun formatBytes(bytes: Long): String {
    val v = bytes.coerceAtLeast(0L).toDouble()
    return when {
        v >= 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f GB", v / (1024.0 * 1024.0 * 1024.0))
        v >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f MB", v / (1024.0 * 1024.0))
        v >= 1024.0 -> String.format(Locale.US, "%.1f KB", v / 1024.0)
        else -> "${bytes.coerceAtLeast(0L)} B"
    }
}

private fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"

private fun formatExpireDate(epochSec: Long): String {
    if (epochSec <= 0L) return "长期有效"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochSec * 1000L))
    }.getOrDefault("")
}

private fun delayColor(delayMs: Int, fallback: Color): Color = when {
    delayMs < 0 -> Color(0xFFE53935)
    delayMs == 0 -> fallback
    delayMs < 150 -> Color(0xFF2E9E5B)
    delayMs < 400 -> Color(0xFFE09F1F)
    else -> Color(0xFFE53935)
}

private fun delayLabel(delayMs: Int): String = when {
    delayMs == -3 -> "测速中…"
    delayMs == -2 -> "测速失败"
    delayMs < 0 -> "超时"
    delayMs == 0 -> "—"
    else -> "${delayMs} ms"
}

internal fun parseEtimeSeconds(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val daySep = text.indexOf('-')
    val days: Long
    val timePart: String
    if (daySep >= 0) {
        days = text.substring(0, daySep).toLongOrNull()?.takeIf { it >= 0L } ?: return null
        timePart = text.substring(daySep + 1)
    } else {
        days = 0L
        timePart = text
    }
    val parts = timePart.split(':')
    val hours: Long
    val minutes: Long
    val seconds: Long
    when (parts.size) {
        2 -> {
            hours = 0L
            minutes = parts[0].toLongOrNull()?.takeIf { it >= 0L } ?: return null
            seconds = parts[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        }
        3 -> {
            hours = parts[0].toLongOrNull()?.takeIf { it >= 0L } ?: return null
            minutes = parts[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null
            seconds = parts[2].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        }
        else -> return null
    }
    return days * 86_400L + hours * 3_600L + minutes * 60L + seconds
}

internal fun formatEtimeSeconds(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val days = safe / 86_400L
    val remAfterDays = safe % 86_400L
    val hours = remAfterDays / 3_600L
    val minutes = (remAfterDays % 3_600L) / 60L
    val seconds = remAfterDays % 60L
    return when {
        days > 0L -> String.format(Locale.US, "%d-%02d:%02d:%02d", days, hours, minutes, seconds)
        hours > 0L -> String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        else -> String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

@Composable
fun ProxyTabPage(active: Boolean) {
    val context = LocalContext.current
    val control = remember { ModuleControlClient() }
    val scope = rememberCoroutineScope()

    var section by rememberSaveable { mutableStateOf(ProxySection.OVERVIEW) }
    var rulesSubTab by rememberSaveable { mutableStateOf(RulesSubTab.SUBS) }
    var settingsSubTab by rememberSaveable { mutableStateOf(SettingsSubTab.CORE) }

    var status by remember { mutableStateOf(BoxStatus()) }
    var uptimeAnchorPid by remember { mutableIntStateOf(0) }
    var uptimeStartElapsedMs by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Live Clash API state (over Unix Socket via aghbridge box-api)
    var runtime by remember { mutableStateOf<ProxyRuntimeSnapshot?>(null) }
    var traffic by remember { mutableStateOf(ProxyTrafficSnapshot(0, 0, 0, 0, 0, 0)) }
    val upHistory = remember { mutableStateListOf<Float>() }
    val downHistory = remember { mutableStateListOf<Float>() }

    // Latency probes
    var latencyTesting by remember { mutableStateOf(false) }
    var latencies by remember { mutableStateOf(mapOf("Huawei" to 0, "Cloudflare" to 0, "Google" to 0, "GitHub" to 0)) }

    // Node selection & delay tests
    var selectedFeed by remember { mutableStateOf<String?>(null) }
    var pendingMethod by remember { mutableStateOf<String?>(null) }
    var nodeSearch by rememberSaveable { mutableStateOf("") }
    var sortByDelay by rememberSaveable { mutableStateOf(false) }
    var groupTesting by remember { mutableStateOf<String?>(null) }
    var testingNodes by remember { mutableStateOf(emptySet<String>()) }
    var delayOverrides by remember(status.pid) { mutableStateOf<Map<String, Int>>(emptyMap()) }

    // Connections tab
    var connections by remember { mutableStateOf<ProxyConnectionsSnapshot?>(null) }
    var connPaused by rememberSaveable { mutableStateOf(false) }
    var connSearch by rememberSaveable { mutableStateOf("") }
    var connSort by rememberSaveable { mutableStateOf(ConnSort.RECENT) }
    var confirmCloseAllConns by remember { mutableStateOf(false) }

    // Rules / Subscriptions / Providers / Custom rules
    var subs by remember { mutableStateOf<List<BoxSubItem>>(emptyList()) }
    var liveRules by remember { mutableStateOf<List<ProxyRuleInfo>>(emptyList()) }
    var ruleProviders by remember { mutableStateOf<List<ProxyRuleProviderInfo>>(emptyList()) }
    var ruleSearch by rememberSaveable { mutableStateOf("") }
    var customRulesText by remember { mutableStateOf("") }
    var customRulesLoaded by remember { mutableStateOf(false) }

    // Per-app proxy
    var installedApps by remember { mutableStateOf<List<ProxyAppItem>>(emptyList()) }
    var savedAppKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draftAppKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var appsLoaded by remember { mutableStateOf(false) }
    var appSearch by rememberSaveable { mutableStateOf("") }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }

    // Diagnostics & logs
    var diagOutput by remember { mutableStateOf("") }
    var logsOutput by remember { mutableStateOf("") }

    // Dialog states
    var editingSubIndex by remember { mutableStateOf<Int?>(null) }
    var subNameInput by remember { mutableStateOf("") }
    var subUrlInput by remember { mutableStateOf("") }
    var subPrefixInput by remember { mutableStateOf("") }
    var deletingSubIndex by remember { mutableStateOf<Int?>(null) }
    var mixedPortDialog by remember { mutableStateOf(false) }
    var mixedPortInput by remember { mutableStateOf("") }
    var confirmResetConfig by remember { mutableStateOf(false) }

    suspend fun loadStatusAndRuntime(includeLists: Boolean = false) {
        val reqStartMs = SystemClock.elapsedRealtime()
        val statusRes = withContext(Dispatchers.IO) {
            runCatching { parseBoxStatus(requireBoxOk(control.execute("box-status"))) }
        }
        val sampleAtMs = (reqStartMs + SystemClock.elapsedRealtime()) / 2L
        statusRes.onSuccess { st ->
            status = st
            error = null
            if (st.running) {
                val parsedSec = parseEtimeSeconds(st.uptime)
                if (st.pid > 0 && parsedSec != null) {
                    val computedStartMs = sampleAtMs - parsedSec * 1_000L
                    val existingStartMs = uptimeStartElapsedMs
                    val samePid = st.pid == uptimeAnchorPid
                    if (!samePid || existingStartMs == null || abs(computedStartMs - existingStartMs) > 2_500L) {
                        uptimeAnchorPid = st.pid
                        uptimeStartElapsedMs = computedStartMs
                    }
                } else if (st.pid != uptimeAnchorPid) {
                    uptimeAnchorPid = st.pid
                    uptimeStartElapsedMs = null
                }
                val rt = withContext(Dispatchers.IO) { runCatching { ClashApiClient.fetchRuntime() } }
                rt.onSuccess { snap ->
                    runtime = snap

                }
            } else {
                uptimeAnchorPid = 0
                uptimeStartElapsedMs = null
                runtime = null
                connections = null
                liveRules = emptyList()
                ruleProviders = emptyList()
            }
            if (includeLists) {
                val subRes = withContext(Dispatchers.IO) {
                    runCatching { parseBoxSubs(requireBoxOk(control.execute("box-subs-get"))) }
                }
                subRes.onSuccess { subs = it }
            }
        }.onFailure {
            error = boxFriendlyError(it)
        }
    }

    fun runBusyAction(toastOk: String, reloadRuntime: Boolean = true, block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            error = null
            val res = withContext(Dispatchers.IO) { runCatching { block() } }
            res.onSuccess {
                if (toastOk.isNotBlank()) Toast.makeText(context, toastOk, Toast.LENGTH_SHORT).show()
                if (reloadRuntime) loadStatusAndRuntime()
            }.onFailure {
                if (it is CancellationException) throw it
                error = boxFriendlyError(it)
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            }
            pendingMethod = null
            busy = false
        }
    }

    fun runLatencyProbes() {
        if (latencyTesting) return
        scope.launch {
            latencyTesting = true
            val targets = listOf(
                "Huawei" to "https://connectivitycheck.platform.hicloud.com/generate_204",
                "Cloudflare" to "https://cp.cloudflare.com/generate_204",
                "Google" to "https://www.gstatic.com/generate_204",
                "GitHub" to "https://github.com/favicon.ico",
            )
            val measured = withContext(Dispatchers.IO) {
                coroutineScope {
                    targets.map { (name, url) ->
                        async { name to ClashApiClient.probeEndpointLatency(url, 4000) }
                    }.awaitAll().toMap()
                }
            }
            latencies = measured
            latencyTesting = false
        }
    }

    fun loadRulesAndProviders() {
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { parseBoxSubs(requireBoxOk(control.execute("box-subs-get"))) }
                    .onSuccess { subs = it }
                if (rulesSubTab == RulesSubTab.SUBS) return@withContext
                if (!customRulesLoaded) {
                    runCatching { requireBoxOk(control.execute("box-rules-get")) }
                        .onSuccess { customRulesText = it; customRulesLoaded = true }
                }
                if (status.running) {
                    runCatching { ClashApiClient.fetchRules() }.onSuccess { liveRules = it }
                    runCatching { ClashApiClient.fetchRuleProviders() }.onSuccess { ruleProviders = it }
                }
            }
        }
    }

    fun loadApps() {
        scope.launch {
            busy = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val saved = requireBoxOk(control.execute("box-apps-get"))
                        .lineSequence().map(String::trim).filter { ':' in it }.toSet()
                    val profilesOut = requireBoxOk(control.execute("apps-profiles"))
                    val apps = loadProxyInstalledApps(context, profilesOut)
                    saved to apps
                }
            }
            res.onSuccess { (saved, apps) ->
                savedAppKeys = saved
                draftAppKeys = saved
                installedApps = apps
                appsLoaded = true
                error = null
            }.onFailure { error = boxFriendlyError(it) }
            busy = false
        }
    }

    fun loadDiagAndLogs() {
        scope.launch {
            busy = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val checkOut = requireBoxOk(control.execute("box-check"))
                    val logsOut = requireBoxOk(control.execute("box-logs"))
                    checkOut to logsOut
                }
            }
            res.onSuccess { (chk, lg) ->
                diagOutput = chk.trim()
                logsOutput = lg.trim()
                error = null
            }.onFailure { error = boxFriendlyError(it) }
            busy = false
        }
    }

    fun updateBoxConfig(vararg pairs: Pair<String, String>, toast: String = "代理设置已保存") {
        val body = pairs.joinToString("\n") { "${it.first}=${it.second}" }
        if (busy) return
        pendingMethod = pairs.firstOrNull { it.first == "proxy_method" }?.second
        runBusyAction(toast) {
            requireBoxOk(control.execute("box-config-set", encodeBoxPayload(body)))
        }
    }

    fun persistSubs(next: List<BoxSubItem>, toast: String) {
        val tsv = next.joinToString("\n") { "${it.name}\t${it.url}\t${if (it.enabled) "1" else "0"}\t${it.prefix}" }
        runBusyAction(toast) {
            requireBoxOk(control.execute("box-subs-set", encodeBoxPayload(tsv)))
            selectedFeed = null
            subs = next
        }
    }

    LaunchedEffect(active) {
        if (active) loadStatusAndRuntime(includeLists = true)
    }

    LaunchedEffect(active, section, status.running) {
        if (!active) return@LaunchedEffect
        when (section) {
            ProxySection.RULES -> loadRulesAndProviders()
            ProxySection.SETTINGS -> {
                if (settingsSubTab == SettingsSubTab.APPS && !appsLoaded) loadApps()
                if (settingsSubTab == SettingsSubTab.DIAG && diagOutput.isEmpty()) loadDiagAndLogs()
            }
            else -> Unit
        }
    }

    LaunchedEffect(active, settingsSubTab) {
        if (!active || section != ProxySection.SETTINGS) return@LaunchedEffect
        if (settingsSubTab == SettingsSubTab.APPS && !appsLoaded) loadApps()
        if (settingsSubTab == SettingsSubTab.DIAG && diagOutput.isEmpty()) loadDiagAndLogs()
    }

    // Live polling for Overview traffic sparkline & Connections inspector
    LaunchedEffect(active, section, status.running, connPaused) {
        if (!active || !status.running) return@LaunchedEffect
        while (true) {
            if (section == ProxySection.OVERVIEW) {
                val snap = withContext(Dispatchers.IO) { runCatching { ClashApiClient.fetchTrafficSnapshot() }.getOrNull() }
                if (snap != null) {
                    traffic = snap
                    upHistory.add(snap.upSpeedBytes.toFloat())
                    downHistory.add(snap.downSpeedBytes.toFloat())
                    if (upHistory.size > 30) upHistory.removeAt(0)
                    if (downHistory.size > 30) downHistory.removeAt(0)
                }
            } else if (section == ProxySection.CONNECTIONS && !connPaused) {
                val snap = withContext(Dispatchers.IO) { runCatching { ClashApiClient.fetchConnections() }.getOrNull() }
                if (snap != null) connections = snap
            } else {
                break
            }
            delay(2000)
        }
    }

    val theme = LocalThemeSettings.current.value
    val topInset = if (theme.style == UiStyle.MIUIX) {
        64.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    } else 16.dp
    val bottomInset = 112.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topInset, end = 16.dp, bottom = bottomInset),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ProxySectionTabs(section) { section = it }
        }
        if (busy) {
            item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
        error?.let { err ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        err,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        when (section) {
            ProxySection.OVERVIEW -> {
                item {
                    ProxyHeroCard(
                        status = status,
                        runtime = runtime,
                        uptimeStartElapsedMs = uptimeStartElapsedMs,
                        tickingUptime = active,
                        busy = busy,
                        onToggleRun = {
                            if (status.running) {
                                runBusyAction("内置代理已停止") { requireBoxOk(control.execute("box-stop")) }
                            } else {
                                runBusyAction("内置代理已启动") { requireBoxOk(control.execute("box-start")) }
                            }
                        },
                        onRestart = {
                            runBusyAction("内置代理已重启") { requireBoxOk(control.execute("box-restart")) }
                        },
                        onReload = {
                            runBusyAction("代理配置已重载") { requireBoxOk(control.execute("box-reload")) }
                        },
                        onSwitchRuleMode = { mode ->
                            runBusyAction("已切换至 ${ruleModeLabel(mode)} 模式") {
                                ClashApiClient.setMode(mode)
                            }
                        },
                    )
                }

                if (status.externalCompat == "paused") {
                    item {
                        ProxyCard("外部代理兼容已自动暂停") {
                            Text(
                                "内置代理运行期间已暂停「设置 → 订阅兼容」，避免与外部代理模块互相改写配置；停止内置代理后自动恢复。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item {
                    UsageChart(active, status.running, control)
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuickJumpCard(
                            title = "订阅",
                            subtitle = "${status.subCount} 条链接",
                            icon = Icons.Rounded.RssFeed,
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                            onClick = { rulesSubTab = RulesSubTab.SUBS; section = ProxySection.RULES },
                        )
                        QuickJumpCard(
                            title = "节点",
                            subtitle = "${runtime?.groups?.firstOrNull()?.all?.size ?: 0} 个节点",
                            icon = Icons.Rounded.Hub,
                            accent = Color(0xFF2E9E5B),
                            modifier = Modifier.weight(1f),
                            onClick = { section = ProxySection.PROXIES },
                        )
                        QuickJumpCard(
                            title = "日志",
                            subtitle = "自检诊断",
                            icon = Icons.Rounded.Terminal,
                            accent = Color(0xFFE09F1F),
                            modifier = Modifier.weight(1f),
                            onClick = { settingsSubTab = SettingsSubTab.DIAG; section = ProxySection.SETTINGS },
                        )
                    }
                }

                item {
                    ProxyLatencyCard(
                        latencies = latencies,
                        testing = latencyTesting,
                        onTest = ::runLatencyProbes,
                    )
                }

                if (status.running) {
                    item {
                        ProxyTrafficCard(
                            traffic = traffic,
                            upHistory = upHistory,
                            downHistory = downHistory,
                            rssKb = status.memKb,
                            onOpenConnections = { section = ProxySection.CONNECTIONS },
                        )
                    }

                    item {
                        ProxyCard("快捷运维", "原生复刻 Zashboard 常用操作（经 Unix Socket 直连内核）") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        runBusyAction("全部订阅已刷新") {
                                            val provs = runtime?.providers ?: ClashApiClient.fetchRuntime().providers
                                            provs.forEach { ClashApiClient.updateProvider(it.name) }
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("更新订阅", maxLines = 1) }
                                OutlinedButton(
                                    onClick = {
                                        runBusyAction("全部规则集已刷新") {
                                            ClashApiClient.fetchRuleProviders()
                                                .filter { it.vehicleType.equals("HTTP", ignoreCase = true) }
                                                .forEach { ClashApiClient.updateRuleProvider(it.name) }
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("更新规则集", maxLines = 1) }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        runBusyAction("Fake-IP 缓存已清空", reloadRuntime = false) {
                                            ClashApiClient.flushFakeIpCache()
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("清 Fake-IP", maxLines = 1) }
                                OutlinedButton(
                                    onClick = {
                                        runBusyAction("Mihomo DNS 缓存已清空", reloadRuntime = false) {
                                            ClashApiClient.flushDnsCache()
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                ) { Text("清代理 DNS", maxLines = 1) }
                            }
                            OutlinedButton(
                                onClick = { confirmCloseAllConns = true },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.LinkOff, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("断开全部活跃连接")
                            }
                        }
                    }
                }
            }

            ProxySection.PROXIES -> {
                if (!status.running) {
                    item {
                        ProxyCard("内置代理未运行", "启动后可选择节点、测速并查看订阅剩余流量。") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { runBusyAction("内置代理已启动") { requireBoxOk(control.execute("box-start")) } },
                                    enabled = !busy,
                                ) { Text("立即启动") }
                                OutlinedButton(onClick = { rulesSubTab = RulesSubTab.SUBS; section = ProxySection.RULES }) {
                                    Text("管理订阅")
                                }
                            }
                        }
                    }
                } else {
                    val snap = runtime
                    if (snap != null && snap.providers.isNotEmpty()) {
                        item {
                            ProxyCard("订阅节点集 (${snap.providers.size})") {
                                snap.providers.forEach { prov ->
                                    ProviderSummaryRow(
                                        provider = prov,
                                        busy = busy,
                                        onUpdate = {
                                            runBusyAction("已更新 ${prov.name}") { ClashApiClient.updateProvider(prov.name) }
                                        },
                                        onHealthCheck = {
                                            runBusyAction("已完成 ${prov.name} 健康检查") { ClashApiClient.healthCheckProvider(prov.name) }
                                        },
                                    )
                                }
                            }
                        }
                    } else if (status.subCount == 0) {
                        item {
                            ProxyCard("尚未添加代理订阅", "当前仅内置本地直连/拒绝节点。前往「规则 → 订阅管理」添加 Clash/Mihomo 订阅即可加载全部节点。") {
                                Button(onClick = { rulesSubTab = RulesSubTab.SUBS; section = ProxySection.RULES }) {
                                    Icon(Icons.Rounded.Add, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("去添加订阅")
                                }
                            }
                        }
                    }

                    val activeGroup = snap?.groups?.firstOrNull()
                    if (activeGroup != null) {
                        val automatic = snap.automaticNode
                        val autoSelected = automatic != null && activeGroup.now == ClashApiClient.AUTO
                        val current = if (autoSelected) "自动选择 · " + automatic.orEmpty().ifBlank { "检测中" } else activeGroup.now
                        val members = activeGroup.all.filterNot { automatic != null && it == ClashApiClient.AUTO }
                        item {
                            ProxyCard(
                                title = "节点选择",
                                subtitle = "当前：${current.ifBlank { "未选择" }} · 共 ${members.size} 个节点",
                            ) {
                                if (automatic != null) {
                                    FilterChip(
                                        selected = autoSelected,
                                        onClick = {
                                            runBusyAction("已启用自动选择") {
                                                ClashApiClient.chooseNode(ClashApiClient.AUTO)
                                            }
                                        },
                                        enabled = !busy && !autoSelected,
                                        label = { Text("自动选择 · 全部订阅") },
                                    )
                                }
                                OutlinedTextField(
                                    value = nodeSearch,
                                    onValueChange = { nodeSearch = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("搜索节点") },
                                    singleLine = true,
                                    trailingIcon = if (nodeSearch.isNotEmpty()) {
                                        { IconButton(onClick = { nodeSearch = "" }) { Icon(Icons.Rounded.Clear, "清空") } }
                                    } else null,
                                )
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(
                                        onClick = {
                                            if (groupTesting != null) return@Button
                                            groupTesting = activeGroup.name
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    runCatching { ClashApiClient.testGroupDelay(activeGroup.name) }
                                                }
                                                res.onSuccess { tested ->
                                                    delayOverrides = delayOverrides + tested
                                                    loadStatusAndRuntime()
                                                    Toast.makeText(context, "测速完成（${tested.size} 个节点响应）", Toast.LENGTH_SHORT).show()
                                                }.onFailure {
                                                    Toast.makeText(context, boxFriendlyError(it), Toast.LENGTH_SHORT).show()
                                                }
                                                groupTesting = null
                                            }
                                        },
                                        enabled = groupTesting == null && testingNodes.isEmpty() && !busy,
                                    ) {
                                        Icon(Icons.Rounded.Speed, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (groupTesting == activeGroup.name) "测速中…" else "全部测速")
                                    }
                                    FilterChip(
                                        selected = sortByDelay,
                                        onClick = { sortByDelay = !sortByDelay },
                                        label = { Text("延迟排序") },
                                    )
                                    IconButton(onClick = { scope.launch { loadStatusAndRuntime() } }) {
                                        Icon(Icons.Rounded.Refresh, "刷新")
                                    }
                                }
                            }
                        }

                        val nodesMap = snap?.nodes.orEmpty()
                        val feeds = subs.filter { it.enabled }
                        val index = feeds.indexOfFirst { it.url == selectedFeed }
                        val selectedProvider = snap.providers.firstOrNull { it.name == "sub-${index + 1}" }
                        if (feeds.size > 1) item {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selectedProvider == null, { selectedFeed = null }, { Text("全部") })
                                feeds.forEachIndexed { i, feed ->
                                    val provider = snap.providers.firstOrNull { it.name == "sub-${i + 1}" }
                                    FilterChip(i == index && provider != null, {
                                        selectedFeed = feed.url
                                        nodeSearch = ""
                                    }, { Text("${i + 1} · ${feed.name} (${provider?.count ?: 0})") },
                                        enabled = provider != null)
                                }
                            }
                        }
                        val filteredMembers = members
                            .filter { selectedProvider == null || it in selectedProvider.members }
                            .filter { nodeSearch.isBlank() || it.contains(nodeSearch.trim(), ignoreCase = true) }
                            .let { list ->
                                if (!sortByDelay) list else list.sortedBy { name ->
                                    val d = delayOverrides[name] ?: nodesMap[name]?.delayMs ?: 0
                                    if (d > 0) d else Int.MAX_VALUE
                                }
                            }
                        val rows = filteredMembers.chunked(2)
                        itemsIndexed(rows, key = { idx, pair -> "${activeGroup.name}:$idx:${pair.first()}" }) { _, row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                row.forEach { member ->
                                    val info = nodesMap[member]
                                    val delayMs = if (member in testingNodes) -3 else delayOverrides[member] ?: info?.delayMs ?: 0
                                    val isSelected = member == activeGroup.now
                                    ProxyNodeTile(
                                        name = member,
                                        info = info,
                                        delayMs = delayMs,
                                        selected = isSelected,
                                        canSelect = activeGroup.type == "Selector",
                                        modifier = Modifier.weight(1f),
                                        onSelect = {
                                            runBusyAction("已切换到 $member") {
                                                ClashApiClient.chooseNode(member)
                                            }
                                        },
                                        onTestSingle = {
                                            if (groupTesting == null && member !in testingNodes) {
                                                val source = selectedProvider ?: snap.providers.firstOrNull { member in it.members }
                                                val pid = status.pid
                                                testingNodes = testingNodes + member
                                                scope.launch {
                                                    try {
                                                        val d = withContext(Dispatchers.IO) {
                                                            ClashApiClient.testNodeDelay(member, source?.name)
                                                        }
                                                        if (pid == status.pid) delayOverrides = delayOverrides + (member to d)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        if (pid == status.pid) {
                                                            val code = if (e.message?.contains("HTTP 504") == true) -1 else -2
                                                            delayOverrides = delayOverrides + (member to code)
                                                            Toast.makeText(context, boxFriendlyError(e), Toast.LENGTH_SHORT).show()
                                                        }
                                                    } finally {
                                                        testingNodes = testingNodes - member
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                                if (row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            ProxySection.CONNECTIONS -> {
                if (!status.running) {
                    item { ProxyCard("连接监控未启动", "内置代理运行后可实时查看所有连接、命中规则、代理链路与流量，并支持单条断开。") }
                } else {
                    val snap = connections
                    item {
                        ProxyCard(
                            title = "实时连接 · ${snap?.activeCount ?: 0}",
                            subtitle = "总上传 ${formatBytes(snap?.uploadTotal ?: 0L)}  ·  总下载 ${formatBytes(snap?.downloadTotal ?: 0L)}  ·  内存 ${formatBytes(snap?.memoryBytes ?: 0L)}",
                        ) {
                            OutlinedTextField(
                                value = connSearch,
                                onValueChange = { connSearch = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("按域名 / 进程 / 规则 / 节点过滤") },
                                singleLine = true,
                                trailingIcon = if (connSearch.isNotEmpty()) {
                                    { IconButton(onClick = { connSearch = "" }) { Icon(Icons.Rounded.Clear, "清空") } }
                                } else null,
                            )
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ConnSort.entries.forEach { s ->
                                    FilterChip(
                                        selected = connSort == s,
                                        onClick = { connSort = s },
                                        label = { Text(s.label) },
                                    )
                                }
                                OutlinedButton(onClick = { connPaused = !connPaused }) {
                                    Text(if (connPaused) "继续刷新" else "暂停刷新")
                                }
                                OutlinedButton(onClick = { confirmCloseAllConns = true }) {
                                    Text("全断开")
                                }
                            }
                        }
                    }

                    val q = connSearch.trim()
                    val filteredConns = (snap?.items.orEmpty())
                        .filter { c ->
                            q.isEmpty() ||
                                c.host.contains(q, true) ||
                                c.process.contains(q, true) ||
                                c.rule.contains(q, true) ||
                                c.rulePayload.contains(q, true) ||
                                c.chains.any { it.contains(q, true) }
                        }
                        .let { list ->
                            when (connSort) {
                                ConnSort.RECENT -> list
                                ConnSort.DOWN -> list.sortedByDescending { it.download }
                                ConnSort.UP -> list.sortedByDescending { it.upload }
                            }
                        }
                        .take(150)

                    if (filteredConns.isEmpty()) {
                        item { ProxyCard("暂无匹配连接") }
                    } else {
                        items(filteredConns, key = { it.id.ifBlank { "${it.host}:${it.port}:${it.start}" } }) { conn ->
                            ProxyConnectionCard(
                                item = conn,
                                onClose = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { runCatching { ClashApiClient.closeConnection(conn.id) } }
                                        val refreshed = withContext(Dispatchers.IO) { runCatching { ClashApiClient.fetchConnections() }.getOrNull() }
                                        if (refreshed != null) connections = refreshed
                                    }
                                },
                            )
                        }
                    }
                }
            }

            ProxySection.RULES -> {
                item {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RulesSubTab.entries.forEach { tab ->
                            FilterChip(
                                selected = rulesSubTab == tab,
                                onClick = {
                                    rulesSubTab = tab
                                    loadRulesAndProviders()
                                },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                when (rulesSubTab) {
                    RulesSubTab.SUBS -> {
                        item {
                            ProxyCard("订阅管理 · ${subs.size} 条", "支持同时添加多条 Clash / Mihomo HTTP(S) 订阅，保存后自动写入 config.yaml 并热重载。") {
                                Button(
                                    onClick = {
                                        editingSubIndex = -1
                                        subNameInput = ""
                                        subUrlInput = ""
                                        subPrefixInput = ""
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Rounded.Add, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("新增代理订阅")
                                }
                            }
                        }
                        if (subs.isEmpty()) {
                            item { ProxyCard("暂无订阅链接", "点击上方按钮添加你的第一条 Clash/Mihomo 订阅。") }
                        } else {
                            itemsIndexed(subs, key = { idx, s -> "$idx:${s.url}" }) { idx, sub ->
                                val enabledOrder = if (sub.enabled) subs.take(idx + 1).count { it.enabled } else 0
                                val provId = if (enabledOrder > 0) "sub-$enabledOrder" else null
                                val matchedProv = provId?.let { id -> runtime?.providers?.firstOrNull { it.name == id } }
                                ProxyCard(
                                    title = sub.name + if (sub.prefix.isNotBlank()) "  [${sub.prefix}]" else "",
                                    subtitle = sub.url + (matchedProv?.let { "\n已加载 ${it.count} 个节点" } ?: ""),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("启用", Modifier.weight(1f))
                                        Switch(
                                            checked = sub.enabled,
                                            onCheckedChange = { on ->
                                                val next = subs.mapIndexed { i, item -> if (i == idx) item.copy(enabled = on) else item }
                                                persistSubs(next, if (on) "已启用订阅" else "已停用订阅")
                                            },
                                            enabled = !busy,
                                        )
                                        TextButton(onClick = {
                                            runBusyAction("已更新 ${sub.name}") {
                                                if (status.running && provId != null) ClashApiClient.updateProvider(provId)
                                                else requireBoxOk(control.execute("box-sub-update", idx.toString()))
                                            }
                                        }, enabled = !busy) { Text("更新订阅") }
                                        IconButton(
                                            onClick = {
                                                editingSubIndex = idx
                                                subNameInput = sub.name
                                                subUrlInput = sub.url
                                                subPrefixInput = sub.prefix
                                            },
                                            enabled = !busy,
                                        ) { Icon(Icons.Rounded.Edit, "编辑") }
                                        IconButton(
                                            onClick = { deletingSubIndex = idx },
                                            enabled = !busy,
                                        ) { Icon(Icons.Rounded.Delete, "删除") }
                                    }
                                }
                            }
                        }
                    }

                    RulesSubTab.RULES -> {
                        if (!status.running) {
                            item { ProxyCard("代理未运行", "启动内置代理后可查看当前生效的全部分流规则。") }
                        } else {
                            val q = ruleSearch.trim()
                            val matched = liveRules.filter { r ->
                                q.isEmpty() || r.payload.contains(q, true) || r.proxy.contains(q, true) || r.type.contains(q, true)
                            }
                            item {
                                ProxyCard("当前生效分流规则 · ${liveRules.size} 条", "显示匹配前 200 条（参考 Surfing 大陆绕行分流模板）") {
                                    OutlinedTextField(
                                        value = ruleSearch,
                                        onValueChange = { ruleSearch = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("搜索规则类型、内容或目标策略组") },
                                        singleLine = true,
                                    )
                                }
                            }
                            items(matched.take(200)) { rule ->
                                Surface(
                                    color = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(rule.payload.ifBlank { "MATCH" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(rule.type, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(8.dp),
                                        ) {
                                            Text(
                                                rule.proxy,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    RulesSubTab.PROVIDERS -> {
                        if (!status.running) {
                            item { ProxyCard("离线规则集已内置", "模块已内置 31 份 Surfing 分流规则集（.mrs/.list），启动代理后可查看各规则集条数并单独在线更新。") }
                        } else {
                            item {
                                ProxyCard("规则集 (Rule Providers) · ${ruleProviders.size} 份", "首次离线即用，支持单独或一键在线更新。") {
                                    Button(
                                        onClick = {
                                            runBusyAction("全部在线规则集已更新") {
                                                ruleProviders.filter { it.vehicleType.equals("HTTP", true) }
                                                    .forEach { ClashApiClient.updateRuleProvider(it.name) }
                                                ruleProviders = ClashApiClient.fetchRuleProviders()
                                            }
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Rounded.Sync, null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("更新全部在线规则集")
                                    }
                                }
                            }
                            items(ruleProviders, key = { it.name }) { rp ->
                                ProxyCard(
                                    title = rp.name,
                                    subtitle = "${rp.behavior} · ${rp.format} · ${rp.ruleCount} 条规则" +
                                        if (rp.updatedAt.isNotBlank()) "\n更新于 ${rp.updatedAt.take(19).replace('T', ' ')}" else "",
                                ) {
                                    if (rp.vehicleType.equals("HTTP", ignoreCase = true)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            OutlinedButton(
                                                onClick = {
                                                    runBusyAction("已更新 ${rp.name}") {
                                                        ClashApiClient.updateRuleProvider(rp.name)
                                                        ruleProviders = ClashApiClient.fetchRuleProviders()
                                                    }
                                                },
                                                enabled = !busy,
                                            ) { Text("更新") }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    RulesSubTab.CUSTOM -> {
                        item {
                            ProxyCard(
                                title = "自定义代理规则 (custom_rules.list)",
                                subtitle = "命中此列表的流量将直连。每行一条经典规则，例如 DOMAIN-SUFFIX,example.com",
                            ) {
                                OutlinedTextField(
                                    value = customRulesText,
                                    onValueChange = { customRulesText = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 8,
                                    maxLines = 16,
                                    label = { Text("规则内容") },
                                )
                                Button(
                                    onClick = {
                                        runBusyAction("自定义代理规则已保存并生效") {
                                            requireBoxOk(control.execute("box-rules-set", encodeBoxPayload(customRulesText)))
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("保存并重载") }
                            }
                        }
                    }
                }
            }

            ProxySection.SETTINGS -> {
                item {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SettingsSubTab.entries.forEach { tab ->
                            FilterChip(
                                selected = settingsSubTab == tab,
                                onClick = { settingsSubTab = tab },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                when (settingsSubTab) {
                    SettingsSubTab.CORE -> {
                        item {
                            ProxyCard(
                                title = "透明代理入站模式",
                                subtitle = when (status.method) {
                                    "TPROXY" -> "TPROXY：全双工 TCP + UDP 透明代理（推荐，不支持时自动降级 REDIRECT）"
                                    "REDIRECT" -> "REDIRECT：仅代理 TCP 流量，兼容性最广"
                                    "MIXED" -> "MIXED：TCP 走 REDIRECT + UDP 走 TUN 虚拟网卡"
                                    else -> "TUN：虚拟网卡纯内核接管 TCP + UDP（不依赖 iptables TPROXY）"
                                },
                            ) {
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    val methods = listOf("TPROXY", "REDIRECT", "MIXED", "TUN")
                                    methods.forEachIndexed { idx, m ->
                                        SegmentedButton(
                                            selected = (pendingMethod ?: status.method) == m,
                                            onClick = {
                                                if (status.method != m) updateBoxConfig("proxy_method" to m, toast = "已切换为 $m 模式")
                                            },
                                            enabled = !busy,
                                            shape = SegmentedButtonDefaults.itemShape(idx, methods.size),
                                            label = { Text(m, fontSize = 12.sp, maxLines = 1) },
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            ProxyCard("运行与网络选项") {
                                ProxySwitchRow("开机自动启动内置代理", "系统启动完成后自动拉起 Mihomo 并协同 AGH DNS", status.autoStart, !busy) {
                                    updateBoxConfig("auto_start" to it.toString())
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                ProxySwitchRow("IPv6 代理支持", "开启后启用 IPv6 TPROXY 与 Mihomo IPv6 解析", status.ipv6, !busy) {
                                    updateBoxConfig("ipv6" to if (it) "enable" else "disable")
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                ProxySwitchRow("热点 / 局域网共享代理", "允许连入本机热点或 USB 共享网络的设备一同走代理", status.apProxy, !busy) {
                                    updateBoxConfig("enable_ap_proxy" to it.toString())
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                ProxySwitchRow("允许局域网连接本地代理端口", "仅在启用下方本地 HTTP/SOCKS5 端口时生效", status.allowLan, !busy) {
                                    updateBoxConfig("allow_lan" to it.toString())
                                }
                            }
                        }

                        item {
                            ProxyCard(
                                title = "端口与零冲突设计",
                                subtitle = "控制通道使用 root 私有 Unix Domain Socket（不占 9090 端口）。本地 HTTP/SOCKS5 混合端口默认关闭（0），按需开启。",
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("本地 HTTP / SOCKS5 混合端口", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            if (status.mixedPort == 0) "已关闭（不占用端口）" else "监听端口 ${status.mixedPort}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            mixedPortInput = status.mixedPort.toString()
                                            mixedPortDialog = true
                                        },
                                        enabled = !busy,
                                    ) { Text("配置") }
                                }
                            }
                        }

                        item {
                            ProxyCard("订阅拉取 User-Agent", "如遇部分机场订阅拉取失败，可切换 UA 后在规则页更新订阅。") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    PRESET_USER_AGENTS.forEach { ua ->
                                        val selected = status.userAgent == ua
                                        Surface(
                                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = !busy) {
                                                if (!selected) updateBoxConfig("user_agent" to ua, toast = "已切换 UA")
                                            },
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(
                                                    ua,
                                                    modifier = Modifier.weight(1f),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                                )
                                                if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            ProxyCard("配置维护", "恢复模块内置的 Surfing 路由与规则模板（保留你已保存的订阅、设置和分应用名单）。") {
                                OutlinedButton(
                                    onClick = { confirmResetConfig = true },
                                    enabled = !busy,
                                ) {
                                    Icon(Icons.Rounded.Restore, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("重置路由模板")
                                }
                            }
                        }
                    }

                    SettingsSubTab.APPS -> {
                        val dirty = draftAppKeys != savedAppKeys
                        item {
                            ProxyCard(
                                title = "分应用代理 · 已选 ${draftAppKeys.size} 项",
                                subtitle = when (status.proxyMode) {
                                    "global" -> "当前为全局模式：所有应用均走代理，忽略下方勾选列表。"
                                    "whitelist" -> "当前为白名单模式：仅代理下方勾选的应用。"
                                    else -> "当前为黑名单模式：下方勾选的应用将绕过代理直连。"
                                },
                            ) {
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    val modes = listOf("blacklist" to "黑名单", "whitelist" to "白名单", "global" to "全局")
                                    modes.forEachIndexed { idx, (key, label) ->
                                        SegmentedButton(
                                            selected = status.proxyMode == key,
                                            onClick = {
                                                if (status.proxyMode != key) updateBoxConfig("proxy_mode" to key, toast = "已切至${label}模式")
                                            },
                                            enabled = !busy,
                                            shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                                            label = { Text(label) },
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = appSearch,
                                    onValueChange = { appSearch = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("搜索应用名称、包名或 UID") },
                                    singleLine = true,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("显示系统应用", Modifier.weight(1f))
                                    Switch(showSystemApps, { showSystemApps = it })
                                    Spacer(Modifier.width(8.dp))
                                    Button(
                                        onClick = {
                                            val body = draftAppKeys.sorted().joinToString("\n")
                                            runBusyAction("分应用代理列表已应用") {
                                                requireBoxOk(control.execute("box-apps-set", encodeBoxPayload(body)))
                                                savedAppKeys = draftAppKeys
                                            }
                                        },
                                        enabled = !busy && dirty,
                                    ) { Text(if (dirty) "保存应用" else "已同步") }
                                }
                            }
                        }

                        val q = appSearch.trim()
                        val visibleApps = installedApps
                            .filter { (showSystemApps || !it.system || it.key in draftAppKeys) }
                            .filter { q.isEmpty() || it.label.contains(q, true) || it.pkg.contains(q, true) || it.uid.toString() == q }
                            .sortedByDescending { it.key in draftAppKeys }

                        items(visibleApps, key = { it.key }) { app ->
                            val checked = app.key in draftAppKeys
                            Surface(
                                color = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val iconBmp by produceState<ImageBitmap?>(null, app.pkg) {
                                        value = withContext(Dispatchers.IO) {
                                            runCatching { context.packageManager.getApplicationIcon(app.pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                                        }
                                    }
                                    if (iconBmp != null) Image(iconBmp!!, null, Modifier.size(36.dp))
                                    else Icon(Icons.Rounded.Apps, null, Modifier.size(36.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${app.pkg} · UID ${app.uid}" + if (app.userId > 0) " (用户 ${app.userId})" else "",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { on ->
                                            draftAppKeys = if (on) draftAppKeys + app.key else draftAppKeys - app.key
                                        },
                                        enabled = !busy && status.proxyMode != "global",
                                    )
                                }
                            }
                        }
                    }

                    SettingsSubTab.DIAG -> {
                        item {
                            ProxyCard("服务自检与后端日志") {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = ::loadDiagAndLogs, enabled = !busy) {
                                        Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("重新自检")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cm?.setPrimaryClip(ClipData.newPlainText("proxy-diag", "$diagOutput\n\n$logsOutput"))
                                            Toast.makeText(context, "自检与日志已复制到剪贴板", Toast.LENGTH_SHORT).show()
                                        },
                                        enabled = diagOutput.isNotBlank() || logsOutput.isNotBlank(),
                                    ) { Text("复制全部") }
                                }
                                if (diagOutput.isNotBlank()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            diagOutput,
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        )
                                    }
                                }
                                if (logsOutput.isNotBlank()) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            logsOutput,
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Add / Edit Subscription Dialog
    editingSubIndex?.let { index ->
        val isNew = index < 0
        AlertDialog(
            onDismissRequest = { editingSubIndex = null },
            title = { Text(if (isNew) "新增代理订阅" else "编辑代理订阅") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = subNameInput,
                        onValueChange = { subNameInput = it.take(48) },
                        label = { Text("订阅名称（选填）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = subUrlInput,
                        onValueChange = { subUrlInput = it },
                        label = { Text("Clash / Mihomo 订阅链接 (HTTP/HTTPS)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = subPrefixInput,
                        onValueChange = { subPrefixInput = it.take(24) },
                        label = { Text("节点名称前缀（选填，例如 Main：）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cleanUrl = subUrlInput.trim()
                    if (!(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) || cleanUrl.any(Char::isWhitespace)) {
                        Toast.makeText(context, "请输入有效的 HTTP 或 HTTPS 订阅链接", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    val item = BoxSubItem(
                        name = subNameInput.trim().ifBlank { "订阅 ${if (isNew) subs.size + 1 else index + 1}" },
                        url = cleanUrl,
                        enabled = if (isNew) true else subs[index].enabled,
                        prefix = subPrefixInput.trim(),
                    )
                    val next = subs.toMutableList()
                    if (isNew) next.add(item) else next[index] = item
                    editingSubIndex = null
                    persistSubs(next, if (isNew) "订阅已添加" else "订阅已更新")
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editingSubIndex = null }) { Text("取消") } },
        )
    }

    deletingSubIndex?.let { idx ->
        ProxyConfirmDialog(
            title = "删除代理订阅",
            text = "确定删除订阅“${subs.getOrNull(idx)?.name.orEmpty()}”？",
            confirmLabel = "删除",
            onDismiss = { deletingSubIndex = null },
            onConfirm = {
                val next = subs.filterIndexed { i, _ -> i != idx }
                deletingSubIndex = null
                persistSubs(next, "订阅已删除")
            },
        )
    }

    if (mixedPortDialog) {
        AlertDialog(
            onDismissRequest = { mixedPortDialog = false },
            title = { Text("本地 HTTP / SOCKS5 混合端口") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "填 0 表示关闭（默认，不占用任何端口）；如需供本机或局域网手动指定 HTTP/SOCKS5 代理，可填写 1024-65535（如 7890）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = mixedPortInput,
                        onValueChange = { mixedPortInput = it.filter(Char::isDigit).take(5) },
                        label = { Text("端口（0 表示关闭）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = mixedPortInput.toIntOrNull()
                    if (p == null || (p != 0 && p !in 1024..65535)) {
                        Toast.makeText(context, "请输入 0 或 1024-65535 之间的端口", Toast.LENGTH_SHORT).show()
                        return@TextButton
                    }
                    mixedPortDialog = false
                    updateBoxConfig("mixed_port" to p.toString(), toast = if (p == 0) "已关闭本地混合端口" else "混合端口已设为 $p")
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { mixedPortDialog = false }) { Text("取消") } },
        )
    }

    if (confirmCloseAllConns) {
        ProxyConfirmDialog(
            title = "断开全部活跃连接",
            text = "将立即关闭 Mihomo 当前维护的所有代理与直连会话。",
            confirmLabel = "确认断开",
            onDismiss = { confirmCloseAllConns = false },
            onConfirm = {
                confirmCloseAllConns = false
                runBusyAction("已断开全部连接", reloadRuntime = false) {
                    ClashApiClient.closeAllConnections()
                    connections = ClashApiClient.fetchConnections()
                }
            },
        )
    }

    if (confirmResetConfig) {
        ProxyConfirmDialog(
            title = "重置路由配置模板",
            text = "将恢复内置 Surfing 路由规则模板，但会保留你的订阅链接、分应用名单及入站模式设置。",
            confirmLabel = "确认重置",
            onDismiss = { confirmResetConfig = false },
            onConfirm = {
                confirmResetConfig = false
                runBusyAction("配置模板已重置") { requireBoxOk(control.execute("box-reset-config")) }
            },
        )
    }
}

private fun ruleModeLabel(mode: String): String = when (mode.lowercase()) {
    "global" -> "全局"
    "direct" -> "直连"
    else -> "规则"
}

@Composable
private fun ProxySectionTabs(selected: ProxySection, onSelect: (ProxySection) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val isMiuix = LocalThemeSettings.current.value.style == UiStyle.MIUIX
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(if (isMiuix) colors.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .padding(4.dp),
    ) {
        val tabWidth = maxWidth / ProxySection.entries.size
        val indicatorOffset by animateDpAsState(
            tabWidth * selected.ordinal,
            tween(240, easing = FastOutSlowInEasing),
            label = "proxy section indicator",
        )
        Box(
            Modifier.offset(x = indicatorOffset).width(tabWidth).height(38.dp)
                .background(if (isMiuix) colors.primaryContainer else MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
        )
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            ProxySection.entries.forEach { sec ->
                val color by animateColorAsState(
                    if (isMiuix) {
                        if (sec == selected) colors.onPrimaryContainer else colors.onSurface
                    } else {
                        if (sec == selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    },
                    label = "proxy section text",
                )
                Box(
                    Modifier.weight(1f).height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(sec == selected, role = Role.Tab, onClick = { onSelect(sec) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(sec.label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ProxyHeroCard(
    status: BoxStatus,
    runtime: ProxyRuntimeSnapshot?,
    uptimeStartElapsedMs: Long?,
    tickingUptime: Boolean,
    busy: Boolean,
    onToggleRun: () -> Unit,
    onRestart: () -> Unit,
    onReload: () -> Unit,
    onSwitchRuleMode: (String) -> Unit,
) {
    val okColor = Color(0xFF2E9E5B)
    ProxyCard(title = "") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (status.running) okColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.NearMe,
                    null,
                    tint = if (status.running) okColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (status.running) "代理运行中" else "代理已停止",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (status.running) okColor else MaterialTheme.colorScheme.onSurface,
                )
                ProxyUptimeSubtitle(
                    coreVersion = status.coreVersion,
                    running = status.running,
                    rawUptime = status.uptime,
                    uptimeStartElapsedMs = uptimeStartElapsedMs,
                    ticking = tickingUptime,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(status.effectiveMethod, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (status.ipv6) "IPv6 ON" else "IPv6 OFF",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onToggleRun,
                enabled = !busy,
                modifier = Modifier.weight(1f),
                colors = if (status.running) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                } else ButtonDefaults.buttonColors(),
            ) {
                Text(if (status.running) "停止" else "启动")
            }
            OutlinedButton(onClick = onRestart, enabled = !busy && status.running, modifier = Modifier.weight(1f)) {
                Text("重启")
            }
            OutlinedButton(onClick = onReload, enabled = !busy && status.running, modifier = Modifier.weight(1f)) {
                Text("重载")
            }
        }

        if (status.running) {
            val currentMode = runtime?.mode ?: "rule"
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val modes = listOf("rule" to "规则分流", "global" to "全局代理", "direct" to "全局直连")
                modes.forEachIndexed { idx, (key, label) ->
                    SegmentedButton(
                        selected = currentMode == key,
                        onClick = { if (currentMode != key) onSwitchRuleMode(key) },
                        enabled = !busy,
                        shape = SegmentedButtonDefaults.itemShape(idx, modes.size),
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ProxyUptimeSubtitle(
    coreVersion: String,
    running: Boolean,
    rawUptime: String,
    uptimeStartElapsedMs: Long?,
    ticking: Boolean,
) {
    var displayedUptime by remember(running, rawUptime, uptimeStartElapsedMs) {
        mutableStateOf(
            if (running && uptimeStartElapsedMs != null) {
                formatEtimeSeconds((SystemClock.elapsedRealtime() - uptimeStartElapsedMs).coerceAtLeast(0L) / 1_000L)
            } else {
                rawUptime
            }
        )
    }
    LaunchedEffect(ticking, running, uptimeStartElapsedMs) {
        val startMs = uptimeStartElapsedMs
        if (!ticking || !running || startMs == null) return@LaunchedEffect
        while (true) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
            val nextText = formatEtimeSeconds(elapsedMs / 1_000L)
            if (displayedUptime != nextText) displayedUptime = nextText
            val waitMs = (1_000L - (elapsedMs % 1_000L)).coerceAtLeast(16L)
            delay(waitMs)
        }
    }
    val subtitle = if (running && displayedUptime.isNotBlank()) {
        "Mihomo $coreVersion · 运行 $displayedUptime"
    } else {
        "Mihomo $coreVersion"
    }
    Text(
        subtitle,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun QuickJumpCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    subtitle,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ProxyLatencyCard(
    latencies: Map<String, Int>,
    testing: Boolean,
    onTest: () -> Unit,
) {
    ProxyCard("") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("连通延迟", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onTest, enabled = !testing) {
                Icon(Icons.Rounded.Speed, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (testing) "测速中…" else "一键测速")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Huawei", "Cloudflare", "Google", "GitHub").forEach { site ->
                val ms = latencies[site] ?: 0
                Surface(
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Column(
                        Modifier.padding(vertical = 10.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(site, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        Text(
                            delayLabel(ms),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = delayColor(ms, MaterialTheme.colorScheme.onSurfaceVariant),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyTrafficCard(
    traffic: ProxyTrafficSnapshot,
    upHistory: List<Float>,
    downHistory: List<Float>,
    rssKb: Long,
    onOpenConnections: () -> Unit,
) {
    ProxyCard("") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("实时流量与连接", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onOpenConnections) {
                Text("连接 ${traffic.activeConnections}")
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpeedSparkCard(
                label = "上传",
                speed = formatSpeed(traffic.upSpeedBytes),
                total = formatBytes(traffic.upTotalBytes),
                points = upHistory,
                color = Color(0xFF3B82F6),
                modifier = Modifier.weight(1f),
            )
            SpeedSparkCard(
                label = "下载",
                speed = formatSpeed(traffic.downSpeedBytes),
                total = formatBytes(traffic.downTotalBytes),
                points = downHistory,
                color = Color(0xFF8B5CF6),
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("活跃连接：${traffic.activeConnections}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val memText = if (traffic.memoryBytes > 0L) formatBytes(traffic.memoryBytes)
            else if (rssKb > 0L) formatBytes(rssKb * 1024L) else "—"
            Text("内核内存：$memText", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpeedSparkCard(
    label: String,
    speed: String,
    total: String,
    points: List<Float>,
    color: Color,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(total, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(speed, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Canvas(Modifier.fillMaxWidth().height(30.dp)) {
                val data = if (points.size >= 2) points else listOf(0f, 0f)
                val maxVal = (data.maxOrNull() ?: 1f).coerceAtLeast(1024f)
                val stepX = size.width / (data.size - 1).coerceAtLeast(1)
                val strokePath = Path()
                val fillPath = Path()
                data.forEachIndexed { i, v ->
                    val x = i * stepX
                    val y = size.height - (v / maxVal).coerceIn(0f, 1f) * (size.height - 4f) - 2f
                    if (i == 0) {
                        strokePath.moveTo(x, y)
                        fillPath.moveTo(x, size.height)
                        fillPath.lineTo(x, y)
                    } else {
                        strokePath.lineTo(x, y)
                        fillPath.lineTo(x, y)
                    }
                }
                fillPath.lineTo(size.width, size.height)
                fillPath.close()
                drawPath(
                    fillPath,
                    brush = Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)),
                )
                drawPath(strokePath, color = color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
private fun ProviderSummaryRow(
    provider: ProxyProviderInfo,
    busy: Boolean,
    onUpdate: () -> Unit,
    onHealthCheck: () -> Unit,
) {
    val used = (provider.upload + provider.download).coerceAtLeast(0L)
    val ratio = if (provider.total > 0L) (used.toDouble() / provider.total.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(10.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${provider.name} · ${provider.count} 节点", style = MaterialTheme.typography.titleSmall)
                    if (provider.total > 0L) {
                        Text(
                            "已用 ${formatBytes(used)} / ${formatBytes(provider.total)} · 到期 ${formatExpireDate(provider.expire)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onHealthCheck, enabled = !busy) { Icon(Icons.Rounded.Speed, "测速", Modifier.size(18.dp)) }
                IconButton(onClick = onUpdate, enabled = !busy) { Icon(Icons.Rounded.Sync, "更新", Modifier.size(18.dp)) }
            }
            if (provider.total > 0L) {
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                )
            }
        }
    }
}

@Composable
private fun ProxyNodeTile(
    name: String,
    info: ProxyNodeInfo?,
    delayMs: Int,
    selected: Boolean,
    canSelect: Boolean,
    modifier: Modifier,
    onSelect: () -> Unit,
    onTestSingle: () -> Unit,
) {
    val border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
    val bg = if (selected) {
        blockContainerColor(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
    } else {
        blockContainerColor(MaterialTheme.colorScheme.surfaceContainer)
    }
    Card(
        modifier = modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onSelect),
        border = border,
        colors = CardDefaults.cardColors(containerColor = bg),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val typeTag = buildString {
                    append(info?.type?.ifBlank { "Node" } ?: "Node")
                    if (info?.udp == true) append(" · UDP")
                    if (!canSelect && selected) append(" · 自动")
                }
                Text(
                    typeTag,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (delayMs == 0) "测速" else delayLabel(delayMs),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = delayColor(delayMs, MaterialTheme.colorScheme.onSurfaceVariant),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onTestSingle).padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ProxyConnectionCard(item: ProxyConnectionItem, onClose: () -> Unit) {
    Surface(
        color = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${item.host}${if (item.port.isNotBlank()) ":${item.port}" else ""}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(6.dp)) {
                    Text(item.network.ifBlank { "NET" }, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.Close, "断开连接", Modifier.size(16.dp))
                }
            }
            if (item.chains.isNotEmpty()) {
                Text(
                    item.chains.joinToString(" → "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = buildList {
                if (item.process.isNotBlank()) add(item.process)
                if (item.rule.isNotBlank()) {
                    add(if (item.rulePayload.isNotBlank()) "${item.rule}(${item.rulePayload})" else item.rule)
                }
                add("↑ ${formatBytes(item.upload)}  ↓ ${formatBytes(item.download)}")
            }.joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ProxyCard(
    title: String,
    subtitle: String = "",
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Card(colors = CardDefaults.cardColors(containerColor = blockContainerColor(MaterialTheme.colorScheme.surfaceContainer))) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content?.invoke(this)
        }
    }
}

@Composable
private fun ProxySwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun ProxyConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (LocalThemeSettings.current.value.style == UiStyle.MIUIX) {
        WindowDialog(show = true, title = title, summary = text, onDismissRequest = onDismiss) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                MiuixTextButton("取消", onClick = onDismiss)
                MiuixTextButton(confirmLabel, onClick = onConfirm, colors = MiuixButtonDefaults.textButtonColorsPrimary())
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        )
    }
}

@Suppress("DEPRECATION")
private fun loadProxyInstalledApps(context: Context, profiles: String): List<ProxyAppItem> {
    val pm = context.packageManager
    val local = pm.getInstalledApplications(0).associateBy { it.packageName }
    val systemKeys = profiles.lineSequence().filter { it.startsWith("sys ") }.map { it.removePrefix("sys ") }.toSet()
    val identities = local.values.map { it.uid to it.packageName } + profiles.lineSequence().map { it.removePrefix("sys ") }.mapNotNull {
        val id = it.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
        id to it.substringAfter(':')
    }.toList()
    return identities.distinct().filter { it.first % 100000 in 10000..19999 }.map { (uid, pkg) ->
        val info = local[pkg]
        ProxyAppItem(
            uid = uid,
            userId = uid / 100000,
            pkg = pkg,
            label = info?.let { pm.getApplicationLabel(it).toString() } ?: pkg,
            system = "$uid:$pkg" in systemKeys || (info != null && (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0),
        )
    }.sortedBy { it.label.lowercase() }
}

@Composable
private fun UsageChart(active: Boolean, running: Boolean, control: ModuleControlClient) {
    var window by rememberSaveable { mutableIntStateOf(0) }
    var records by remember { mutableStateOf<List<String>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(active, running) {
        if (!active) return@LaunchedEffect
        do {
            val response = withContext(Dispatchers.IO) { runCatching { control.execute("box-history") }.getOrNull() }
            if (response?.code == 0) {
                records = response.output.lines()
                problem = null
            } else problem = if (response?.code == 64) "请在插件市场更新至 1.0.1" else "暂时无法读取流量记录"
            if (!running) break
            delay(60_000)
        } while (true)
    }
    val count = listOf(24, 7, 30)[window]
    val buckets = remember(records, window) {
        val result = List(count) { LongArray(3) }
        for (line in records.orEmpty()) {
            val cells = line.trim().split(" ")
            if (cells.size != 4 || cells[0].substringBefore(":").toIntOrNull() != window + 1) continue
            val age = cells[0].substringAfter(":").toIntOrNull() ?: continue
            if (age in 0 until count) for (i in 0..2) result[count - age - 1][i] = cells[i+1].toLongOrNull() ?: 0
        }
        result
    }
    val up = buckets.sumOf { it[0] }
    val down = buckets.sumOf { it[1] }
    val seconds = buckets.sumOf { it[2] }
    val upload = Color(0xFF16A085)
    val download = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)
    fun volume(bytes: Long) = if (bytes >= 10_000_000L) String.format(Locale.ROOT, "%.2f GB", bytes / 1e9) else formatBytes(bytes)
    ProxyCard("代理流量") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("近24小时", "近7天", "近30天").forEachIndexed { i, label ->
                FilterChip(window == i, { window = i }, { Text(label) })
            }
        }
        if (problem != null || records == null) {
            Text(problem ?: "正在读取流量记录")
        } else {
            Text(volume(up + down), style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("↑ 上传 " + volume(up), color = upload, style = MaterialTheme.typography.bodySmall)
                Text("↓ 下载 " + volume(down), color = download, style = MaterialTheme.typography.bodySmall)
            }
            val peak = buckets.maxOf { it[0] + it[1] }.coerceAtLeast(1)
            Canvas(Modifier.fillMaxWidth().height(96.dp)) {
                val step = size.width / count
                val width = step * .68f
                buckets.forEachIndexed { i, row ->
                    val x = step * (i + .16f)
                    val h = size.height * row[1] / peak
                    val u = size.height * row[0] / peak
                    drawRect(track, Offset(x, 0f), androidx.compose.ui.geometry.Size(width, size.height))
                    drawRect(download, Offset(x, size.height - h), androidx.compose.ui.geometry.Size(width, h))
                    drawRect(upload, Offset(x, (size.height - h - u).coerceAtLeast(0f)), androidx.compose.ui.geometry.Size(width, u))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if (window == 0) "24 小时前" else "$count 天前", style = MaterialTheme.typography.labelSmall)
                Text(if (window == 0) "每柱 1 小时" else "每柱 24 小时", style = MaterialTheme.typography.labelSmall)
                Text("现在", style = MaterialTheme.typography.labelSmall)
            }
            Text("累计运行 %d 小时 %02d 分 · Mihomo 处理量（含直连）".format(seconds / 3600, seconds / 60 % 60),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
