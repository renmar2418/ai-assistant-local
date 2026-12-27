package com.localagent.app.ui.screens

import androidx.compose.runtime.Composable
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel

/**
 * Backward-compatible entry point delegating to the streamlined consumer [SettingsScreen],
 * where MCP controls and Eval Lab live cleanly inside Settings and Advanced & Diagnostics.
 */
@Composable
fun ControlLabScreen(state: MainUiState, vm: MainViewModel) {
    SettingsScreen(state = state, vm = vm)
}
