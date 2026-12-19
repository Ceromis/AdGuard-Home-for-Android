
package com.adguardhome.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.adguardhome.android.ui.ManagerTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

class CoreConsoleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ManagerTheme { CoreConsole(onClose = ::finish) }
        }
    }
}

@Composable
private fun CoreConsole(onClose: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val canEmbed = remember { android.os.Build.VERSION.SDK_INT < 26 || WebView.getCurrentWebViewPackage() != null }
    var port by remember { mutableIntStateOf(0) }
    var loadRequest by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var browserUnavailable by remember { mutableStateOf(false) }

    fun consoleUrl(port: Int) = Uri.parse("http://127.0.0.1:$port/")

    fun openBrowser(uri: Uri) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            browserUnavailable = false
        } catch (_: ActivityNotFoundException) {
            browserUnavailable = true
        }
    }

    LaunchedEffect(loadRequest) {
        loading = true
        failed = false
        syncApiPortFromBridge()
        val currentPort = ApiClient.getInstance().getPort()
        if (!canEmbed) loading = false
        if (port == currentPort && webView != null) {
            webView?.reload()
        } else {
            port = currentPort
        }
    }

    val goBack = {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else onClose()
    }
    BackHandler(onBack = goBack)

    Column(
        Modifier.fillMaxSize().background(colors.background).statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
            Text("核心管理", Modifier.weight(1f), style = MiuixTheme.textStyles.title3)
            IconButton(onClick = { loadRequest++ }, enabled = port != 0 && canEmbed) {
                Icon(Icons.Rounded.Refresh, "刷新")
            }
            IconButton(onClick = { openBrowser(consoleUrl(port)) }, enabled = port != 0) {
                Icon(Icons.Rounded.OpenInBrowser, "在浏览器打开")
            }
        }
        if (browserUnavailable) {
            Text("设备没有可打开此页面的浏览器。", Modifier.padding(horizontal = 16.dp), color = colors.error)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (port != 0 && canEmbed) key(port) {
                val basePort = port
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = {
                        WebView(it).apply {
                            setBackgroundColor(colors.background.toArgb())
                            // AdGuard Home 的本地 WebUI 使用 JavaScript 和 DOM 存储。
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val target = request.url
                                    if (target.scheme == "http" && target.host == "127.0.0.1" && target.port == basePort) {
                                        return false
                                    }
                                    if (request.isForMainFrame && request.hasGesture() && target.scheme in setOf("https", "http")) {
                                        openBrowser(target)
                                    }
                                    return true
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    failed = false
                                    loading = true
                                }

                                override fun onPageCommitVisible(view: WebView, url: String) {
                                    loading = false
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    if (request.isForMainFrame) {
                                        failed = true
                                        loading = false
                                    }
                                }

                                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                    if (request.isForMainFrame) {
                                        failed = true
                                        loading = false
                                    }
                                }
                            }
                            webView = this
                            loadUrl(consoleUrl(basePort).toString())
                        }
                    },
                    onRelease = { view ->
                        if (webView === view) webView = null
                        view.destroy()
                    },
                )
            }
            if (loading || failed || !canEmbed) {
                Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.Center) {
                    if (loading) {
                        CircularProgressIndicator()
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            val message = if (canEmbed) "无法打开核心管理页面，请检查模块是否正在运行。" else
                                "设备没有可用的 Android System WebView。"
                            Text(message, Modifier.padding(horizontal = 20.dp))
                            if (canEmbed) {
                                TextButton("重试", onClick = { loadRequest++ })
                            } else {
                                TextButton("在浏览器打开", onClick = { openBrowser(consoleUrl(port)) }, enabled = port != 0)
                            }
                        }
                    }
                }
            }
        }
    }
}


