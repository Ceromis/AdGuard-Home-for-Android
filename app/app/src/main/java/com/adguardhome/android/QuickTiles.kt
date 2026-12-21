package com.adguardhome.android

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.*
import org.json.JSONObject

class ProtectionTile : ManagerTile(false)
class ProxyTile : ManagerTile(true)

abstract class ManagerTile(private val proxy: Boolean) : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null
    private var changing = false

    override fun onStartListening() {
        super.onStartListening()
        if (!changing) update(false)
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { update(true) } else update(true)
    }

    private fun update(toggle: Boolean) {
        if (changing) return
        task?.cancel()
        changing = toggle
        task = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bridge = ModuleControlClient()
                    fun command(name: String): String {
                        val response = bridge.execute(name)
                        check(response.code == 0) { "请检查模块运行状态" }
                        return response.output.trim()
                    }
                    if (proxy) {
                        check(command("plugin-status") == "ready") { "请先安装代理插件" }
                        fun running(): Boolean = when (command("box-status").lines().firstOrNull { it.startsWith("running=") }) {
                            "running=1" -> true
                            "running=0" -> false
                            else -> error("无法确认代理状态")
                        }
                        val before = running()
                        if (!toggle) before else {
                            command(if (before) "box-stop" else "box-start")
                            running()
                        }
                    } else {
                        check(command("status").startsWith("running")) { "请先启动广告拦截服务" }
                        syncApiPortFromBridge()
                        val api = ApiClient.getInstance()
                        fun enabled() = (api.tryGet("/control/status") ?: api.get("/control/status.json")).getBoolean("protection_enabled")
                        val before = enabled()
                        if (!toggle) before else {
                            api.post("/control/protection", JSONObject().put("enabled", !before).put("duration", 0))
                            val actual = enabled()
                            getSharedPreferences("manager_state", 0).edit().putLong("pause_until", if (actual) 0L else Long.MAX_VALUE).apply()
                            actual
                        }
                    }
                }
            }
            changing = false
            qsTile?.apply {
                state = when (result.getOrNull()) {
                    true -> Tile.STATE_ACTIVE
                    false -> Tile.STATE_INACTIVE
                    null -> Tile.STATE_UNAVAILABLE
                }
                if (android.os.Build.VERSION.SDK_INT >= 29) subtitle = if (result.isFailure) "暂不可用" else null
                updateTile()
            }
            if (toggle && result.isFailure) Toast.makeText(applicationContext, "切换失败，请检查管理器", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
