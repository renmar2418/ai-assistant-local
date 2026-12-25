package com.localagent.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.screens.BrowserScreen
import com.localagent.app.ui.screens.FilesRagScreen
import com.localagent.app.ui.screens.TerminalScreen

enum class InChatOverlayTool(val label: String) {
    BROWSER("Live Browser"),
    TERMINAL("Built-in CLI"),
    FILES("Workspace Files & RAG")
}

/**
 * Pure Chat-First contextual tool overlay (Hick's Law + Law of Proximity):
 * Surfaces the live interactive WebView Browser, CLI Terminal, or Workspace Files & RAG
 * directly on top of Chat when tapped from an inline tool card, URL citation, or `[+]`.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
        containerColor = cs.background,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.90f)
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    when (tool) {
                        InChatOverlayTool.BROWSER -> Icons.Default.Public
                        InChatOverlayTool.TERMINAL -> Icons.Default.Terminal
                        InChatOverlayTool.FILES -> Icons.Default.Folder
                    },
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    tool.label,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onBackground,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close overlay", tint = cs.onSurfaceVariant)
                }
            }
            HorizontalDivider()
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (tool) {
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
