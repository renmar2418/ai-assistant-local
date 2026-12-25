package com.localagent.app.ui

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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localagent.app.BuildConfig
import com.localagent.app.core.model.GraphRunStatus
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.screens.*
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.LocalAgentTheme
import com.localagent.app.ui.theme.ThemePreference
import kotlinx.coroutines.launch

enum class AppTab(val label: String, val headerTitle: String, val icon: ImageVector) {
    CHAT("Chat", "AI Assistant Local", Icons.AutoMirrored.Filled.Chat),
    TERMINAL("Shell", "Built-in Terminal", Icons.Default.Terminal),
    BROWSER("Web", "Built-in Browser", Icons.Default.Public),
    FILES("Files", "Files & Local RAG", Icons.Default.Folder),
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

    LaunchedEffect(state.statusBanner) {
        state.statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    LocalAgentTheme(preference = state.themePreference) {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors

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

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (state.allThreads.isEmpty()) {
                                item {
                                    Text(
                                        "No saved chats yet",
                                        fontSize = 12.sp,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                }
                            } else {
                                items(state.allThreads, key = { it.threadId }) { cp ->
                                    val isCurrent = cp.threadId == state.threadId && activeTab == AppTab.CHAT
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
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            cp.state.userPrompt.ifBlank { cp.threadId },
                                            fontSize = 12.sp,
                                            color = if (isCurrent) cs.onSurface else cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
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
                                ThemePreference.DARK -> ThemePreference.LIGHT
                                ThemePreference.LIGHT -> ThemePreference.SYSTEM
                            }
                            Surface(
                                color = cs.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.clickable { vm.setThemePreference(nextPref) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        when (state.themePreference) {
                                            ThemePreference.SYSTEM -> Icons.Default.BrightnessAuto
                                            ThemePreference.DARK -> Icons.Default.DarkMode
                                            ThemePreference.LIGHT -> Icons.Default.LightMode
                                        },
                                        contentDescription = "Cycle theme",
                                        tint = cs.onSurface,
                                        modifier = Modifier.size(16.dp)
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
                                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                        Text(
                                            "${state.policy.executionStyle.label} · ${state.activeNodeLabel}",
                                            fontSize = 11.sp,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            if (activeTab == AppTab.CHAT) {
                                IconButton(onClick = { vm.newThread() }) {
                                    Icon(Icons.Default.EditNote, contentDescription = "New Chat", tint = cs.onSurfaceVariant)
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
                    when (activeTab) {
                        AppTab.CHAT -> ChatScreen(state, vm, onNavigateTab = { activeTab = it })
                        AppTab.TERMINAL -> TerminalScreen(vm)
                        AppTab.BROWSER -> BrowserScreen(vm) { prompt ->
                            activeTab = AppTab.CHAT
                            vm.sendMessage(prompt)
                        }
                        AppTab.FILES -> FilesRagScreen(state, vm)
                        AppTab.MODELS -> ModelsScreen(state, vm)
                        AppTab.LAB -> ControlLabScreen(state, vm)
                    }
                }
            }
        }
    }
}
