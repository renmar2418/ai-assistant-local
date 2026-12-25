package com.localagent.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.LocalAgentColors

@Composable
fun TerminalScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val lines by vm.terminalLines.collectAsState()
    var cmdInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val termuxInstalled = remember { vm.container.terminalManager.isTermuxInstalled() }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(modifier = Modifier.fillMaxSize().background(ext.terminalBg)) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().background(cs.surface).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Terminal, contentDescription = null, tint = ext.success, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Built-in Terminal", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Text(vm.container.terminalManager.cwd(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1)
            }
            if (termuxInstalled) {
                TextButton(onClick = { vm.launchTermux(cmdInput.ifBlank { "ls -la" }) }) {
                    Text("Termux", color = ext.warning, fontSize = 11.sp)
                }
            }
            IconButton(onClick = { vm.clearTerminal() }) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear", tint = cs.onSurfaceVariant)
            }
        }

        // Quick command chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surface.copy(alpha = 0.85f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("help", "pwd", "ls", "tree", "find", "calc (12+8)*5").forEach { q ->
                Surface(
                    color = cs.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.border(0.75.dp, ext.hairline, RoundedCornerShape(10.dp)).clickable { vm.runTerminalCommand(q) }
                ) {
                    Text(q, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = ext.success, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
        }

        // Console output (always high-contrast dark terminal surface)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(lines, key = { it.id }) { line ->
                val color = when {
                    line.isError -> Color(0xFFF87171)
                    line.isCommand && line.source == "agent" -> Color(0xFF60A5FA)
                    line.isCommand -> Color(0xFF34D399)
                    else -> Color(0xFFE2E8F0)
                }
                Text(
                    line.text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = color
                )
            }
        }

        // Command input bar
        Row(
            modifier = Modifier.fillMaxWidth().background(cs.surface).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("$", fontFamily = FontFamily.Monospace, color = ext.success, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text("Enter command (ls, grep, tree, sh)...", fontSize = 12.sp) }
            )
            FilledIconButton(
                onClick = {
                    if (cmdInput.isNotBlank()) {
                        vm.runTerminalCommand(cmdInput)
                        cmdInput = ""
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.success, contentColor = ext.onSuccess)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Run")
            }
        }
    }
}
