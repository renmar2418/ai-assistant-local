package com.localagent.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localagent.app.BuildConfig
import com.localagent.app.core.i18n.AppLanguage
import com.localagent.app.core.i18n.AppLanguageManager
import com.localagent.app.core.i18n.LocalAppLanguage
import com.localagent.app.core.i18n.LocalAppStrings
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.GraphRunStatus
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.components.AntigravitySidebarDrawer
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioMotion
import com.localagent.app.ui.designsystem.StudioPulsingDot
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.screens.*
import com.localagent.app.ui.screens.chat.StudioTelemetrySheet
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.LocalAgentTheme
import com.localagent.app.ui.theme.ThemePreference
import kotlinx.coroutines.launch

enum class AppTab(val label: String, val headerTitle: String, val icon: ImageVector) {
    CHAT("Chat", "AI Assistant Local", Icons.AutoMirrored.Filled.Chat),
    MODELS("Models", "Models", Icons.Default.Memory),
    MARKETPLACE("Marketplace", "Marketplace", Icons.Default.Storefront),
    SETTINGS("Settings", "Settings", Icons.Default.Settings)
}

enum class AppBackAction {
    CLOSE_DRAWER,
    DISMISS_CHAT_OVERLAY,
    NAVIGATE_TO_CHAT,
    EXIT_APP
}

/**
 * Strict system back priority order (P1-06):
 * 1. Navigation drawer -> 2. Active in-chat overlay / artifact -> 3. Non-Chat tab -> 4. Exit app.
 */
fun resolveBackStackAction(
    isDrawerOpen: Boolean,
    hasChatOverlay: Boolean,
    activeTab: AppTab
): AppBackAction = when {
    isDrawerOpen -> AppBackAction.CLOSE_DRAWER
    activeTab == AppTab.CHAT && hasChatOverlay -> AppBackAction.DISMISS_CHAT_OVERLAY
    activeTab != AppTab.CHAT -> AppBackAction.NAVIGATE_TO_CHAT
    else -> AppBackAction.EXIT_APP
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun LocalAgentApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeTab by remember { mutableStateOf(AppTab.CHAT) }
    var settingsCategory by remember { mutableStateOf(SettingsCategory.ALL) }
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var renameTargetThreadId by remember { mutableStateOf<String?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var showChatTopMenu by remember { mutableStateOf(false) }
    var showTelemetrySheet by remember { mutableStateOf(false) }
    var showTrustReviewDialog by remember { mutableStateOf(false) }
    var showSwarmBoardDialog by remember { mutableStateOf(false) }
    var openFileSnapshotsToken by remember { mutableIntStateOf(0) }
    var hasChatOverlayOpen by remember { mutableStateOf(false) }
    var dismissChatOverlayToken by remember { mutableIntStateOf(0) }

    val backAction = resolveBackStackAction(
        isDrawerOpen = drawerState.isOpen,
        hasChatOverlay = activeTab == AppTab.CHAT && hasChatOverlayOpen,
        activeTab = activeTab
    )
    // System Back priority: drawer -> in-chat overlay/pane -> Chat tab -> exit app
    BackHandler(enabled = backAction != AppBackAction.EXIT_APP) {
        when (backAction) {
            AppBackAction.CLOSE_DRAWER -> scope.launch { drawerState.close() }
            AppBackAction.DISMISS_CHAT_OVERLAY -> dismissChatOverlayToken++
            AppBackAction.NAVIGATE_TO_CHAT -> activeTab = AppTab.CHAT
            AppBackAction.EXIT_APP -> Unit
        }
    }

    LaunchedEffect(state.pendingShortcutAction) {
        if (state.pendingShortcutAction != null) {
            activeTab = AppTab.CHAT
        }
    }

    LaunchedEffect(state.statusBanner) {
        state.statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    LaunchedEffect(state.pendingUndo?.id) {
        val undo = state.pendingUndo ?: return@LaunchedEffect
        val res = snackbarHostState.showSnackbar(
            message = undo.message,
            actionLabel = "Undo",
            withDismissAction = true,
            duration = SnackbarDuration.Long
        )
        if (res == SnackbarResult.ActionPerformed) {
            vm.undoPendingDelete(undo.id)
        } else {
            vm.commitPendingDeleteNow(undo.id)
        }
    }

    val activeLanguage = remember(state.studioPrefs.appLanguageTag) {
        AppLanguage.fromTag(state.studioPrefs.appLanguageTag)
    }
    val appStrings = remember(activeLanguage) { AppLanguageManager.stringsFor(activeLanguage) }
    val layoutDirection = if (activeLanguage.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

    CompositionLocalProvider(
        LocalAppLanguage provides activeLanguage,
        LocalAppStrings provides appStrings,
        LocalLayoutDirection provides layoutDirection
    ) {
    LocalAgentTheme(preference = state.themePreference, themePreset = state.activeThemePreset) {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        val haptics = LocalHapticFeedback.current

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                AntigravitySidebarDrawer(
                    state = state,
                    vm = vm,
                    activeTab = activeTab,
                    onSelectTab = { nextTab ->
                        if (nextTab == AppTab.SETTINGS) settingsCategory = SettingsCategory.ALL
                        activeTab = nextTab
                    },
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    onRequestRenameThread = { tid, curTitle ->
                        renameTargetThreadId = tid
                        renameInputText = curTitle
                    }
                )
            }
        ) {
            Scaffold(
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                containerColor = cs.background,
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.imePadding()
                    )
                },
                topBar = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cs.background)
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val needsYouCount = remember(state.allThreads, state.pendingApproval, state.pendingQuestion) {
                                state.allThreads.count {
                                    it.status == GraphRunStatus.WAITING_APPROVAL ||
                                        it.state.pendingApproval != null ||
                                        it.state.pendingQuestion != null
                                } + if (state.pendingApproval != null || state.pendingQuestion != null) 0 else 0
                            }
                            Box {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Open sidebar", tint = cs.onBackground)
                                }
                                if (needsYouCount > 0 || state.pendingApproval != null || state.pendingQuestion != null) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 10.dp, end = 10.dp)
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(ext.warning)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                val resolvedHeader = when (activeTab) {
                                    AppTab.CHAT -> appStrings.appTitle
                                    AppTab.MODELS -> appStrings.tabModels
                                    AppTab.MARKETPLACE -> appStrings.tabMarketplace
                                    AppTab.SETTINGS -> appStrings.settingsTitle
                                }
                                Text(
                                    resolvedHeader,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (activeTab == AppTab.CHAT) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        val dotColor = when {
                                            state.isRunning -> cs.primary
                                            state.pendingApproval != null -> ext.warning
                                            state.activeNodeLabel == "FAILED" -> ext.danger
                                            else -> ext.success
                                        }
                                        if (state.isRunning) {
                                            StudioPulsingDot(color = dotColor, size = 6.dp)
                                        } else {
                                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                        }
                                        val activeProjectName = state.activeProjectId?.let { pid ->
                                            state.projects.firstOrNull { it.id == pid }?.name
                                        }
                                        val subtitleText = buildString {
                                            append("${state.policy.executionStyle.label} · ${state.activeNodeLabel}")
                                            if (!activeProjectName.isNullOrBlank()) {
                                                append(" · $activeProjectName")
                                            }
                                        }
                                        Text(
                                            subtitleText,
                                            fontSize = 11.sp,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (activeTab == AppTab.CHAT) {
                                // Live Context Window Meter Pill -> opens Studio Telemetry Sheet!
                                if (state.messages.isNotEmpty() && state.contextMaxTokens > 0) {
                                    val pct = ((state.contextUsedTokens * 100) / state.contextMaxTokens).coerceIn(1, 100)
                                    val meterColor = when {
                                        pct >= 85 -> ext.danger
                                        pct >= 65 -> ext.warning
                                        else -> ext.success
                                    }
                                    Surface(
                                        color = meterColor.copy(alpha = 0.13f),
                                        shape = RoundedCornerShape(StudioRadii.md),
                                        modifier = Modifier
                                            .padding(end = 2.dp)
                                            .border(StudioBorders.hairline, meterColor.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
                                            .clickable { showTelemetrySheet = true }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(Icons.Default.Insights, contentDescription = "Telemetry & context", tint = meterColor, modifier = Modifier.size(12.dp))
                                            Text("$pct%", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = meterColor)
                                        }
                                    }
                                }
                                IconButton(onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.newThread(projectId = state.activeProjectId)
                                }) {
                                    Icon(Icons.Default.EditNote, contentDescription = "New Chat", tint = cs.onSurfaceVariant)
                                }
                                Box {
                                    IconButton(onClick = { showChatTopMenu = true }) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "Conversation actions", tint = cs.onSurfaceVariant)
                                    }
                                    DropdownMenu(
                                        expanded = showChatTopMenu,
                                        onDismissRequest = { showChatTopMenu = false }
                                    ) {
                                        if (state.messages.any { it.role == ChatRole.USER }) {
                                            DropdownMenuItem(
                                                text = { Text("Fork Conversation (/fork)", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.CallSplit, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    vm.forkConversation()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Swarm Board (${state.swarmBoard.size})", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    showSwarmBoardDialog = true
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("File Snapshots (${state.threadSnapshots.size})", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    openFileSnapshotsToken++
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Undo Last Turn", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    vm.undoLastTurn(restoreFiles = true)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Copy Full Chat (.md)", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    vm.copyThreadAsMarkdown()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Share Chat", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    vm.shareThreadAsMarkdown()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Rename Chat", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    renameTargetThreadId = state.threadId
                                                    renameInputText = state.threadMetadata[state.threadId]?.customTitle
                                                        ?: state.messages.firstOrNull { it.role == ChatRole.USER }?.content?.take(60).orEmpty()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Delete Chat", fontSize = 13.sp, color = ext.danger) },
                                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    val curTitle = state.threadMetadata[state.threadId]?.customTitle
                                                        ?: state.messages.firstOrNull { it.role == ChatRole.USER }?.content?.take(48)
                                                        ?: state.threadId
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    vm.deleteThread(state.threadId, curTitle)
                                                }
                                            )
                                        } else {
                                            DropdownMenuItem(
                                                text = { Text("New Chat", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    showChatTopMenu = false
                                                    vm.newThread()
                                                }
                                            )
                                        }
                                    }
                                }
                            } else {
                                Surface(
                                    color = cs.surfaceVariant,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .border(0.75.dp, ext.hairline, RoundedCornerShape(16.dp))
                                        .clickable { activeTab = AppTab.CHAT }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
                                        Text("Chat", fontSize = 12.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }
                        if (!state.activeProjectTrusted && activeTab == AppTab.CHAT) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(ext.warning.copy(alpha = 0.14f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Shield, contentDescription = null, tint = ext.warning, modifier = Modifier.size(15.dp))
                                Text(
                                    "Restricted Mode · Repo hooks & external MCP paused",
                                    fontSize = 11.sp,
                                    color = cs.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "Trust",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                    modifier = Modifier.clickable { showTrustReviewDialog = true }
                                )
                            }
                        }
                        HorizontalDivider(color = ext.hairline.copy(alpha = 0.55f), thickness = 0.5.dp)
                    }
                }
            ) { padding ->
                if (showTrustReviewDialog) {
                    val hookSummary = remember(state.activeProjectId) { vm.inspectActiveProjectHooks() }
                    AlertDialog(
                        onDismissRequest = { showTrustReviewDialog = false },
                        title = { Text("Trust This Workspace?", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Trusting this external folder allows project-scoped hooks, custom agents, and repository MCP servers to run.",
                                    fontSize = 12.5.sp
                                )
                                if (hookSummary.hookSummaries.isNotEmpty()) {
                                    Text("Detected hooks:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    hookSummary.hookSummaries.take(6).forEach { h ->
                                        Text("• $h", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                } else {
                                    Text("No executable hooks detected in .harness/hooks.json.", fontSize = 11.5.sp, color = ext.success)
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                showTrustReviewDialog = false
                                vm.trustActiveProject()
                            }) { Text("Trust Workspace") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showTrustReviewDialog = false }) { Text("Keep Restricted") }
                        }
                    )
                }

                if (showSwarmBoardDialog) {
                    AlertDialog(
                        onDismissRequest = { showSwarmBoardDialog = false },
                        title = { Text("Swarm Board (${state.swarmBoard.size} posts)", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
                        text = {
                            if (state.swarmBoard.isEmpty()) {
                                Text(
                                    "No swarm board posts yet. Run `/swarm <task>` or enable Team mode to have parallel workers collaborate here.",
                                    fontSize = 12.5.sp,
                                    color = cs.onSurfaceVariant
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    state.swarmBoard.takeLast(8).forEach { post ->
                                        Surface(
                                            color = cs.surfaceVariant.copy(alpha = 0.5f),
                                            shape = RoundedCornerShape(StudioRadii.sm),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    "@${post.sender} · ${post.role} [${post.status}]",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cs.primary
                                                )
                                                Text(post.content.take(260), fontSize = 12.sp, color = cs.onSurface)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showSwarmBoardDialog = false }) { Text("Close") }
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .consumeWindowInsets(padding)
                ) {
                    Crossfade(
                        targetState = activeTab,
                        animationSpec = StudioMotion.standardTween(),
                        label = "studio_tab_crossfade",
                        modifier = Modifier.fillMaxSize()
                    ) { tab ->
                        when (tab) {
                            AppTab.CHAT -> ChatScreen(
                                state = state,
                                vm = vm,
                                onNavigateTab = { nextTab ->
                                    if (nextTab == AppTab.SETTINGS) settingsCategory = SettingsCategory.ALL
                                    activeTab = nextTab
                                },
                                onOpenPermissionsSettings = {
                                    settingsCategory = SettingsCategory.PERMISSIONS
                                    activeTab = AppTab.SETTINGS
                                },
                                openFileSnapshotsToken = openFileSnapshotsToken,
                                dismissOverlayToken = dismissChatOverlayToken,
                                onOverlayOpenChanged = { hasChatOverlayOpen = it }
                            )
                            AppTab.MODELS -> ModelsScreen(state, vm)
                            AppTab.MARKETPLACE -> MarketplaceScreen(state, vm)
                            AppTab.SETTINGS -> SettingsScreen(state, vm, initialCategory = settingsCategory)
                        }
                    }

                    // Wave 2 Add-On Pack 3: Floating Active-Run Pill when browsing Models/Lab while streaming
                    if (activeTab != AppTab.CHAT) {
                        FloatingActiveRunPill(
                            vm = vm,
                            onReturnToChat = { activeTab = AppTab.CHAT },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 16.dp)
                        )
                    }
                }
            }

            if (showTelemetrySheet) {
                StudioTelemetrySheet(
                    state = state,
                    lastPerfSummary = state.lastPerfSummary,
                    onCompactHistory = { vm.compactCurrentThread() },
                    onPruneStaleTools = { vm.pruneStaleToolOutputs() },
                    onDismiss = { showTelemetrySheet = false }
                )
            }

            renameTargetThreadId?.let { tid ->
                AlertDialog(
                    onDismissRequest = { renameTargetThreadId = null },
                    title = { Text("Rename Conversation") },
                    text = {
                        OutlinedTextField(
                            value = renameInputText,
                            onValueChange = { renameInputText = it },
                            label = { Text("Chat title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            if (renameInputText.isNotBlank()) {
                                vm.renameThread(tid, renameInputText)
                            }
                            renameTargetThreadId = null
                        }) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(onClick = { renameTargetThreadId = null }) { Text("Cancel") }
                    }
                )
            }
        }
    }
    }
}

@Composable
private fun FloatingActiveRunPill(
    vm: MainViewModel,
    onReturnToChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val streaming by vm.streamingState.collectAsState()
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    AnimatedVisibility(
        visible = streaming.isRunning,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        Surface(
            color = cs.surface,
            shape = RoundedCornerShape(StudioRadii.pill),
            shadowElevation = 6.dp,
            modifier = Modifier
                .border(StudioBorders.subtle, cs.primary.copy(alpha = 0.55f), RoundedCornerShape(StudioRadii.pill))
                .clickable { onReturnToChat() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StudioPulsingDot(color = cs.primary, size = 7.dp)
                val statusLabel = streaming.draftingToolName?.let { "Running $it..." }
                    ?: if (streaming.streamingText.isNotBlank()) "Streaming reply..." else "Agent ${streaming.activeNodeLabel.lowercase()}..."
                Text(
                    statusLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface
                )
                Text("Return to Chat", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = cs.primary)
            }
        }
    }
}
