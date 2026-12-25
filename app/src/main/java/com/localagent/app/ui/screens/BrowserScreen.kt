package com.localagent.app.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localagent.app.core.tools.BrowserBridgeDelegate
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    vm: MainViewModel,
    onAskAgentAboutPage: (String) -> Unit
) {
    val browserState by vm.browserUiState.collectAsState()
    var urlBar by remember(browserState.currentUrl) { mutableStateOf(browserState.currentUrl) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            vm.container.browserController.delegate = null
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(BgDeep)) {
        // Address bar
        Row(
            modifier = Modifier.fillMaxWidth().background(BgSurface).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(onClick = { webViewRef?.goBack() }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextSecondary, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = { webViewRef?.reload() }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = TextSecondary, modifier = Modifier.size(18.dp))
            }
            OutlinedTextField(
                value = urlBar,
                onValueChange = { urlBar = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, color = TextPrimary),
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentCyan,
                    unfocusedBorderColor = BorderSubtle,
                    focusedContainerColor = BgCard,
                    unfocusedContainerColor = BgCard
                )
            )
            FilledIconButton(
                onClick = { vm.openBrowserUrl(urlBar) },
                modifier = Modifier.size(36.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentCyan)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go", tint = Color(0xFF04131A), modifier = Modifier.size(18.dp))
            }
        }

        // Agent banner
        browserState.agentStatusBanner?.let { banner ->
            Row(
                modifier = Modifier.fillMaxWidth().background(AccentCyan.copy(alpha = 0.16f)).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(banner, fontSize = 11.sp, color = AccentCyan)
            }
        }

        if (browserState.isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AccentCyan, trackColor = BgSurface)
        }

        // Action bar
        Row(
            modifier = Modifier.fillMaxWidth().background(BgCard).padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(onClick = { vm.ingestCurrentBrowserPageToRag() }) {
                Icon(Icons.Default.LibraryAdd, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Ingest Page to RAG", fontSize = 11.sp, color = AccentEmerald)
            }
            TextButton(onClick = { onAskAgentAboutPage("Read the current browser page at ${browserState.currentUrl} and summarize it") }) {
                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Ask Agent", fontSize = 11.sp, color = AccentCyan)
            }
        }

        // Live WebView
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            if (url != null) vm.container.browserController.onPageStarted(url)
                        }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            vm.container.browserController.onPageFinished(url.orEmpty(), view?.title.orEmpty())
                        }
                    }
                    vm.container.browserController.delegate = object : BrowserBridgeDelegate {
                        override fun loadUrl(url: String) { post { this@apply.loadUrl(url) } }
                        override suspend fun evaluateJs(script: String): String =
                            suspendCancellableCoroutine { cont ->
                                post {
                                    this@apply.evaluateJavascript(script) { value ->
                                        if (cont.isActive) cont.resume(value.orEmpty())
                                    }
                                }
                            }
                        override fun goBack() { post { if (canGoBack()) this@apply.goBack() } }
                        override fun reload() { post { this@apply.reload() } }
                    }
                    loadUrl(browserState.currentUrl)
                    webViewRef = this
                }
            }
        )
    }
}
