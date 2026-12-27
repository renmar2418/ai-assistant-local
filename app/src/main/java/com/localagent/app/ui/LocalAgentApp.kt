package com.localagent.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import com.localagent.app.ui.designsystem.StudioMotion
import com.localagent.app.ui.designsystem.StudioPulsingDot
import com.localagent.app.ui.screens.*
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.LocalAgentTheme
import com.localagent.app.ui.theme.ThemePreference
import kotlinx.coroutines.launch

enum class AppTab(val label: String, val headerTitle: String, val icon: ImageVector) {
    CHAT("Chat", "AI Assistant Local", Icons.AutoMirrored.Filled.Chat),
    MODELS("Models", "Models", Icons.Default.Memory),
    LAB("Lab", "Control & Eval Lab", Icons.Default.Tune)
}

@Composable
fun LocalAgentApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeTab by remember { mutableStateOf(AppTab.CHAT) }
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var chatSearchQuery by remember { mutableStateOf("") }
    var renameTargetThreadId by remember { mutableStateOf<String?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var showChatTopMenu by remember { mutableStateOf(false) }
    var openFileSnapshotsToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(state.statusBanner) {
        state.statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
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
                        Text(
                            "WORKSPACE",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurfaceVariant,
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
                        HorizontalDivider(color = ext.hairline)
                        Spacer(Modifier.height(10.dp))

                        Text(
                            "RECENT CHATS",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )

                        OutlinedTextField(
                            value = chatSearchQuery,
                            onValueChange = { chatSearchQuery = it },
                            placeholder = { Text("Search chats...", fontSize = 11.5.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            trailingIcon = {
                                if (chatSearchQuery.isNotEmpty()) {
                                    IconButton(onClick = { chatSearchQuery = "" }, modifier = Modifier.size(24.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(14.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                        )

                        val filteredThreads = remember(state.allThreads, state.threadMetadata, chatSearchQuery) {
                            val q = chatSearchQuery.trim().lowercase()
                            if (q.isEmpty()) state.allThreads
                            else state.allThreads.filter { cp ->
                                val title = state.threadMetadata[cp.threadId]?.customTitle.orEmpty()
                                title.lowercase().contains(q) || cp.state.userPrompt.lowercase().contains(q)
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (filteredThreads.isEmpty()) {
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
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (isCurrent) cs.surfaceVariant.copy(alpha = 0.7f) else Color.Transparent)
                                            .clickable {
                                                vm.openThread(cp)
                                                activeTab = AppTab.CHAT
                                                scope.launch { drawerState.close() }
                                            }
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
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.MoreVert, contentDescription = "Chat actions", tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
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
                                                    text = { Text("Copy Markdown", fontSize = 13.sp) },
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
                                                        vm.deleteThread(cp.threadId)
                                                    }
                                                )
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
                                // Live Context Window Meter Pill in Header (keeps mobile composer bar spacious!)
                                if (state.messages.isNotEmpty() && state.contextMaxTokens > 0) {
                                    val pct = ((state.contextUsedTokens * 100) / state.contextMaxTokens).coerceIn(1, 100)
                                    val meterColor = when {
                                        pct >= 85 -> ext.danger
                                        pct >= 65 -> ext.warning
                                        else -> ext.success
                                    }
                                    Surface(
                                        color = meterColor.copy(alpha = 0.13f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .padding(end = 2.dp)
                                            .border(0.75.dp, meterColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                            .clickable(enabled = !state.isRunning) { vm.compactCurrentThread() }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(Icons.Default.Compress, contentDescription = "Compact context", tint = meterColor, modifier = Modifier.size(12.dp))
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
                                                    vm.deleteThread(state.threadId)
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
                Crossfade(
                    targetState = activeTab,
                    animationSpec = StudioMotion.standardTween(),
                    label = "studio_tab_crossfade",
                    modifier = Modifier.fillMaxSize().padding(padding)
                ) { tab ->
                    when (tab) {
                        AppTab.CHAT -> ChatScreen(
                            state = state,
                            vm = vm,
                            onNavigateTab = { activeTab = it },
                            openFileSnapshotsToken = openFileSnapshotsToken
                        )
                        AppTab.MODELS -> ModelsScreen(state, vm)
                        AppTab.LAB -> ControlLabScreen(state, vm)
                    }
                }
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
