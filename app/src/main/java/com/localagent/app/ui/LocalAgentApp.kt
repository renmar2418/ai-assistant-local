package com.localagent.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localagent.app.ui.screens.*
import com.localagent.app.ui.theme.LocalAgentTheme

enum class AppTab(val label: String, val icon: ImageVector) {
    CHAT("Chat", Icons.AutoMirrored.Filled.Chat),
    TERMINAL("Shell", Icons.Default.Terminal),
    BROWSER("Web", Icons.Default.Public),
    FILES("Files", Icons.Default.Folder),
    MODELS("Models", Icons.Default.Memory),
    LAB("Lab", Icons.Default.Tune)
}

@Composable
fun LocalAgentApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    var activeTab by remember { mutableStateOf(AppTab.CHAT) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusBanner) {
        state.statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    LocalAgentTheme(preference = state.themePreference) {
        val cs = MaterialTheme.colorScheme
        Scaffold(
            containerColor = cs.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                NavigationBar(
                    containerColor = cs.surface,
                    tonalElevation = 0.dp
                ) {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label, fontSize = 10.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = cs.primary,
                                selectedTextColor = cs.primary,
                                indicatorColor = cs.primaryContainer,
                                unselectedIconColor = cs.onSurfaceVariant,
                                unselectedTextColor = cs.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                when (activeTab) {
                    AppTab.CHAT -> ChatScreen(state, vm)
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
