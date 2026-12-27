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
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localagent.app.BuildConfig
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.GraphRunStatus
import com.localagent.app.core.model.ModelProviderType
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
    SETTINGS("Settings", "Settings", Icons.Default.Settings)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LocalAgentApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeTab by remember { mutableStateOf(AppTab.CHAT) }
    var settingsCategory by remember { mutableStateOf(SettingsCategory.ALL) }
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var chatSearchQuery by remember { mutableStateOf("") }
    var showBookmarksOnly by remember { mutableStateOf(false) }
    var renameTargetThreadId by remember { mutableStateOf<String?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var showChatTopMenu by remember { mutableStateOf(false) }
    var showTelemetrySheet by remember { mutableStateOf(false) }
    var openFileSnapshotsToken by remember { mutableIntStateOf(0) }

    // System Back button: close drawer first, or navigate back to Chat tab before exiting app
    BackHandler(enabled = drawerState.isOpen || activeTab != AppTab.CHAT) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else if (activeTab != AppTab.CHAT) {
            activeTab = AppTab.CHAT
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

    LocalAgentTheme(preference = state.themePreference) {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        val haptics = LocalHapticFeedback.current

        val activeModelLabel = when (state.llmConfig.providerType) {
            ModelProviderType.LOCAL_GGUF -> state.llmConfig.modelName.ifBlank { "On-Device GGUF" }
            ModelProviderType.OPENAI_COMPATIBLE -> state.llmConfig.modelName.ifBlank { "LAN / API" }
            ModelProviderType.MOCK -> "Offline Mock"
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(300.dp),
                    drawerContainerColor = cs.surface,
                    drawerContentColor = cs.onSurface
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        // Brand header
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Brush.linearGradient(listOf(ext.sparkleStart, ext.sparkleEnd))),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("AI Assistant Local", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                Text("v${BuildConfig.VERSION_NAME} · On-Device", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // Full-width New Chat button
                        Button(
                            onClick = {
                                vm.newThread()
                                activeTab = AppTab.CHAT
                                scope.launch { drawerState.close() }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primaryContainer,
                                contentColor = cs.onPrimaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("New Chat", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }

                        Spacer(Modifier.height(14.dp))
                        StudioSectionHeader(
                            title = "Workspace",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )

                        AppTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationDrawerItem(
                                label = { Text(tab.label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                                icon = { Icon(tab.icon, contentDescription = tab.label, modifier = Modifier.size(19.dp)) },
                                selected = selected,
                                onClick = {
                                    activeTab = tab
                                    scope.launch { drawerState.close() }
                                },
                                modifier = Modifier.height(44.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = cs.surfaceVariant,
                                    selectedIconColor = cs.primary,
                                    selectedTextColor = cs.onSurface,
                                    unselectedIconColor = cs.onSurfaceVariant,
                                    unselectedTextColor = cs.onSurfaceVariant
                                )
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = !showBookmarksOnly,
                                onClick = { showBookmarksOnly = false },
                                label = { Text("Chats", fontSize = 11.sp) }
                            )
                            FilterChip(
                                selected = showBookmarksOnly,
                                onClick = { showBookmarksOnly = true },
                                label = { Text("Saved (${state.bookmarks.size})", fontSize = 11.sp) },
                                leadingIcon = {
                                    Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(13.dp))
                                }
                            )
                        }

                        OutlinedTextField(
                            value = chatSearchQuery,
                            onValueChange = {
                                chatSearchQuery = it
                                vm.searchThreadsFullText(it)
                            },
                            placeholder = { Text(if (showBookmarksOnly) "Search bookmarks..." else "Search messages & titles...", fontSize = 11.5.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            trailingIcon = {
                                if (chatSearchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            chatSearchQuery = ""
                                            vm.searchThreadsFullText("")
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(14.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(StudioRadii.md),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                        )

                        val filteredThreads = remember(state.allThreads, state.threadMetadata, state.matchingThreadIds, chatSearchQuery) {
                            val q = chatSearchQuery.trim().lowercase()
                            if (q.isEmpty()) state.allThreads
                            else {
                                val ftsHits = state.matchingThreadIds.orEmpty()
                                state.allThreads.filter { cp ->
                                    val title = state.threadMetadata[cp.threadId]?.customTitle.orEmpty()
                                    cp.threadId in ftsHits ||
                                        title.lowercase().contains(q) ||
                                        cp.state.userPrompt.lowercase().contains(q)
                                }
                            }
                        }
                        val filteredBookmarks = remember(state.bookmarks, chatSearchQuery) {
                            val q = chatSearchQuery.trim().lowercase()
                            if (q.isEmpty()) state.bookmarks
                            else state.bookmarks.filter { it.preview.lowercase().contains(q) }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (showBookmarksOnly) {
                                if (filteredBookmarks.isEmpty()) {
                                    item {
                                        Text(
                                            "No bookmarked messages yet. Tap Star on any reply.",
                                            fontSize = 12.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                        )
                                    }
                                } else {
                                    items(filteredBookmarks, key = { "${it.threadId}:${it.messageId}" }) { bm ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(StudioRadii.sm))
                                                .clickable {
                                                    vm.openBookmarkedThread(bm)
                                                    activeTab = AppTab.CHAT
                                                    scope.launch { drawerState.close() }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.Bookmark, contentDescription = null, tint = ext.warning, modifier = Modifier.size(14.dp))
                                            Text(
                                                bm.preview.ifBlank { "(empty message)" },
                                                fontSize = 12.sp,
                                                color = cs.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            } else if (filteredThreads.isEmpty()) {
                                item {
                                    Text(
                                        if (chatSearchQuery.isBlank()) "No saved chats yet" else "No matching chats",
                                        fontSize = 12.sp,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }
                            } else {
                                items(filteredThreads, key = { it.threadId }) { cp ->
                                    val isCurrent = cp.threadId == state.threadId && activeTab == AppTab.CHAT
                                    val meta = state.threadMetadata[cp.threadId]
                                    val displayTitle = meta?.customTitle?.takeIf { it.isNotBlank() }
                                        ?: cp.state.userPrompt.ifBlank { cp.threadId }
                                    val isPinned = meta?.pinned == true
                                    var rowMenuExpanded by remember(cp.threadId) { mutableStateOf(false) }
                                    val dotColor = when (cp.status) {
                                        GraphRunStatus.WAITING_APPROVAL -> ext.warning
                                        GraphRunStatus.FAILED -> ext.danger
                                        GraphRunStatus.RUNNING -> cs.primary
                                        else -> ext.success
                                    }
                                    SwipeDeleteItemContainer(
                                        onDelete = { vm.deleteThread(cp.threadId, displayTitle) }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isCurrent) cs.surfaceVariant.copy(alpha = 0.7f) else cs.surface)
                                                .combinedClickable(
                                                    onClick = {
                                                        vm.openThread(cp)
                                                        activeTab = AppTab.CHAT
                                                        scope.launch { drawerState.close() }
                                                    },
                                                    onLongClick = {
                                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        rowMenuExpanded = true
                                                    }
                                                )
                                                .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (isPinned) {
                                                Icon(Icons.Default.PushPin, contentDescription = "Pinned", tint = cs.primary, modifier = Modifier.size(12.dp))
                                            } else {
                                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                displayTitle,
                                                fontSize = 12.sp,
                                                color = if (isCurrent) cs.onSurface else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Box {
                                                IconButton(
                                                    onClick = { rowMenuExpanded = true },
                                                    modifier = Modifier.size(36.dp)
                                                ) {
                                                    Icon(Icons.Default.MoreVert, contentDescription = "Chat actions", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                                }
                                                DropdownMenu(
                                                    expanded = rowMenuExpanded,
                                                    onDismissRequest = { rowMenuExpanded = false }
                                                ) {
                                                    DropdownMenuItem(
                                                        text = { Text(if (isPinned) "Unpin" else "Pin", fontSize = 13.sp) },
                                                        leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                        onClick = {
                                                            rowMenuExpanded = false
                                                            vm.togglePinThread(cp.threadId)
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Rename", fontSize = 13.sp) },
                                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                        onClick = {
                                                            rowMenuExpanded = false
                                                            renameTargetThreadId = cp.threadId
                                                            renameInputText = displayTitle
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Copy Formatted", fontSize = 13.sp) },
                                                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                        onClick = {
                                                            rowMenuExpanded = false
                                                            vm.copyThreadAsMarkdown(cp.threadId)
                                                        }
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Delete", fontSize = 13.sp, color = ext.danger) },
                                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp)) },
                                                        onClick = {
                                                            rowMenuExpanded = false
                                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            vm.deleteThread(cp.threadId, displayTitle)
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = ext.hairline)
                        Spacer(Modifier.height(8.dp))

                        // Drawer footer: active model + quick theme cycle
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                color = cs.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        activeTab = AppTab.MODELS
                                        scope.launch { drawerState.close() }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(activeModelLabel, fontSize = 11.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            val nextPref = when (state.themePreference) {
                                ThemePreference.SYSTEM -> ThemePreference.DARK
                                ThemePreference.DARK -> ThemePreference.OLED
                                ThemePreference.OLED -> ThemePreference.LIGHT
                                ThemePreference.LIGHT -> ThemePreference.SYSTEM
                            }
                            Surface(
                                color = cs.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.setThemePreference(nextPref)
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        when (state.themePreference) {
                                            ThemePreference.SYSTEM -> Icons.Default.BrightnessAuto
                                            ThemePreference.DARK -> Icons.Default.DarkMode
                                            ThemePreference.OLED -> Icons.Default.Contrast
                                            ThemePreference.LIGHT -> Icons.Default.LightMode
                                        },
                                        contentDescription = "Cycle theme",
                                        tint = cs.onSurface,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        state.themePreference.label,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = cs.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) {
            Scaffold(
                containerColor = cs.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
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
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Open sidebar", tint = cs.onBackground)
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    activeTab.headerTitle,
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
                                        Text(
                                            "${state.policy.executionStyle.label} · ${state.activeNodeLabel}",
                                            fontSize = 11.sp,
                                            color = cs.onSurfaceVariant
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
                                    vm.newThread()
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
                        HorizontalDivider(color = ext.hairline.copy(alpha = 0.55f), thickness = 0.5.dp)
                    }
                }
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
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
                                openFileSnapshotsToken = openFileSnapshotsToken
                            )
                            AppTab.MODELS -> ModelsScreen(state, vm)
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
