package com.localagent.app.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.theme.LocalAgentColors
import java.io.File
import java.util.Locale

/**
 * Reusable Pinch-to-Zoom & Pan Image Viewer with double-tap zoom reset (matches Antigravity's
 * pinch-zoom image viewer).
 */
@Composable
fun PinchZoomImageViewer(
    bitmap: Bitmap,
    contentDescription: String = "Image preview",
    modifier: Modifier = Modifier
) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .background(Color.Black.copy(alpha = 0.92f))
            .pointerInput(bitmap) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    }
                )
            }
            .pointerInput(bitmap) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 6f)
                    scale = nextScale
                    offset = if (nextScale <= 1f) {
                        Offset.Zero
                    } else {
                        offset + pan
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                )
        )
        Surface(
            color = Color.Black.copy(alpha = 0.6f),
            shape = RoundedCornerShape(StudioRadii.pill),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(12.dp)
        ) {
            Text(
                "${(scale * 100).toInt()}% · Pinch to zoom · Double-tap to reset",
                fontSize = 11.sp,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}

/**
 * Full-screen Pinch-to-Zoom modal for viewing an image file or base64-decoded bitmap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageZoomModalSheet(
    title: String,
    bitmap: Bitmap,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = title,
                subtitle = "${bitmap.width} × ${bitmap.height}px",
                icon = Icons.Default.Image,
                onDismiss = onDismiss
            )
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                PinchZoomImageViewer(bitmap = bitmap, contentDescription = title)
            }
        }
    }
}

/**
 * Built-in Localhost Live Preview Panel (`http://127.0.0.1:<port>`) with quick port presets,
 * Desktop/Mobile viewport switching, and live JS console log inspection.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalhostPreviewSheet(
    initialUrl: String = "http://127.0.0.1:8080",
    desktopMode: Boolean = false,
    onToggleDesktopMode: (Boolean) -> Unit = {},
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }
    var loadedUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showConsole by remember { mutableStateOf(false) }
    val consoleLogs = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Live Preview",
                subtitle = "Localhost dev server preview & console",
                icon = Icons.Default.Preview,
                onDismiss = onDismiss
            )

            // URL bar + quick localhost ports
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(StudioRadii.md),
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        loadedUrl = normalizePreviewUrl(urlInput)
                        webViewRef?.loadUrl(loadedUrl)
                    })
                )
                IconButton(onClick = { webViewRef?.reload() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = cs.primary)
                }
                IconButton(onClick = {
                    val next = !desktopMode
                    onToggleDesktopMode(next)
                    webViewRef?.let { wv ->
                        applyWebViewDesktopMode(wv, next)
                        wv.reload()
                    }
                }) {
                    Icon(
                        if (desktopMode) Icons.Default.DesktopWindows else Icons.Default.PhoneAndroid,
                        contentDescription = "Viewport mode",
                        tint = if (desktopMode) cs.primary else cs.onSurfaceVariant
                    )
                }
                IconButton(onClick = { showConsole = !showConsole }) {
                    Icon(
                        Icons.Default.BugReport,
                        contentDescription = "Toggle console",
                        tint = if (showConsole) ext.warning else cs.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(3000, 5173, 8000, 8080, 45159).forEach { port ->
                    AssistChip(
                        onClick = {
                            val target = "http://127.0.0.1:$port"
                            urlInput = target
                            loadedUrl = target
                            webViewRef?.loadUrl(target)
                        },
                        label = { Text(":$port", fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                    )
                }
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        applyWebViewDesktopMode(this, desktopMode)
                        webViewClient = WebViewClient()
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                if (cm != null) {
                                    consoleLogs.add("[${cm.messageLevel()}] ${cm.message()} (${cm.lineNumber()})")
                                    if (consoleLogs.size > 120) consoleLogs.removeAt(0)
                                }
                                return true
                            }
                        }
                        loadUrl(loadedUrl)
                        webViewRef = this
                    }
                }
            )

            if (showConsole) {
                Surface(
                    color = ext.terminalBg,
                    modifier = Modifier.fillMaxWidth().height(140.dp)
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (consoleLogs.isEmpty()) {
                            item {
                                Text("Console ready (0 messages)", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = ext.terminalText)
                            }
                        } else {
                            itemsIndexed(consoleLogs) { _, line ->
                                Text(line, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = ext.terminalText)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Enhanced Rich File Viewer supporting `.html`/`.svg` live rendering, `.csv`/`.tsv` aligned tables,
 * `.pdf` native `PdfRenderer` page viewer, Pinch-to-Zoom images, and line-numbered text/code.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnhancedFileViewerSheet(
    file: File,
    onCopyText: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extension = remember(file) { file.extension.lowercase(Locale.ROOT) }
    var showRawSource by remember(file) { mutableStateOf(false) }

    val isHtmlOrSvg = extension in setOf("html", "htm", "svg")
    val isCsv = extension in setOf("csv", "tsv")
    val isPdf = extension == "pdf"
    val isImage = extension in setOf("png", "jpg", "jpeg", "webp", "bmp")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = file.name,
                subtitle = "${extension.uppercase(Locale.ROOT).ifBlank { "FILE" }} · ${file.length()} bytes",
                icon = when {
                    isImage -> Icons.Default.Image
                    isPdf -> Icons.Default.PictureAsPdf
                    isCsv -> Icons.Default.TableChart
                    isHtmlOrSvg -> Icons.Default.Html
                    else -> Icons.Default.Description
                },
                onDismiss = onDismiss
            )

            if (isHtmlOrSvg || isCsv) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !showRawSource,
                        onClick = { showRawSource = false },
                        label = { Text("Preview", fontSize = 11.5.sp) }
                    )
                    FilterChip(
                        selected = showRawSource,
                        onClick = { showRawSource = true },
                        label = { Text("Source", fontSize = 11.5.sp) }
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isImage -> {
                        val bmp = remember(file.absolutePath) {
                            runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                        }
                        if (bmp != null) {
                            PinchZoomImageViewer(bitmap = bmp, contentDescription = file.name)
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Unable to decode image file.", color = ext.danger)
                            }
                        }
                    }
                    isPdf -> {
                        NativePdfPageViewer(file = file)
                    }
                    isHtmlOrSvg && !showRawSource -> {
                        val htmlContent = remember(file.absolutePath) {
                            runCatching { file.readText().take(512_000) }.getOrDefault("")
                        }
                        val wrapped = if (extension == "svg") {
                            "<html><body style='margin:0;display:flex;justify-content:center;align-items:center;min-height:100vh;background:#111;'>$htmlContent</body></html>"
                        } else htmlContent
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = false // Safe sandboxed local preview
                                    settings.allowFileAccess = false
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    loadDataWithBaseURL(null, wrapped, "text/html", "utf-8", null)
                                }
                            }
                        )
                    }
                    isCsv && !showRawSource -> {
                        val raw = remember(file.absolutePath) {
                            runCatching { file.readText().take(256_000) }.getOrDefault("")
                        }
                        val delimiter = if (extension == "tsv") '\t' else ','
                        val rows = remember(raw) { parseDelimitedTable(raw, delimiter) }
                        if (rows.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Empty CSV/TSV file", color = cs.onSurfaceVariant)
                            }
                        } else {
                            RichDataTableView(
                                headers = rows.first(),
                                rows = rows.drop(1)
                            )
                        }
                    }
                    else -> {
                        val lines = remember(file.absolutePath) {
                            runCatching { file.readText().take(256_000).lines() }
                                .getOrDefault(listOf("Unable to read file."))
                        }
                        var wordWrap by remember(file.absolutePath) { mutableStateOf(false) }
                        val gitChangeLines = remember(file.absolutePath) {
                            computeGitLineMarkers(file)
                        }
                        Column(Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FilterChip(
                                    selected = wordWrap,
                                    onClick = { wordWrap = !wordWrap },
                                    label = { Text(if (wordWrap) "Wrap: ON" else "Wrap: OFF", fontSize = 11.sp) }
                                )
                                TextButton(onClick = { onCopyText(lines.joinToString("\n")) }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Copy All", fontSize = 11.5.sp)
                                }
                            }
                            val listMod = if (wordWrap) {
                                Modifier.weight(1f).fillMaxWidth().background(ext.codeBg)
                            } else {
                                Modifier.weight(1f).fillMaxWidth().background(ext.codeBg).horizontalScroll(rememberScrollState())
                            }
                            LazyColumn(
                                modifier = listMod,
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                itemsIndexed(lines) { idx, line ->
                                    val marker = gitChangeLines[idx + 1]
                                    val gutterColor = when (marker) {
                                        '+' -> ext.success
                                        '~' -> ext.warning
                                        '-' -> ext.danger
                                        else -> Color.Transparent
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(16.dp)
                                                .background(gutterColor)
                                        )
                                        Text(
                                            "${idx + 1}".padStart(4, ' '),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = cs.onSurfaceVariant.copy(alpha = 0.55f)
                                        )
                                        Text(
                                            line,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            softWrap = wordWrap,
                                            color = cs.onSurface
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
}

@Composable
private fun NativePdfPageViewer(file: File) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var pageIndex by remember(file) { mutableIntStateOf(0) }
    var pageCount by remember(file) { mutableIntStateOf(0) }
    var currentBitmap by remember(file) { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember(file) { mutableStateOf<String?>(null) }

    LaunchedEffect(file.absolutePath, pageIndex) {
        val result = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val total = renderer.pageCount
                    pageCount = total
                    if (total <= 0) return@runCatching null
                    val clamped = pageIndex.coerceIn(0, total - 1)
                    renderer.openPage(clamped).use { page ->
                        val scale = 2
                        val bmp = Bitmap.createBitmap(
                            (page.width * scale).coerceIn(320, 2200),
                            (page.height * scale).coerceIn(320, 3000),
                            Bitmap.Config.ARGB_8888
                        )
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }
        currentBitmap = result.getOrNull()
        errorMsg = result.exceptionOrNull()?.message
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surfaceVariant.copy(alpha = 0.5f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                enabled = pageIndex > 0,
                onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous page")
            }
            StudioBadge(
                label = if (pageCount > 0) "Page ${pageIndex + 1} / $pageCount" else "PDF",
                color = cs.primary
            )
            IconButton(
                enabled = pageCount > 0 && pageIndex < pageCount - 1,
                onClick = { pageIndex = (pageIndex + 1).coerceAtMost(pageCount - 1) }
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next page")
            }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val bmp = currentBitmap
            when {
                bmp != null -> PinchZoomImageViewer(bitmap = bmp, contentDescription = "PDF Page ${pageIndex + 1}")
                errorMsg != null -> Text("PDF render error: $errorMsg", color = ext.danger, fontSize = 12.sp)
                else -> CircularProgressIndicator()
            }
        }
    }
}

/**
 * Full-screen Expandable Markdown Table Modal with Copy-as-Markdown & Copy-as-CSV actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpandableMarkdownTableModal(
    headers: List<String>,
    rows: List<List<String>>,
    onCopyMarkdown: (String) -> Unit,
    onCopyCsv: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val csvText = remember(headers, rows) { tableToCsv(headers, rows) }
    val mdText = remember(headers, rows) { tableToMarkdown(headers, rows) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Table View",
                subtitle = "${rows.size} rows × ${headers.size} columns",
                icon = Icons.Default.TableChart,
                onDismiss = onDismiss
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { onCopyCsv(csvText) }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy CSV", fontSize = 11.5.sp)
                }
                OutlinedButton(onClick = { onCopyMarkdown(mdText) }) {
                    Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy Markdown", fontSize = 11.5.sp)
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                RichDataTableView(headers = headers, rows = rows)
            }
        }
    }
}

@Composable
fun RichDataTableView(
    headers: List<String>,
    rows: List<List<String>>,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0)
    val colWidths = remember(headers, rows) {
        (0 until colCount).map { col ->
            val maxChars = maxOf(
                headers.getOrElse(col) { "" }.length,
                rows.maxOfOrNull { it.getOrElse(col) { "" }.length } ?: 0
            )
            (maxChars.coerceIn(8, 34) * 8 + 24).dp
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .horizontalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .background(cs.surfaceVariant, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                    .border(StudioBorders.hairline, ext.hairline)
                    .padding(vertical = 8.dp, horizontal = 6.dp)
            ) {
                for (c in 0 until colCount) {
                    Text(
                        headers.getOrElse(c) { "Col ${c + 1}" },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(colWidths[c]).padding(horizontal = 6.dp)
                    )
                }
            }
        }
        itemsIndexed(rows) { rIdx, row ->
            Row(
                modifier = Modifier
                    .background(if (rIdx % 2 == 0) cs.surface else cs.surfaceVariant.copy(alpha = 0.25f))
                    .border(StudioBorders.hairline, ext.hairline.copy(alpha = 0.5f))
                    .padding(vertical = 7.dp, horizontal = 6.dp)
            ) {
                for (c in 0 until colCount) {
                    Text(
                        row.getOrElse(c) { "" },
                        fontSize = 12.sp,
                        color = cs.onSurface,
                        modifier = Modifier.width(colWidths[c]).padding(horizontal = 6.dp)
                    )
                }
            }
        }
    }
}

fun normalizePreviewUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
    if (trimmed.startsWith(":")) return "http://127.0.0.1$trimmed"
    return "http://$trimmed"
}

fun applyWebViewDesktopMode(webView: WebView, desktopMode: Boolean) {
    val settings = webView.settings
    if (desktopMode) {
        settings.userAgentString =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
    } else {
        settings.userAgentString = null
        settings.useWideViewPort = false
        settings.loadWithOverviewMode = false
    }
}

fun parseDelimitedTable(raw: String, delimiter: Char = ','): List<List<String>> {
    val result = mutableListOf<List<String>>()
    for (line in raw.lines()) {
        if (line.isBlank()) continue
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    row.add(cell.toString().trim())
                    cell.clear()
                }
                else -> cell.append(ch)
            }
            i++
        }
        row.add(cell.toString().trim())
        result.add(row)
        if (result.size >= 500) break
    }
    return result
}

fun tableToCsv(headers: List<String>, rows: List<List<String>>): String {
    fun esc(cell: String): String =
        if (cell.contains(',') || cell.contains('"') || cell.contains('\n')) {
            "\"${cell.replace("\"", "\"\"")}\""
        } else cell
    val all = listOf(headers) + rows
    return all.joinToString("\n") { row -> row.joinToString(",") { esc(it) } }
}

fun tableToMarkdown(headers: List<String>, rows: List<List<String>>): String = buildString {
    appendLine("| ${headers.joinToString(" | ")} |")
    appendLine("| ${headers.joinToString(" | ") { "---" }} |")
    rows.forEach { r ->
        appendLine("| ${r.joinToString(" | ")} |")
    }
}.trimEnd()

/**
 * Antigravity v2.43.0 File Viewer git gutter helper:
 * Inspects `git diff -U0 -- <file>` when the file lives inside a git repository and returns
 * 1-based line markers (`+` added, `~` modified, `-` deleted boundary).
 */
fun computeGitLineMarkers(file: File): Map<Int, Char> {
    if (!file.exists() || !file.isFile) return emptyMap()
    return runCatching {
        val proc = ProcessBuilder("git", "diff", "-U0", "--", file.name)
            .directory(file.parentFile)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText()
        if (!proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) || proc.exitValue() != 0) {
            return emptyMap()
        }
        parseGitDiffLineMarkers(output)
    }.getOrDefault(emptyMap())
}

fun parseGitDiffLineMarkers(diffOutput: String): Map<Int, Char> {
    val markers = LinkedHashMap<Int, Char>()
    val hunkRegex = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")
    for (line in diffOutput.lines()) {
        val m = hunkRegex.find(line) ?: continue
        val oldCount = m.groupValues[2].toIntOrNull() ?: 1
        val newStart = m.groupValues[3].toIntOrNull() ?: continue
        val newCount = m.groupValues[4].toIntOrNull() ?: 1
        when {
            newCount == 0 -> markers[newStart.coerceAtLeast(1)] = '-'
            oldCount == 0 -> {
                for (ln in newStart until (newStart + newCount)) markers[ln] = '+'
            }
            else -> {
                for (ln in newStart until (newStart + newCount)) markers[ln] = '~'
            }
        }
    }
    return markers
}
