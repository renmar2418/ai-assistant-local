package com.localagent.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.components.ExtraKeyAction
import com.localagent.app.ui.components.StickyModifierState
import com.localagent.app.ui.components.TerminalExtraKeyReducer
import com.localagent.app.ui.components.TerminalExtraKeysBar
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors
import kotlinx.coroutines.launch

@Composable
fun TerminalScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val state by vm.uiState.collectAsState()
    val lines by vm.terminalLines.collectAsState()
    var cmdValue by remember { mutableStateOf(TextFieldValue("")) }
    val commandHistory = remember { mutableStateListOf<String>() }
    var historyIndex by remember { mutableIntStateOf(-1) }
    var ctrlState by remember { mutableStateOf(StickyModifierState.OFF) }
    var altState by remember { mutableStateOf(StickyModifierState.OFF) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val termuxInstalled = remember { vm.container.terminalManager.isTermuxInstalled() }
    val shizukuStatus = state.shizukuStatus
    val currentCwd = remember(lines.size) { vm.container.terminalManager.cwd() }
    val showExtraKeys = state.studioPrefs.inputBar.showTerminalExtraKeys

    val autocompleteCandidates = remember(state.workspaceEntries) {
        val builtins = listOf(
            "help", "pwd", "ls", "cd", "tree", "find", "grep", "cat", "head", "tail",
            "wc", "calc", "zip", "unzip", "mkdir", "rm", "cp", "mv", "echo", "env",
            "shizuku", "git status", "git diff", "git log"
        )
        (builtins + state.workspaceEntries.map { it.name }).distinct()
    }

    val submitCommand: () -> Unit = {
        val raw = cmdValue.text.trim()
        if (raw.isNotEmpty()) {
            if (commandHistory.lastOrNull() != raw) {
                commandHistory.add(raw)
                if (commandHistory.size > 100) commandHistory.removeAt(0)
            }
            historyIndex = -1
            if (raw.startsWith("shizuku ", ignoreCase = true)) {
                vm.runShizukuCommand(raw.removePrefix("shizuku ").trim())
            } else {
                vm.runTerminalCommand(raw)
            }
            cmdValue = TextFieldValue("")
            ctrlState = ctrlState.consumeOneShot()
            altState = altState.consumeOneShot()
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ext.terminalBg)
            .imePadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surface)
                .padding(horizontal = StudioSpacing.lg, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Terminal, contentDescription = null, tint = ext.success, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(StudioSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text("Built-in Terminal", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Text(currentCwd, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1)
            }
            if (shizukuStatus.installed) {
                TextButton(onClick = {
                    val target = cmdValue.text.trim().ifBlank { "id && uname -a" }
                    vm.runShizukuCommand(target)
                }) {
                    Text(
                        if (shizukuStatus.binderAlive) "Rish" else "Shizuku",
                        color = if (shizukuStatus.binderAlive) ext.success else ext.warning,
                        fontSize = 11.sp
                    )
                }
            }
            if (termuxInstalled) {
                TextButton(onClick = { vm.launchTermux(cmdValue.text.ifBlank { "ls -la" }) }) {
                    Text("Termux", color = ext.warning, fontSize = 11.sp)
                }
            }
            IconButton(
                onClick = {
                    vm.updateStudioPrefs {
                        it.copy(inputBar = it.inputBar.copy(showTerminalExtraKeys = !it.inputBar.showTerminalExtraKeys))
                    }
                }
            ) {
                Icon(
                    Icons.Default.Keyboard,
                    contentDescription = "Toggle Extra-Keys",
                    tint = if (showExtraKeys) cs.primary else cs.onSurfaceVariant
                )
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
                    shape = RoundedCornerShape(StudioRadii.sm),
                    modifier = Modifier
                        .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                        .clickable { vm.runTerminalCommand(q) }
                ) {
                    Text(q, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = ext.success, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
        }

        // Selectable high-contrast console output using semantic Studio terminal palette
        SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = StudioSpacing.md),
                contentPadding = PaddingValues(vertical = StudioSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(StudioSpacing.xxs)
            ) {
                items(lines, key = { it.id }) { line ->
                    val color = when {
                        line.isError -> ext.terminalError
                        line.isCommand && line.source == "agent" -> ext.terminalCommand
                        line.isCommand -> ext.terminalSuccess
                        else -> ext.terminalText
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
        }

        // Termux-Style 2-Row Extra-Keys Bar (toggleable, persisted in Settings -> Chat Input Bar)
        AnimatedVisibility(visible = showExtraKeys) {
            TerminalExtraKeysBar(
                ctrlState = ctrlState,
                altState = altState,
                onToggleCtrl = { ctrlState = ctrlState.nextTap() },
                onToggleAlt = { altState = altState.nextTap() },
                onKeyPress = { action, isAltLongPress ->
                    when (action) {
                        ExtraKeyAction.ESC -> {
                            cmdValue = TextFieldValue("")
                            historyIndex = -1
                            ctrlState = StickyModifierState.OFF
                            altState = StickyModifierState.OFF
                        }
                        ExtraKeyAction.SLASH -> {
                            val ch = if (isAltLongPress) "\\" else "/"
                            cmdValue = TerminalExtraKeyReducer.insertAtCursor(cmdValue, ch)
                        }
                        ExtraKeyAction.DASH -> {
                            val ch = if (isAltLongPress) "|" else "-"
                            cmdValue = TerminalExtraKeyReducer.insertAtCursor(cmdValue, ch)
                        }
                        ExtraKeyAction.HOME -> {
                            cmdValue = if (isAltLongPress) {
                                TerminalExtraKeyReducer.insertAtCursor(cmdValue, "~")
                            } else {
                                cmdValue.copy(selection = TextRange(0))
                            }
                        }
                        ExtraKeyAction.END -> {
                            cmdValue = if (isAltLongPress) {
                                TerminalExtraKeyReducer.insertAtCursor(cmdValue, "$")
                            } else {
                                cmdValue.copy(selection = TextRange(cmdValue.text.length))
                            }
                        }
                        ExtraKeyAction.TAB -> {
                            cmdValue = TerminalExtraKeyReducer.autocompleteToken(cmdValue, autocompleteCandidates)
                        }
                        ExtraKeyAction.LEFT -> {
                            cmdValue = TerminalExtraKeyReducer.moveCursorLeft(
                                cmdValue,
                                byWord = ctrlState.isActive || altState.isActive
                            )
                        }
                        ExtraKeyAction.RIGHT -> {
                            cmdValue = TerminalExtraKeyReducer.moveCursorRight(
                                cmdValue,
                                byWord = ctrlState.isActive || altState.isActive
                            )
                        }
                        ExtraKeyAction.UP -> {
                            if (commandHistory.isNotEmpty()) {
                                historyIndex = if (historyIndex < 0) {
                                    commandHistory.lastIndex
                                } else {
                                    (historyIndex - 1).coerceAtLeast(0)
                                }
                                val entry = commandHistory[historyIndex]
                                cmdValue = TextFieldValue(entry, TextRange(entry.length))
                            }
                        }
                        ExtraKeyAction.DOWN -> {
                            if (commandHistory.isNotEmpty() && historyIndex >= 0) {
                                if (historyIndex < commandHistory.lastIndex) {
                                    historyIndex += 1
                                    val entry = commandHistory[historyIndex]
                                    cmdValue = TextFieldValue(entry, TextRange(entry.length))
                                } else {
                                    historyIndex = -1
                                    cmdValue = TextFieldValue("")
                                }
                            }
                        }
                        ExtraKeyAction.PGUP -> {
                            scope.launch {
                                val target = (listState.firstVisibleItemIndex - 12).coerceAtLeast(0)
                                listState.animateScrollToItem(target)
                            }
                        }
                        ExtraKeyAction.PGDN -> {
                            scope.launch {
                                if (lines.isNotEmpty()) {
                                    val target = (listState.firstVisibleItemIndex + 12).coerceAtMost(lines.lastIndex)
                                    listState.animateScrollToItem(target)
                                }
                            }
                        }
                        ExtraKeyAction.CTRL, ExtraKeyAction.ALT -> Unit
                    }
                    ctrlState = ctrlState.consumeOneShot()
                    altState = altState.consumeOneShot()
                }
            )
        }

        // Command input bar with CTRL/ALT shortcut interception and IME Send action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.surface)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
        ) {
            Text("$", fontFamily = FontFamily.Monospace, color = ext.success, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            OutlinedTextField(
                value = cmdValue,
                onValueChange = { incoming ->
                    val added = if (incoming.text.length == cmdValue.text.length + 1 &&
                        (ctrlState.isActive || altState.isActive)
                    ) {
                        val pos = (incoming.selection.start - 1).coerceIn(0, incoming.text.lastIndex)
                        incoming.text.substring(pos, pos + 1)
                    } else null
                    if (added != null) {
                        val (nextVal, consumed) = TerminalExtraKeyReducer.applyTextInput(
                            current = cmdValue,
                            insertedText = added,
                            ctrlState = ctrlState,
                            altState = altState,
                            onClearTerminal = { vm.clearTerminal() },
                            onCancelInput = { historyIndex = -1 }
                        )
                        cmdValue = if (consumed) nextVal else incoming
                        ctrlState = ctrlState.consumeOneShot()
                        altState = altState.consumeOneShot()
                    } else {
                        cmdValue = incoming
                    }
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                placeholder = { Text("Enter command (ls, grep, tree, shizuku)...", fontSize = 12.sp) }
            )
            FilledIconButton(
                onClick = submitCommand,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.success, contentColor = ext.onSuccess)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Run")
            }
        }
    }
}
