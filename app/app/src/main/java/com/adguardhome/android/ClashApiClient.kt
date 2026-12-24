package com.adguardhome.android

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ProxyNodeInfo(
    val name: String,
    val type: String,
    val udp: Boolean,
    val delayMs: Int,
)

data class ProxyGroupInfo(
    val name: String,
    val type: String,
    val now: String,
    val all: List<String>,
    val udp: Boolean,
)

data class ProxyProviderInfo(
    val members: Set<String>,
    val name: String,
    val count: Int,
    val updatedAt: String,
    val upload: Long,
    val download: Long,
    val total: Long,
    val expire: Long,
)

data class ProxyRuleInfo(
    val type: String,
    val payload: String,
    val proxy: String,
)

data class ProxyRuleProviderInfo(
    val name: String,
    val behavior: String,
    val format: String,
    val vehicleType: String,
    val ruleCount: Int,
    val updatedAt: String,
)

data class ProxyConnectionItem(
    val id: String,
    val host: String,
    val port: String,
    val network: String,
    val type: String,
    val process: String,
    val rule: String,
    val rulePayload: String,
    val chains: List<String>,
    val upload: Long,
    val download: Long,
    val start: String,
)

data class ProxyConnectionsSnapshot(
    val activeCount: Int,
    val uploadTotal: Long,
    val downloadTotal: Long,
    val memoryBytes: Long,
    val items: List<ProxyConnectionItem>,
)

data class ProxyTrafficSnapshot(
    val upSpeedBytes: Long,
    val downSpeedBytes: Long,
    val upTotalBytes: Long,
    val downTotalBytes: Long,
    val activeConnections: Int,
    val memoryBytes: Long,
)

data class ProxyRuntimeSnapshot(
    val mode: String,
    val groups: List<ProxyGroupInfo>,
    val nodes: Map<String, ProxyNodeInfo>,
    val providers: List<ProxyProviderInfo>,
    val automaticNode: String? = null,
)

/**
 * Clash/Mihomo REST client communicating over the authenticated local control bridge
 * (AGHCTL/1 box-api -> AF_UNIX /data/adb/agh/proxy/run/mihomo.sock).
 * Zero TCP controller port is exposed or occupied.
 */
object ClashApiClient {
    const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
    const val AUTO = "自动选择"
    private const val MANUAL = "手动节点"

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun getVersion(): String {
        val obj = requestJson("GET", "/version")
        return obj.optString("version", "")
    }

    fun getMode(): String {
        val obj = requestJson("GET", "/configs")
        return obj.optString("mode", "rule").lowercase()
    }

    fun setMode(mode: String) {
        val clean = when (mode.lowercase()) {
            "global" -> "global"
            "direct" -> "direct"
            else -> "rule"
        }
        if (clean == "global") {
            val main = groupNow(MANUAL)
            if (main == "DIRECT" || main.contains("本机·本地直连")) {
                throw IOException("请先选择代理节点")
            }
            selectProxy("GLOBAL", MANUAL)
        }
        requestJson("PATCH", "/configs", JSONObject().put("mode", clean))
    }

    private fun groupNow(group: String) =
        requestJson("GET", "/proxies/" + encodeSegment(group)).getString("now")

    fun chooseNode(node: String) {
        selectProxy(MANUAL, node)
        if (getMode() == "global") selectProxy("GLOBAL", MANUAL)
    }

    fun fetchRuntime(): ProxyRuntimeSnapshot {
        val mode = runCatching { getMode() }.getOrDefault("rule")
        val proxiesResp = requestJson("GET", "/proxies")
        val rawProxies = proxiesResp.optJSONObject("proxies") ?: JSONObject()

        val groups = mutableListOf<ProxyGroupInfo>()
        val nodes = LinkedHashMap<String, ProxyNodeInfo>()
        val keys = rawProxies.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val item = rawProxies.optJSONObject(name) ?: continue
            val type = item.optString("type", "")
            val udp = item.optBoolean("udp", false)
            val delay = latestDelay(item.optJSONArray("history"))
            nodes[name] = ProxyNodeInfo(name = name, type = type, udp = udp, delayMs = delay)
            val allArr = item.optJSONArray("all")
            if (allArr != null && name == MANUAL && type == "Selector") {
                val members = List(allArr.length()) { allArr.optString(it) }.filter(String::isNotBlank)
                groups.add(
                    ProxyGroupInfo(
                        name = name,
                        type = type,
                        now = item.optString("now", ""),
                        all = members,
                        udp = udp,
                    )
                )
            }
        }
        val providers = mutableListOf<ProxyProviderInfo>()
        runCatching {
            val provResp = requestJson("GET", "/providers/proxies")
            val rawProv = provResp.optJSONObject("providers") ?: JSONObject()
            val pKeys = rawProv.keys()
            while (pKeys.hasNext()) {
                val pName = pKeys.next()
                if (pName.equals("default", ignoreCase = true)) continue
                val pObj = rawProv.optJSONObject(pName) ?: continue
                if (!pObj.optString("vehicleType", "").equals("HTTP", ignoreCase = true)) continue
                val pProxies = pObj.optJSONArray("proxies")
                val info = pObj.optJSONObject("subscriptionInfo")
                providers.add(
                    ProxyProviderInfo(
                        name = pName,
                        members = buildSet {
                            if (pProxies != null) for (i in 0 until pProxies.length()) {
                                pProxies.optJSONObject(i)?.optString("name")?.let { add(it) }
                            }
                        },
                        count = pProxies?.length() ?: 0,
                        updatedAt = pObj.optString("updatedAt", ""),
                        upload = info?.optLong("Upload", 0L) ?: 0L,
                        download = info?.optLong("Download", 0L) ?: 0L,
                        total = info?.optLong("Total", 0L) ?: 0L,
                        expire = info?.optLong("Expire", 0L) ?: 0L,
                    )
                )
            }
            providers.sortBy { it.name }
        }
        val automatic = rawProxies.optJSONObject(AUTO)?.takeIf {
            it.optString("type").equals("URLTest", ignoreCase = true) && groups.any { group -> AUTO in group.all }
        }?.optString("now")
        return ProxyRuntimeSnapshot(mode, groups, nodes, providers, automatic)
    }

    fun selectProxy(group: String, node: String) {
        requestJson("PUT", "/proxies/" + encodeSegment(group), JSONObject().put("name", node))
        if (groupNow(group) != node) throw IOException("节点切换未生效，请刷新节点列表")
    }

    fun testNodeDelay(node: String, provider: String?, testUrl: String = DEFAULT_TEST_URL, timeoutMs: Int = 5000): Int {
        val query = "?timeout=$timeoutMs&url=" + URLEncoder.encode(testUrl, "UTF-8")
        val target = encodeSegment(node)
        // A provider member need not exist in the global /proxies map.
        val path = if (provider != null) {
            "/providers/proxies/" + encodeSegment(provider) + "/$target/healthcheck"
        } else "/proxies/$target/delay"
        val ms = requestJson("GET", path + query).optInt("delay", 0)
        if (ms <= 0) throw IOException("节点未返回有效延迟")
        return ms
    }

    fun testGroupDelay(group: String, testUrl: String = DEFAULT_TEST_URL, timeoutMs: Int = 5000): Map<String, Int> {
        val path = "/group/" + encodeSegment(group) +
            "/delay?timeout=$timeoutMs&url=" + URLEncoder.encode(testUrl, "UTF-8")
        val obj = requestJson("GET", path)
        val out = LinkedHashMap<String, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            out[k] = obj.optInt(k, -1)
        }
        return out
    }

    fun updateProvider(providerName: String) {
        requestJson("PUT", "/providers/proxies/" + encodeSegment(providerName))
    }

    fun healthCheckProvider(providerName: String) {
        requestJson("GET", "/providers/proxies/" + encodeSegment(providerName) + "/healthcheck")
    }

    fun fetchRules(): List<ProxyRuleInfo> {
        val obj = requestJson("GET", "/rules")
        val arr = obj.optJSONArray("rules") ?: return emptyList()
        return List(arr.length()) { idx ->
            val r = arr.optJSONObject(idx) ?: return@List null
            ProxyRuleInfo(
                type = r.optString("type", ""),
                payload = r.optString("payload", ""),
                proxy = r.optString("proxy", ""),
            )
        }.filterNotNull()
    }

    fun fetchRuleProviders(): List<ProxyRuleProviderInfo> {
        val obj = requestJson("GET", "/providers/rules")
        val raw = obj.optJSONObject("providers") ?: return emptyList()
        val list = mutableListOf<ProxyRuleProviderInfo>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val item = raw.optJSONObject(name) ?: continue
            list.add(
                ProxyRuleProviderInfo(
                    name = name,
                    behavior = item.optString("behavior", ""),
                    format = item.optString("format", ""),
                    vehicleType = item.optString("vehicleType", ""),
                    ruleCount = item.optInt("ruleCount", 0),
                    updatedAt = item.optString("updatedAt", ""),
                )
            )
        }
        list.sortBy { it.name }
        return list
    }

    fun updateRuleProvider(name: String) {
        requestJson("PUT", "/providers/rules/" + encodeSegment(name))
    }

    fun fetchConnections(): ProxyConnectionsSnapshot {
        val obj = requestJson("GET", "/connections")
        val upTotal = obj.optLong("uploadTotal", 0L)
        val downTotal = obj.optLong("downloadTotal", 0L)
        val memory = obj.optLong("memory", 0L)
        val arr = obj.optJSONArray("connections") ?: JSONArray()
        val items = ArrayList<ProxyConnectionItem>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val meta = c.optJSONObject("metadata") ?: JSONObject()
            val host = meta.optString("host").ifBlank { meta.optString("destinationIP", "未知主机") }
            val chainsArr = c.optJSONArray("chains")
            val chains = if (chainsArr != null) {
                List(chainsArr.length()) { chainsArr.optString(it) }.filter(String::isNotBlank).reversed()
            } else emptyList()
            items.add(
                ProxyConnectionItem(
                    id = c.optString("id", ""),
                    host = host,
                    port = meta.optString("destinationPort", ""),
                    network = meta.optString("network", "").uppercase(),
                    type = meta.optString("type", ""),
                    process = meta.optString("process", ""),
                    rule = c.optString("rule", ""),
                    rulePayload = c.optString("rulePayload", ""),
                    chains = chains,
                    upload = c.optLong("upload", 0L),
                    download = c.optLong("download", 0L),
                    start = c.optString("start", ""),
                )
            )
        }
        return ProxyConnectionsSnapshot(
            activeCount = items.size,
            uploadTotal = upTotal,
            downloadTotal = downTotal,
            memoryBytes = memory,
            items = items,
        )
    }

    fun closeConnection(id: String) {
        if (id.isBlank()) return
        requestJson("DELETE", "/connections/" + encodeSegment(id))
    }

    fun closeAllConnections() {
        requestJson("DELETE", "/connections")
    }

    fun flushFakeIpCache() {
        requestJson("POST", "/cache/fakeip/flush")
    }

    fun flushDnsCache() {
        requestJson("POST", "/cache/dns/flush")
    }

    fun fetchTrafficSnapshot(): ProxyTrafficSnapshot {
        val conn = runCatching { fetchConnections() }.getOrNull()
        val trafficObj = runCatching { requestJson("GET", "/traffic") }.getOrNull()
        val memBytes = conn?.memoryBytes?.takeIf { it > 0L }
            ?: runCatching { requestJson("GET", "/memory").optLong("inuse", 0L) }.getOrDefault(0L)
        return ProxyTrafficSnapshot(
            upSpeedBytes = trafficObj?.optLong("up", 0L) ?: 0L,
            downSpeedBytes = trafficObj?.optLong("down", 0L) ?: 0L,
            upTotalBytes = conn?.uploadTotal ?: 0L,
            downTotalBytes = conn?.downloadTotal ?: 0L,
            activeConnections = conn?.activeCount ?: 0,
            memoryBytes = memBytes,
        )
    }

    fun probeEndpointLatency(targetUrl: String, timeoutMs: Int = 4000): Int {
        var conn: HttpURLConnection? = null
        return try {
            val start = System.nanoTime()
            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).toInt().coerceAtLeast(1)
            if (code in 200..399) elapsedMs else -1
        } catch (_: Throwable) {
            -1
        } finally {
            conn?.disconnect()
        }
    }

    private fun latestDelay(history: JSONArray?): Int {
        if (history == null || history.length() == 0) return 0
        val last = history.optJSONObject(history.length() - 1) ?: return 0
        return last.optInt("delay", 0)
    }

    private fun requestJson(method: String, path: String, body: JSONObject? = null): JSONObject {
        val rawSpec = buildString {
            append(method)
            append('\n')
            append(path)
            if (body != null) {
                append('\n')
                append(body.toString())
            }
        }
        val encoded = Base64.encodeToString(rawSpec.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val result = ModuleControlClient().execute("box-api", encoded)
        if (result.code == 69) {
            throw IOException("内置代理尚未运行或控制通道未就绪")
        }
        if (result.code != 0) {
            throw IOException(result.output.trim().ifBlank { "代理接口调用失败（状态码 ${result.code}）" })
        }
        val nl = result.output.indexOf('\n')
        val statusStr = (if (nl >= 0) result.output.substring(0, nl) else result.output).trim()
        val httpCode = statusStr.toIntOrNull()
            ?: throw IOException("代理接口返回了无效状态码：$statusStr")
        val payload = if (nl >= 0) result.output.substring(nl + 1).trim() else ""
        if (httpCode !in 200..299) {
            throw IOException("Mihomo API HTTP $httpCode${if (payload.isEmpty()) "" else ": $payload"}")
        }
        return if (payload.startsWith("{")) JSONObject(payload) else JSONObject()
    }
}
