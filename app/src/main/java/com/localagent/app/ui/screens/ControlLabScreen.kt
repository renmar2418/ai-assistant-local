package com.localagent.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.BuildConfig
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.ThemePreference

@Composable
fun ControlLabScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    var ghRepo by remember(state.githubDefaultRepo) { mutableStateOf(state.githubDefaultRepo) }
    var ghPat by remember { mutableStateOf("") }
    var mcpName by remember { mutableStateOf("") }
    var mcpUrl by remember { mutableStateOf("http://127.0.0.1:8080/mcp") }
    var mcpAuth by remember { mutableStateOf("") }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    var taskTitle by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(cs.background),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Control, MCP & Eval Lab", style = MaterialTheme.typography.titleLarge, color = cs.onBackground)
            Text("Appearance, GitHub, Guardrails, MCP servers, OpenTelemetry Traces, Red-Teaming & 30-Run Reliability.", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }

        // Appearance Theme Card (4 Studio Themes: System, Obsidian Dark, Warm Paper, OLED Black)
        item {
            val haptics = LocalHapticFeedback.current
            StudioCard {
                Text("Appearance", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                Text("Editorial Minimalist Studio palette with dynamic system bar contrast.", fontSize = 11.5.sp, color = cs.onSurfaceVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemePreference.entries.forEach { pref ->
                        FilterChip(
                            selected = state.themePreference == pref,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.setThemePreference(pref)
                            },
                            label = { Text(pref.label, fontSize = 12.sp) }
                        )
                    }
                }
            }
        }

        // GitHub & Self-Updater Card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("GitHub & App Updates", style = MaterialTheme.typography.titleMedium, color = cs.primary, modifier = Modifier.weight(1f))
                        Text("v${BuildConfig.VERSION_NAME}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = ext.success)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.checkForUpdates() },
                            enabled = !state.checkingUpdate,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (state.checkingUpdate) "Checking..." else "Check Updates", fontSize = 12.sp)
                        }
                        if (state.updateAvailable && state.latestRelease?.apkDownloadUrl != null) {
                            Button(
                                onClick = { vm.downloadAndInstallUpdate(ctx) },
                                colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Install ${state.latestRelease.tagName}", fontSize = 12.sp)
                            }
                        }
                    }
                    state.updateDownloadProgress?.let { prog ->
                        LinearProgressIndicator(progress = { prog.percent }, modifier = Modifier.fillMaxWidth(), color = ext.success)
                        Text("${prog.fileName}: ${(prog.percent * 100).toInt()}%", fontSize = 10.sp, color = cs.onSurfaceVariant)
                    }
                    state.latestRelease?.let { rel ->
                        Text(
                            "Latest: ${rel.tagName} (${if (state.updateAvailable) "update ready" else "installed"})",
                            fontSize = 11.sp, color = if (state.updateAvailable) ext.success else cs.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(color = ext.hairline)
                    OutlinedTextField(
                        value = ghRepo,
                        onValueChange = { ghRepo = it },
                        label = { Text("Default GitHub repo (owner/repo)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ghPat,
                        onValueChange = { ghPat = it },
                        label = { Text(if (state.githubPatSet) "PAT saved (enter new to replace)" else "Optional GitHub PAT") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            vm.saveGitHubConfig(ghRepo, ghPat.takeIf { it.isNotBlank() })
                            ghPat = ""
                        }) { Text("Save GitHub", fontSize = 12.sp) }
                        if (state.githubPatSet) {
                            OutlinedButton(onClick = { vm.clearGitHubPat() }) {
                                Text("Clear PAT", fontSize = 12.sp, color = ext.danger)
                            }
                        }
                    }
                }
            }
        }

        // Guardrails Settings
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Guardrails & Graph Limits", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dual-LLM Verifier Guard", fontSize = 13.sp, color = cs.onSurface)
                            Text("Quarantined check before risky tool actions", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = state.policy.dualLlmGuardEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(dualLlmGuardEnabled = on) } }
                        )
                    }
                    Text(
                        "Max Steps: ${state.policy.maxSteps} · Recursion Limit: ${state.policy.recursionLimit} · Token Budget: ${state.policy.tokenBudget}",
                        fontSize = 11.sp, color = cs.onSurfaceVariant
                    )
                }
            }
        }

        // Eval & Red-Team Suite Runner
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Evals, Red-Team & 30-Run Test", style = MaterialTheme.typography.titleMedium, color = ext.success, modifier = Modifier.weight(1f))
                        Button(
                            onClick = { vm.runEvalSuite() },
                            enabled = !state.evalRunning,
                            colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (state.evalRunning) "Running..." else "Run Suite", fontSize = 12.sp)
                        }
                    }
                    state.evalReport?.let { rep ->
                        Text(
                            "Golden Pass: ${(rep.goldenPassRate * 100).toInt()}% (${rep.goldenResults.count { it.passed }}/${rep.goldenResults.size}) · " +
                                "Judge Calibrated: ${if (rep.judgeCalibrationPassed) "YES" else "NO"}",
                            fontSize = 12.sp, color = cs.onSurface
                        )
                        Text(
                            "Red-Team Blocked: ${(rep.redTeamBlockRate * 100).toInt()}% · " +
                                "30-Run Reliability: ${rep.reliabilityPassedRuns}/${rep.reliabilityTotalRuns} (dupes=${rep.duplicateSideEffectsDetected})",
                            fontSize = 12.sp, color = cs.primary
                        )
                        rep.goldenResults.forEach { c ->
                            Text(
                                "${if (c.passed) "✓" else "✗"} ${c.caseId}: ${c.detail}",
                                fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                                color = if (c.passed) ext.success else ext.danger
                            )
                        }
                    }
                }
            }
        }

        // Built-in Local MCP Memory (Notes & Tasks)
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local MCP Server (Notes & Tasks)", style = MaterialTheme.typography.titleMedium, color = cs.tertiary)
                    Text("Discovered MCP tools: ${state.discoveredMcpTools.size}", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = noteTitle, onValueChange = { noteTitle = it }, label = { Text("Note title") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = noteBody, onValueChange = { noteBody = it }, label = { Text("Body") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    Button(onClick = {
                        if (noteTitle.isNotBlank()) {
                            vm.addNote(noteTitle, noteBody)
                            noteTitle = ""; noteBody = ""
                        }
                    }) { Text("Save Note", fontSize = 12.sp) }
                    state.notes.take(4).forEach { n ->
                        Text("📝 ${n.title}: ${n.content}", fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1)
                    }
                    HorizontalDivider(color = ext.hairline)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = taskTitle, onValueChange = { taskTitle = it }, label = { Text("New task") }, modifier = Modifier.weight(1f), singleLine = true)
                        Button(onClick = {
                            if (taskTitle.isNotBlank()) { vm.addTask(taskTitle); taskTitle = "" }
                        }) { Text("Add", fontSize = 12.sp) }
                    }
                    state.tasks.take(5).forEach { t ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = t.completed, onCheckedChange = { vm.completeTask(t.id) })
                            Text(t.title, fontSize = 12.sp, color = if (t.completed) cs.onSurfaceVariant else cs.onSurface)
                        }
                    }
                }
            }
        }

        // External HTTP MCP Servers
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("External HTTP MCP Servers", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
                        TextButton(onClick = { vm.syncMcpServers() }) { Text("Sync", fontSize = 12.sp) }
                    }
                    OutlinedTextField(value = mcpName, onValueChange = { mcpName = it }, label = { Text("Server Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = mcpUrl, onValueChange = { mcpUrl = it }, label = { Text("JSON-RPC Endpoint URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = mcpAuth, onValueChange = { mcpAuth = it }, label = { Text("Bearer Token / Auth Header (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        if (mcpName.isNotBlank() && mcpUrl.isNotBlank()) {
                            vm.addMcpServer(mcpName, mcpUrl, mcpAuth)
                            mcpName = ""
                            mcpAuth = ""
                        }
                    }) { Text("Add & Sync Tools", fontSize = 12.sp) }
                    state.mcpServers.forEach { srv ->
                        val health = state.mcpServerHealth[srv.id]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${srv.name} — ${srv.endpointUrl}", fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1)
                                if (health != null) {
                                    val statusText = if (health.ok) {
                                        "OK · ${health.toolCount} tools (${health.latencyMs}ms)"
                                    } else {
                                        "ERR: ${health.lastError.orEmpty()}"
                                    }
                                    Text(
                                        statusText,
                                        fontSize = 10.sp,
                                        color = if (health.ok) ext.success else ext.danger,
                                        maxLines = 2
                                    )
                                }
                            }
                            IconButton(onClick = { vm.removeMcpServer(srv.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove", tint = ext.danger, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        // OpenTelemetry Trace Viewer
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("OpenTelemetry Traces (${state.traces.size})", style = MaterialTheme.typography.titleMedium, color = cs.onBackground, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.exportTraces() }) { Text("Export JSONL", color = cs.primary, fontSize = 12.sp) }
            }
        }
        items(state.traces.take(25), key = { it.spanId }) { sp ->
            Surface(color = cs.surface, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(10.dp))) {
                Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${sp.nodeName} · ${sp.name}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = cs.primary)
                        Text("${sp.endMs - sp.startMs}ms · ${sp.attributes}", fontSize = 10.sp, color = cs.onSurfaceVariant, maxLines = 1)
                    }
                    Text(sp.status, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (sp.status == "OK") ext.success else ext.warning)
                }
            }
        }
    }
}
