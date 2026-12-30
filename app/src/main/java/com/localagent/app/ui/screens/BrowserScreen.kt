package com.localagent.app.ui.screens

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localagent.app.core.tools.BrowserInterventionKind
import com.localagent.app.core.tools.BrowserUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.sanitizeExternalHttpUrl
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class BrowserInterventionBannerModel(
    val message: String,
    val showOpenInBrowser: Boolean,
    val showResumeAgent: Boolean,
    val useErrorStyle: Boolean
)

/**
 * Pure presentation mapper for the in-browser intervention banner.
 * Keeps copy accurate to the live browser context (never instructing the user
 * to "open the Live Browser overlay" when already inside Live Browser) and
 * gates Resume Agent strictly on [BrowserUiState.isAgentInitiatedHandoff].
 */
fun resolveBrowserInterventionBanner(
    state: BrowserUiState,
    canOpenExternal: Boolean
): BrowserInterventionBannerModel? {
    if (!state.needsHumanIntervention) return null
    val kind = state.humanInterventionKind ?: when {
        state.humanInterventionReason.orEmpty().contains("CAPTCHA", ignoreCase = true) ->
            BrowserInterventionKind.CAPTCHA
        state.humanInterventionReason.orEmpty().contains("sign-up", ignoreCase = true) ||
            state.humanInterventionReason.orEmpty().contains("signup", ignoreCase = true) ->
            BrowserInterventionKind.SIGNUP_BLOCK
        else -> BrowserInterventionKind.AUTH_WALL
    }
    val isAgent = state.isAgentInitiatedHandoff
    val message = when (kind) {
        BrowserInterventionKind.AUTH_WALL -> if (isAgent) {
            "Sign-in needed for agent task. Sign in below or open in browser, then tap Resume."
        } else {
            "Sign-in & OAuth work best in your system browser (passkeys & Google Sign-In)."
        }
        BrowserInterventionKind.CAPTCHA -> if (isAgent) {
            "Verification needed for agent task. Complete it below or open in browser, then tap Resume."
        } else {
            "Verification check detected. Verify below or open in your system browser."
        }
        BrowserInterventionKind.SIGNUP_BLOCK -> if (isAgent) {
            "Provider blocked sign-up here. Open in your system browser (check VPN) or dismiss."
        } else {
            "Sign-up was blocked in the embedded browser. Try opening in your system browser and checking if a VPN is active."
        }
    }
    return BrowserInterventionBannerModel(
        message = message,
        showOpenInBrowser = canOpenExternal,
        showResumeAgent = isAgent,
        useErrorStyle = isAgent || kind != BrowserInterventionKind.AUTH_WALL
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(
    vm: MainViewModel,
    onAskAgentAboutPage: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val activityContext = LocalContext.current
    val browserState by vm.browserUiState.collectAsState()
    val appState by vm.uiState.collectAsState()
    val desktopMode = appState.studioPrefs.browserDesktopMode
    var urlBar by remember(browserState.currentUrl) { mutableStateOf(browserState.currentUrl) }
    var hostFrameRef by remember { mutableStateOf<FrameLayout?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(browserState.pickerActive) {
        while (browserState.pickerActive) {
            delay(350L)
            vm.container.browserController.pollPickedElement()
        }
    }

    // Detach the persistent WebView cleanly on sheet dismiss without destroying it or clearing delegate.
    DisposableEffect(Unit) {
        onDispose {
            hostFrameRef?.let { frame ->
                vm.container.persistentWebViewHost?.detachFromContainer(frame)
            }
            hostFrameRef = null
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
            IconButton(
                onClick = { vm.container.browserController.goBack() },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = { vm.container.browserController.reload() },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            OutlinedTextField(
                value = urlBar,
                onValueChange = { urlBar = it },
                modifier = Modifier
                    .weight(1f)
                    .testTag("browser_url_bar"),
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp, color = cs.onSurface),
                shape = RoundedCornerShape(StudioRadii.md),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(onGo = { vm.openBrowserUrl(urlBar.trim()) })
            )
            FilledIconButton(
                onClick = { vm.openBrowserUrl(urlBar.trim()) },
                modifier = Modifier.size(40.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = cs.primary, contentColor = cs.onPrimary)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Go", modifier = Modifier.size(18.dp))
            }
        }

        // Context-aware auth-wall / CAPTCHA / sign-up block banner with Open in Browser, conditional Resume, and Dismiss
        val safeExternalUrl = remember(browserState.currentUrl) {
            sanitizeExternalHttpUrl(browserState.currentUrl)
        }
        val interventionBanner = remember(browserState, safeExternalUrl) {
            resolveBrowserInterventionBanner(browserState, canOpenExternal = safeExternalUrl != null)
        }
        if (interventionBanner != null) {
            val containerColor = if (interventionBanner.useErrorStyle) {
                cs.errorContainer.copy(alpha = 0.88f)
            } else {
                cs.secondaryContainer.copy(alpha = 0.85f)
            }
            val contentColor = if (interventionBanner.useErrorStyle) {
                cs.onErrorContainer
            } else {
                cs.onSecondaryContainer
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(containerColor)
                    .padding(horizontal = StudioSpacing.md, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
                ) {
                    Icon(
                        imageVector = if (interventionBanner.useErrorStyle) Icons.Default.VerifiedUser else Icons.Default.Info,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = interventionBanner.message,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp,
                        color = contentColor,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { vm.dismissBrowserInterventionBanner() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss browser notice",
                            tint = contentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (interventionBanner.showOpenInBrowser || interventionBanner.showResumeAgent) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (interventionBanner.showOpenInBrowser) {
                            FilledTonalButton(
                                onClick = { safeExternalUrl?.let { vm.openExternalUrl(it) } },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    "Open in Browser",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        if (interventionBanner.showResumeAgent) {
                            FilledTonalButton(
                                onClick = {
                                    vm.dismissBrowserInterventionBanner()
                                    onAskAgentAboutPage(
                                        "I completed the manual sign-in / verification in the Live Browser at ${browserState.currentUrl}. Please read the page and continue."
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(
                                    "Resume",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Standard Agent status banner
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
        }

        if (browserState.isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cs.primary, trackColor = cs.surface)
        }

        // Action bar (scrollable tool strip + pinned 1-tap Open in System Browser button)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surfaceVariant.copy(alpha = 0.5f)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = StudioSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { vm.ingestCurrentBrowserPageToRag() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.LibraryAdd, contentDescription = null, tint = ext.success, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(StudioSpacing.xs))
                    Text("Clip to RAG", fontSize = 11.sp, color = ext.success, maxLines = 1, softWrap = false)
                }
                TextButton(
                    onClick = { vm.captureBrowserScreenshotToDraft() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(StudioSpacing.xs))
                    Text("Snap", fontSize = 11.sp, color = cs.tertiary, maxLines = 1, softWrap = false)
                }
                TextButton(
                    onClick = { vm.updateStudioPrefs { it.copy(browserDesktopMode = !it.browserDesktopMode) } },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        if (desktopMode) Icons.Default.DesktopWindows else Icons.Default.PhoneAndroid,
                        contentDescription = null,
                        tint = if (desktopMode) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(StudioSpacing.xs))
                    Text(
                        if (desktopMode) "Desktop" else "Mobile",
                        fontSize = 11.sp,
                        color = if (desktopMode) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                TextButton(
                    onClick = {
                        scope.launch {
                            vm.container.browserController.setElementPickerActive(!browserState.pickerActive)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Default.AdsClick,
                        contentDescription = null,
                        tint = if (browserState.pickerActive) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(StudioSpacing.xs))
                    Text(
                        if (browserState.pickerActive) "Picking…" else "Pick Element",
                        fontSize = 11.sp,
                        color = if (browserState.pickerActive) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                TextButton(
                    onClick = { onAskAgentAboutPage("Read the current browser page at ${browserState.currentUrl} and summarize it") },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = cs.primary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(StudioSpacing.xs))
                    Text("Ask Agent", fontSize = 11.sp, color = cs.primary, maxLines = 1, softWrap = false)
                }
            }
            Box(
                modifier = Modifier
                    .width(0.75.dp)
                    .height(20.dp)
                    .background(ext.hairline)
            )
            IconButton(
                onClick = { safeExternalUrl?.let { vm.openExternalUrl(it) } },
                enabled = safeExternalUrl != null,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("browser_open_external_button")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open in system browser",
                    tint = if (safeExternalUrl != null) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Antigravity v2.42.0 Picked Element Add-to-Chat bar
        browserState.pickedElement?.let { el ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.primaryContainer.copy(alpha = 0.72f))
                    .padding(horizontal = StudioSpacing.md, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Picked <${el.tag}> · ${el.selector}",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onPrimaryContainer
                    )
                    if (el.text.isNotBlank()) {
                        Text(
                            el.text.take(90),
                            fontSize = 10.5.sp,
                            color = cs.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 1
                        )
                    }
                }
                FilledTonalButton(
                    onClick = {
                        val ctx = vm.container.browserController.formatPickedElementContext(el)
                        vm.container.browserController.clearPickedElement()
                        onAskAgentAboutPage(ctx)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("Add to Chat", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(
                    onClick = { vm.container.browserController.clearPickedElement() },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss picked element", modifier = Modifier.size(15.dp))
                }
            }
        }

        // Persistent Chromium WebView attached into a live FrameLayout host
        AndroidView(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            factory = { ctx ->
                FrameLayout(ctx).also { frame ->
                    hostFrameRef = frame
                    vm.container.persistentWebViewHost?.attachToContainer(frame, activityContext)
                }
            },
            update = { frame ->
                if (hostFrameRef !== frame) {
                    hostFrameRef = frame
                    vm.container.persistentWebViewHost?.attachToContainer(frame, activityContext)
                }
            }
        )
    }
}
