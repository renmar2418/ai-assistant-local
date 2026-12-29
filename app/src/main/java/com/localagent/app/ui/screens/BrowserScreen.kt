package com.localagent.app.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localagent.app.core.tools.BrowserBridgeDelegate
import com.localagent.app.core.tools.ImageAttachmentHelper
import com.localagent.app.ui.MainViewModel
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.localagent.app.ui.components.applyWebViewDesktopMode
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    vm: MainViewModel,
    onAskAgentAboutPage: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val browserState by vm.browserUiState.collectAsState()
    val appState by vm.uiState.collectAsState()
    val desktopMode = appState.studioPrefs.browserDesktopMode
    var urlBar by remember(browserState.currentUrl) { mutableStateOf(browserState.currentUrl) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(desktopMode) {
        webViewRef?.let { wv ->
            applyWebViewDesktopMode(wv, desktopMode)
            wv.reload()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            vm.container.browserController.delegate = null
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .imePadding()
    ) {
        // Address bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surface)
                .padding(horizontal = StudioSpacing.sm, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.xs)
        ) {
            IconButton(onClick = { webViewRef?.goBack() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = { webViewRef?.reload() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            OutlinedTextField(
                value = urlBar,
                onValueChange = { urlBar = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, color = cs.onSurface),
                shape = RoundedCornerShape(StudioRadii.md),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { vm.openBrowserUrl(urlBar) })
            )
            FilledIconButton(
                onClick = { vm.openBrowserUrl(urlBar) },
                modifier = Modifier.size(40.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = cs.primary, contentColor = cs.onPrimary)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go", modifier = Modifier.size(18.dp))
            }
        }

        // Agent banner
        browserState.agentStatusBanner?.let { banner ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.primaryContainer.copy(alpha = 0.6f))
                    .padding(horizontal = StudioSpacing.md, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(banner, fontSize = 11.sp, color = cs.onPrimaryContainer)
            }
        }

        if (browserState.isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cs.primary, trackColor = cs.surface)
        }

        // Action bar (Wave 3: Clip to RAG + Snap + Desktop Mode + Ask Agent)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surfaceVariant.copy(alpha = 0.5f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = StudioSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.xs)
        ) {
            TextButton(onClick = { vm.ingestCurrentBrowserPageToRag() }) {
                Icon(Icons.Default.LibraryAdd, contentDescription = null, tint = ext.success, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(StudioSpacing.xs))
                Text("Clip to RAG", fontSize = 11.sp, color = ext.success)
            }
            TextButton(onClick = { vm.captureBrowserScreenshotToDraft() }) {
                Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(StudioSpacing.xs))
                Text("Snap", fontSize = 11.sp, color = cs.tertiary)
            }
            TextButton(onClick = { vm.updateStudioPrefs { it.copy(browserDesktopMode = !it.browserDesktopMode) } }) {
                Icon(
                    if (desktopMode) Icons.Default.DesktopWindows else Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = if (desktopMode) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(StudioSpacing.xs))
                Text(if (desktopMode) "Desktop" else "Mobile", fontSize = 11.sp, color = if (desktopMode) cs.primary else cs.onSurfaceVariant)
            }
            TextButton(onClick = { onAskAgentAboutPage("Read the current browser page at ${browserState.currentUrl} and summarize it") }) {
                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = cs.primary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(StudioSpacing.xs))
                Text("Ask Agent", fontSize = 11.sp, color = cs.primary)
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
                    applyWebViewDesktopMode(this, desktopMode)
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
                        override suspend fun captureScreenshot(): ByteArray? =
                            suspendCancellableCoroutine { cont ->
                                post {
                                    val bytes = runCatching {
                                        val w = width.coerceAtLeast(1)
                                        val h = height.coerceAtLeast(1)
                                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                        val canvas = Canvas(bmp)
                                        draw(canvas)
                                        try {
                                            ImageAttachmentHelper.compressBitmapToJpegBytes(bmp)
                                        } finally {
                                            if (!bmp.isRecycled) bmp.recycle()
                                        }
                                    }.getOrNull()
                                    if (cont.isActive) cont.resume(bytes)
                                }
                            }
                    }
                    loadUrl(browserState.currentUrl)
                    webViewRef = this
                }
            }
        )
    }
}
