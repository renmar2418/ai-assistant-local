package com.localagent.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.screens.BrowserScreen
import com.localagent.app.ui.screens.FilesRagScreen
import com.localagent.app.ui.screens.TerminalScreen

enum class InChatOverlayTool(val label: String, val subtitle: String) {
    AUXILIARY("Auxiliary Pane", "Artifacts, files changed, subagent worktrees & schedules"),
    BROWSER("Live Browser", "Embedded WebView with agent JS bridge"),
    TERMINAL("Built-in CLI", "Sandboxed utilities, Termux & code runtime"),
    FILES("Workspace Files & RAG", "Authorized folders & local hybrid search")
}

/**
 * Pure Chat-First contextual tool overlay (Hick's Law + Law of Proximity):
 * Surfaces the live interactive WebView Browser, CLI Terminal, or Workspace Files & RAG
 * directly on top of Chat when tapped from an inline tool card, URL citation, or `[+]`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun InChatToolOverlaySheet(
    tool: InChatOverlayTool,
    state: MainUiState,
    vm: MainViewModel,
    onDismiss: () -> Unit,
    onSendToChat: (String) -> Unit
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
                .fillMaxHeight(0.90f)
                .navigationBarsPadding()
                .semantics { testTagsAsResourceId = true }
                .testTag("overlay_sheet_container")
        ) {
            StudioSheetHeader(
                title = tool.label,
                subtitle = tool.subtitle,
                icon = when (tool) {
                    InChatOverlayTool.AUXILIARY -> Icons.Default.DashboardCustomize
                    InChatOverlayTool.BROWSER -> Icons.Default.Public
                    InChatOverlayTool.TERMINAL -> Icons.Default.Terminal
                    InChatOverlayTool.FILES -> Icons.Default.Folder
                },
                onDismiss = onDismiss,
                closeButtonTestTag = if (tool == InChatOverlayTool.BROWSER) "browser_close_button" else null
            )
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (tool) {
                    InChatOverlayTool.AUXILIARY -> AuxiliaryReviewPane(state, vm) { prompt ->
                        onDismiss()
                        onSendToChat(prompt)
                    }
                    InChatOverlayTool.BROWSER -> BrowserScreen(vm) { prompt ->
                        onDismiss()
                        onSendToChat(prompt)
                    }
                    InChatOverlayTool.TERMINAL -> TerminalScreen(vm)
                    InChatOverlayTool.FILES -> FilesRagScreen(state, vm)
                }
            }
        }
    }
}
