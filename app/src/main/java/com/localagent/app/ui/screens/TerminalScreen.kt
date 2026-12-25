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
import com.localagent.app.ui.theme.*

@Composable
fun TerminalScreen(vm: MainViewModel) {
    val lines by vm.terminalLines.collectAsState()
    var cmdInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val termuxInstalled = remember { vm.container.terminalManager.isTermuxInstalled() }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(modifier = Modifier.fillMaxSize().background(BgDeep)) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().background(BgSurface).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Terminal, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Built-in Terminal", style = MaterialTheme.typography.titleMedium)
                Text(vm.container.terminalManager.cwd(), fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = TextSecondary, maxLines = 1)
            }
            if (termuxInstalled) {
                TextButton(onClick = { vm.launchTermux(cmdInput.ifBlank { "ls -la" }) }) {
                    Text("Termux", color = AccentAmber, fontSize = 11.sp)
                }
            }
            IconButton(onClick = { vm.clearTerminal() }) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear", tint = TextSecondary)
            }
        }

        // Quick command chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("help", "pwd", "ls", "tree", "find", "calc (12+8)*5").forEach { q ->
                Surface(
                    color = BgCard,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.border(1.dp, BorderSubtle, RoundedCornerShape(10.dp)).clickable { vm.runTerminalCommand(q) }
                ) {
                    Text(q, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AccentEmerald, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
        }

        // Console output
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
            contentPadding = PaddingValues(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(lines, key = { it.id }) { line ->
                val color = when {
                    line.isError -> AccentRed
                    line.isCommand && line.source == "agent" -> AccentCyan
                    line.isCommand -> AccentEmerald
                    else -> TextPrimary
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
            modifier = Modifier.fillMaxWidth().background(BgSurface).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("$", fontFamily = FontFamily.Monospace, color = AccentEmerald, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Enter command (e.g. ls, grep, tree, sh)...", fontSize = 12.sp, color = TextMuted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentEmerald,
                    unfocusedBorderColor = BorderSubtle,
                    focusedContainerColor = BgCard,
                    unfocusedContainerColor = BgCard,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )
            FilledIconButton(
                onClick = {
                    if (cmdInput.isNotBlank()) {
                        vm.runTerminalCommand(cmdInput)
                        cmdInput = ""
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentEmerald)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Run", tint = Color(0xFF042016))
            }
        }
    }
}
