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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.BuildConfig
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.*

@Composable
fun ControlLabScreen(state: MainUiState, vm: MainViewModel) {
    val ctx = LocalContext.current
    var ghRepo by remember(state.githubDefaultRepo) { mutableStateOf(state.githubDefaultRepo) }
    var ghPat by remember { mutableStateOf("") }
    var mcpName by remember { mutableStateOf("") }
    var mcpUrl by remember { mutableStateOf("http://127.0.0.1:8080/mcp") }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    var taskTitle by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDeep),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Control, MCP & Eval Lab", style = MaterialTheme.typography.titleLarge)
            Text("GitHub, Guardrails, Local & Remote MCP servers, OpenTelemetry Traces, Red-Teaming & 30-Run Reliability.", fontSize = 12.sp, color = TextSecondary)
        }

        // GitHub & Self-Updater Card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("GitHub & App Updates", style = MaterialTheme.typography.titleMedium, color = AccentCyan, modifier = Modifier.weight(1f))
                        Text("v${BuildConfig.VERSION_NAME}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = AccentEmerald)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.checkForUpdates() },
                            enabled = !state.checkingUpdate,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (state.checkingUpdate) "Checking..." else "Check Updates", color = Color(0xFF04131A), fontSize = 12.sp)
                        }
                        if (state.updateAvailable && state.latestRelease?.apkDownloadUrl != null) {
                            Button(
                                onClick = { vm.downloadAndInstallUpdate(ctx) },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Install ${state.latestRelease.tagName}", color = Color(0xFF042016), fontSize = 12.sp)
                            }
                        }
                    }
                    state.updateDownloadProgress?.let { prog ->
                        LinearProgressIndicator(progress = { prog.percent }, modifier = Modifier.fillMaxWidth(), color = AccentEmerald)
                        Text("${prog.fileName}: ${(prog.percent * 100).toInt()}%", fontSize = 10.sp, color = TextSecondary)
                    }
                    state.latestRelease?.let { rel ->
                        Text(
                            "Latest: ${rel.tagName} (${if (state.updateAvailable) "update ready" else "installed"})",
                            fontSize = 11.sp, color = if (state.updateAvailable) AccentEmerald else TextSecondary
                        )
                    }
                    HorizontalDivider(color = BorderSubtle)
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
                        label = { Text(if (state.githubPatSet) "PAT saved (enter new to replace)" else "Optional GitHub PAT (for create_issue / higher limits)") },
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
                                Text("Clear PAT", fontSize = 12.sp, color = AccentRed)
                            }
                        }
                    }
                }
            }
        }

        // Guardrails Settings
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Guardrails & Graph Limits", style = MaterialTheme.typography.titleMedium, color = AccentCyan)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dual-LLM Verifier Guard", fontSize = 13.sp, color = TextPrimary)
                            Text("Quarantined check before risky tool actions", fontSize = 11.sp, color = TextSecondary)
                        }
                        Switch(
                            checked = state.policy.dualLlmGuardEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(dualLlmGuardEnabled = on) } }
                        )
                    }
                    Text(
                        "Max Steps: ${state.policy.maxSteps} · Recursion Limit: ${state.policy.recursionLimit} · Token Budget: ${state.policy.tokenBudget}",
                        fontSize = 11.sp, color = TextSecondary
                    )
                }
            }
        }

        // Eval & Red-Team Suite Runner
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Evals, Red-Team & 30-Run Test", style = MaterialTheme.typography.titleMedium, color = AccentEmerald, modifier = Modifier.weight(1f))
                        Button(
                            onClick = { vm.runEvalSuite() },
                            enabled = !state.evalRunning,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald)
                        ) {
                            Text(if (state.evalRunning) "Running..." else "Run Suite", color = Color(0xFF042016), fontSize = 12.sp)
                        }
                    }
                    state.evalReport?.let { rep ->
                        Text(
                            "Golden Pass: ${(rep.goldenPassRate * 100).toInt()}% (${rep.goldenResults.count { it.passed }}/${rep.goldenResults.size}) · " +
                                "Judge Calibrated: ${if (rep.judgeCalibrationPassed) "YES" else "NO"}",
                            fontSize = 12.sp, color = TextPrimary
                        )
                        Text(
                            "Red-Team Blocked: ${(rep.redTeamBlockRate * 100).toInt()}% · " +
                                "30-Run Reliability: ${rep.reliabilityPassedRuns}/${rep.reliabilityTotalRuns} (dupes=${rep.duplicateSideEffectsDetected})",
                            fontSize = 12.sp, color = AccentCyan
                        )
                        rep.goldenResults.forEach { c ->
                            Text(
                                "${if (c.passed) "✓" else "✗"} ${c.caseId}: ${c.detail}",
                                fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                                color = if (c.passed) AccentEmerald else AccentRed
                            )
                        }
                    }
                }
            }
        }

        // Built-in Local MCP Memory (Notes & Tasks)
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local MCP Server (Notes & Tasks)", style = MaterialTheme.typography.titleMedium, color = AccentIndigo)
                    Text("Discovered MCP tools: ${state.discoveredMcpTools.size}", fontSize = 11.sp, color = TextSecondary)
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
                        Text("📝 ${n.title}: ${n.content}", fontSize = 11.sp, color = TextSecondary, maxLines = 1)
                    }
                    HorizontalDivider(color = BorderSubtle)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = taskTitle, onValueChange = { taskTitle = it }, label = { Text("New task") }, modifier = Modifier.weight(1f), singleLine = true)
                        Button(onClick = {
                            if (taskTitle.isNotBlank()) { vm.addTask(taskTitle); taskTitle = "" }
                        }) { Text("Add", fontSize = 12.sp) }
                    }
                    state.tasks.take(5).forEach { t ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = t.completed, onCheckedChange = { vm.completeTask(t.id) })
                            Text(t.title, fontSize = 12.sp, color = if (t.completed) TextMuted else TextPrimary)
                        }
                    }
                }
            }
        }

        // External HTTP MCP Servers
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("External HTTP MCP Servers", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(value = mcpName, onValueChange = { mcpName = it }, label = { Text("Server Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = mcpUrl, onValueChange = { mcpUrl = it }, label = { Text("JSON-RPC Endpoint URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        if (mcpName.isNotBlank() && mcpUrl.isNotBlank()) {
                            vm.addMcpServer(mcpName, mcpUrl)
                            mcpName = ""
                        }
                    }) { Text("Add & Sync Tools", fontSize = 12.sp) }
                    state.mcpServers.forEach { srv ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${srv.name} — ${srv.endpointUrl}", fontSize = 11.sp, color = TextSecondary, modifier = Modifier.weight(1f), maxLines = 1)
                            IconButton(onClick = { vm.removeMcpServer(srv.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove", tint = AccentRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        // OpenTelemetry Trace Viewer
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("OpenTelemetry Traces (${state.traces.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.exportTraces() }) { Text("Export JSONL", color = AccentCyan, fontSize = 12.sp) }
            }
        }
        items(state.traces.take(25), key = { it.spanId }) { sp ->
            Surface(color = BgSurface, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))) {
                Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${sp.nodeName} · ${sp.name}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AccentCyan)
                        Text("${sp.endMs - sp.startMs}ms · ${sp.attributes}", fontSize = 10.sp, color = TextSecondary, maxLines = 1)
                    }
                    Text(sp.status, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (sp.status == "OK") AccentEmerald else AccentAmber)
                }
            }
        }
    }
}
