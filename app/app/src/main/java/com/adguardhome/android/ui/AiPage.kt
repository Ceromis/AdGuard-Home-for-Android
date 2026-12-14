package com.adguardhome.android.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

internal class AiSession(app: Application) : AndroidViewModel(app) {
    var prompt by mutableStateOf("")
    var channel by mutableStateOf<AiChannel?>(null)
        private set
    var loading by mutableStateOf(true)
    var channelNotice by mutableStateOf("")
    init {
        viewModelScope.launch {
            try { channel = withContext(Dispatchers.IO) { AiChannel.load(app) } }
            catch (_: Exception) { channelNotice = "无法读取已保存的渠道，请重新配置。" }
            finally { loading = false }
        }
    }
    fun configure(next: AiChannel?) {
        loading = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (next == null) AiChannel.clear(getApplication()) else next.save(getApplication())
                }
                channel = next
                channelNotice = if (next == null) "已清除渠道，仅在本机分析。" else "渠道已保存。"
            } catch (_: Exception) { channelNotice = "保存失败，当前使用的渠道未更改。" }
            finally { loading = false }
        }
    }
    var capture by mutableStateOf(false)
    var repair by mutableStateOf(true)
    var progress by mutableStateOf("")
    var report by mutableStateOf("")
    var location by mutableStateOf("")
    private var task: Job? = null
    fun stop() {
        task?.cancel()
        progress = "正在停止…"
    }
    fun start() {
        if (loading || task?.isActive == true) return
        report = ""
        location = ""
        progress = "准备中…"
        val request = prompt.trim().ifEmpty { if (capture) "抓取广告规则" else "排查模块故障" }
        val work = Investigation(request,capture,!capture && repair,channel)
        task = viewModelScope.launch {
            try {
                report = withContext(Dispatchers.IO) {
                    work.run { withContext(Dispatchers.Main) { progress = it } }
                }
                progress = "保存报告…"
                location = withContext(Dispatchers.IO) { writeReport(getApplication(), report) }
            } catch (e: CancellationException) {
                location = "任务已停止，已执行的修复会保留。"
                throw e
            } catch (e: Exception) {
                location = if (report.isEmpty()) "采集失败，请检查模块。" else "保存失败，请检查存储权限和空间。可长按复制报告。"
            } finally { progress = "" }
        }
    }
}

@Composable
internal fun AiPage() {
    val owner = LocalActivity.current as ViewModelStoreOwner
    val session = remember(owner) { ViewModelProvider(owner)[AiSession::class.java] }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) session.start() else session.location = "保存复现报告需要下载目录写入权限。"
    }
    val activity = LocalActivity.current
    val list = rememberLazyListState()
    val busy = session.progress.isNotEmpty()
    var expand by remember { mutableStateOf(false) }
    if (expand) ChannelDialog(session.channel,{ expand=false }) {
        expand=false
        session.configure(it)
    }
    val top = if (LocalThemeSettings.current.value.style == UiStyle.MIUIX)
        60.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding() else 12.dp
    LaunchedEffect(session.report,session.location) {
        if (session.report.isNotEmpty() || session.location.isNotEmpty()) list.scrollToItem(1)
    }
    LazyColumn(Modifier.fillMaxSize().imePadding().navigationBarsPadding(), state = list,
        contentPadding = PaddingValues(start=14.dp,end=14.dp,top=top,bottom=28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(Modifier.fillMaxWidth(), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        listOf("故障排查","抓取规则").forEachIndexed { i, label ->
                            FilterChip(session.capture == (i==1), { session.capture = i==1 }, { Text(label) }, enabled=!busy)
                        }
                    }
                    Text(if (session.capture) "开始后切到目标应用复现广告。20 秒后自动分析新查询，生成候选规则，保留原配置。"
                        else "检查模块、DNS 记录和日志。可自动补齐缓存、校准管理端口、恢复意外停止的服务。")
                    if (!session.capture) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("自动修复",Modifier.weight(1f))
                        Switch(session.repair,{ session.repair = it },enabled=!busy)
                    }
                    OutlinedTextField(session.prompt,{ session.prompt=it.take(1500) },Modifier.fillMaxWidth(),
                        enabled=!busy,label={ Text("描述你的需求") },minLines=2,maxLines=5)
                    TextButton({ expand=true },enabled=!busy && !session.loading) {
                        Text(session.channel?.let { "模型渠道 · ${it.host} / ${it.model}" } ?: "本机分析 · 配置模型渠道")
                    }
                    if (session.channelNotice.isNotBlank()) Text(session.channelNotice,style=MaterialTheme.typography.bodySmall)
                    Text("报告保存在公开的 Download/AdGReport，可能包含域名和需求，请勿输入密码。",style=MaterialTheme.typography.bodySmall)
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(session.progress)
                        OutlinedButton({ session.stop() },enabled=session.progress!="正在停止…") { Text("停止") }
                    } else Button({
                        if (Build.VERSION.SDK_INT < 29 && activity?.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        else session.start()
                    },Modifier.fillMaxWidth(),enabled=!session.loading) { Text(if (session.capture) "开始抓取" else "开始排查") }
                }
            }
        }
        item {
            if (session.location.isNotEmpty() || session.report.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text(session.location,style=MaterialTheme.typography.labelLarge)
                        Text(session.report)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelDialog(saved: AiChannel?, close: () -> Unit, apply: (AiChannel?) -> Unit) {
    var address by remember { mutableStateOf(saved?.address ?: DEFAULT_API) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(saved?.model ?: DEFAULT_MODEL) }
    var reuse by remember { mutableStateOf(saved != null) }
    var notice by remember { mutableStateOf("") }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var fetching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun candidate(listOnly: Boolean): AiChannel? {
        val id = model.trim().ifEmpty { if (listOnly) DEFAULT_MODEL else "" }
        return try {
            if (reuse && saved != null && saved.address == address && key.isBlank()) saved.withModel(id)
            else AiChannel(address.trim(),key.trim(),id)
        } catch (_: Exception) {
            notice = "请检查 HTTPS 地址、API Key 和模型 ID。地址不能含账号、查询参数或片段。"
            null
        }
    }
    AlertDialog(onDismissRequest=close, title={ Text("模型渠道") }, text={
        LazyColumn(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item { Text("填写 OpenAI 兼容基础地址（含所需的 /v1），或以 /chat/completions、/responses、/messages 结尾的完整接口。仅本机允许 HTTP。",style=MaterialTheme.typography.bodySmall) }
            item { OutlinedTextField(address,{
                if (it != address) {
                    address=it.trim()
                    key=""
                    reuse=false
                    models=emptyList()
                    notice="已更改地址，请重新输入密钥。"
                }
            },Modifier.fillMaxWidth(),enabled=!fetching,singleLine=true,label={ Text("API 地址") }) }
            item { OutlinedTextField(key,{
                key=it.trim()
                models=emptyList()
                notice=""
            },Modifier.fillMaxWidth(),enabled=!fetching,singleLine=true,label={ Text(if (reuse) "API Key（留空沿用）" else "API Key") },
                visualTransformation=PasswordVisualTransformation()) }
            item { OutlinedTextField(model,{ model=it; notice="" },Modifier.fillMaxWidth(),enabled=!fetching,
                singleLine=true,label={ Text("模型 ID") }) }
            item {
                TextButton(enabled=!fetching,onClick={
                    val client = candidate(true) ?: return@TextButton
                    fetching=true
                    notice=""
                    scope.launch {
                        try {
                            models=withContext(Dispatchers.IO) { client.models() }
                            notice=if (models.isEmpty()) "没有返回模型，请手填 ID。" else "找到 ${models.size} 个模型，点击选择。"
                        } catch (e: Exception) {
                            notice=if (e is ModelError) "HTTP ${e.code}，请检查地址和密钥。也可手填 ID。" else "无法读取模型列表，可手动填写模型 ID。"
                        } finally { fetching=false }
                    }
                }) { Text(if (fetching) "正在读取…" else "获取模型列表") }
                if (notice.isNotBlank()) Text(notice,style=MaterialTheme.typography.bodySmall)
            }
            val options = models
            items(options.size) { index ->
                TextButton({ model=options[index]; models=emptyList(); notice="已选择 $model" }) { Text(options[index]) }
            }
            item { Text("获取列表会向填写的地址发送密钥。保存后，排查和抓取会向该服务发送需求、诊断摘要及采样域名，可能产生费用。密钥加密保存在本机。",style=MaterialTheme.typography.bodySmall) }
            item {
                TextButton({
                    address=DEFAULT_API
                    model=DEFAULT_MODEL
                    key=""
                    reuse=false
                    models=emptyList()
                    notice="请输入 DeepSeek API Key。"
                },enabled=!fetching) { Text("填入 DeepSeek 默认值") }
                TextButton({ apply(null) },enabled=!fetching) { Text("清除配置，改用本机分析") }
            }
        }
    },confirmButton={ TextButton({ candidate(false)?.let(apply) },enabled=!fetching) { Text("保存并启用") } },
        dismissButton={ TextButton(close) { Text("取消") } })
}
