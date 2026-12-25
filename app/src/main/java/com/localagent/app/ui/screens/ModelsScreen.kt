package com.localagent.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.*

@Composable
fun ModelsScreen(state: MainUiState, vm: MainViewModel) {
    var hfQuery by remember { mutableStateOf("qwen2.5 gguf") }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("custom-model.gguf") }
    var apiBaseUrl by remember(state.llmConfig.baseUrl) { mutableStateOf(state.llmConfig.baseUrl) }
    var apiModel by remember(state.llmConfig.modelName) { mutableStateOf(state.llmConfig.modelName) }
    var apiKey by remember(state.llmConfig.apiKey) { mutableStateOf(state.llmConfig.apiKey) }

    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLocalGguf(uri)
    }

    val totalGb = state.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
    val availGb = state.availRamBytes / (1024.0 * 1024.0 * 1024.0)

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDeep),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Offline Model Library", style = MaterialTheme.typography.titleLarge)
            Text("Choose & download Gemma, Qwen, Llama, Phi, or ANY Hugging Face .gguf model.", fontSize = 12.sp, color = TextSecondary)
        }

        // Device RAM + Native Engine Status
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("On-Device Engine", style = MaterialTheme.typography.titleMedium, color = AccentCyan)
                        Text(
                            if (state.nativeBackendCompiled) "llama.cpp READY" else "BRIDGE READY",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (state.nativeBackendCompiled) AccentEmerald else AccentAmber
                        )
                    }
                    Text(
                        "Device RAM: ${"%.1f".format(availGb)} GB free / ${"%.1f".format(totalGb)} GB total",
                        fontSize = 12.sp, color = TextSecondary
                    )
                    if (!state.nativeBackendCompiled) {
                        Text(
                            "Run scripts/setup-llama-cpp.ps1 and rebuild APK to compile full llama.cpp inference. Downloads & imports work now.",
                            fontSize = 11.sp, color = AccentAmber
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { ggufPicker.launch(arrayOf("*/*")) },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Import .gguf", color = Color(0xFF04131A), fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { showDirectUrlDialog = true }, modifier = Modifier.weight(1f)) {
                            Text("Direct URL", color = AccentEmerald, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Active download progress
        state.activeDownload?.let { prog ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = BgSurface), modifier = Modifier.fillMaxWidth().border(1.dp, AccentCyan, RoundedCornerShape(12.dp))) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Downloading: ${prog.fileName}", fontSize = 12.sp, color = AccentCyan, modifier = Modifier.weight(1f), maxLines = 1)
                            IconButton(onClick = { vm.cancelDownload() }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Pause", tint = AccentRed, modifier = Modifier.size(16.dp))
                            }
                        }
                        LinearProgressIndicator(progress = { prog.percent }, modifier = Modifier.fillMaxWidth(), color = AccentCyan)
                        Text(
                            "${prog.bytesDownloaded / (1024 * 1024)} MB / ${prog.totalBytes / (1024 * 1024)} MB (${(prog.percent * 100).toInt()}%)",
                            fontSize = 11.sp, color = TextSecondary
                        )
                    }
                }
            }
        }

        // Provider Switcher
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Active Inference Provider", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ModelProviderType.entries.forEach { pType ->
                            val selected = state.llmConfig.providerType == pType
                            FilterChip(
                                selected = selected,
                                onClick = { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) },
                                label = { Text(pType.label.substringBefore(" "), fontSize = 11.sp) }
                            )
                        }
                    }
                    if (state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE) {
                        OutlinedTextField(value = apiBaseUrl, onValueChange = { apiBaseUrl = it }, label = { Text("Base URL (Ollama/LM Studio/API)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = apiModel, onValueChange = { apiModel = it }, label = { Text("Model Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key (optional for LAN)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Button(onClick = {
                            vm.updateLlmConfig(state.llmConfig.copy(baseUrl = apiBaseUrl, modelName = apiModel, apiKey = apiKey))
                        }) { Text("Save Endpoint") }
                    }
                }
            }
        }

        // Installed models on device
        if (state.installedModels.isNotEmpty()) {
            item { Text("Installed On Device (${state.installedModels.size})", style = MaterialTheme.typography.titleMedium, color = AccentEmerald) }
            items(state.installedModels, key = { it.id }) { m ->
                Surface(color = BgCard, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().border(1.dp, if (m.isActive) AccentEmerald else BorderSubtle, RoundedCornerShape(10.dp))) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(m.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text("${m.quant} · ${m.sizeBytes / (1024 * 1024)} MB", fontSize = 11.sp, color = TextSecondary)
                        }
                        if (state.loadedGgufPath == m.filePath) {
                            TextButton(onClick = { vm.unloadGgufModel() }) { Text("Unload", color = AccentAmber, fontSize = 12.sp) }
                        } else {
                            TextButton(onClick = { vm.loadGgufModel(m) }) { Text("Load", color = AccentEmerald, fontSize = 12.sp) }
                        }
                        IconButton(onClick = { vm.deleteLocalModel(m) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = AccentRed, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Live Hugging Face GGUF Search
        item {
            Spacer(Modifier.height(4.dp))
            Text("Search Any GGUF on Hugging Face", style = MaterialTheme.typography.titleMedium, color = AccentIndigo)
            Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = hfQuery,
                    onValueChange = { hfQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Search gemma, qwen, llama, mistral...", fontSize = 12.sp) }
                )
                Button(onClick = { vm.searchHuggingFace(hfQuery) }, enabled = !state.hfSearching) {
                    Text(if (state.hfSearching) "..." else "Search", fontSize = 12.sp)
                }
            }
        }

        items(state.hfSearchResults, key = { it.repoId }) { repo ->
            val files = state.hfRepoFiles[repo.repoId]
            Surface(color = BgCard, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(repo.repoId, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentCyan)
                            Text("↓ ${repo.downloads} · ♥ ${repo.likes}", fontSize = 10.sp, color = TextSecondary)
                        }
                        TextButton(onClick = { vm.loadRepoFiles(repo.repoId) }) {
                            Text(if (files == null) "Files" else "Refresh", fontSize = 11.sp)
                        }
                    }
                    files?.take(8)?.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "${f.fileName} (${f.sizeBytes / (1024 * 1024)} MB)",
                                fontSize = 11.sp, color = TextSecondary, modifier = Modifier.weight(1f), maxLines = 1
                            )
                            TextButton(onClick = {
                                vm.downloadModel("hf-${repo.repoId}-${f.fileName}", f.fileName.removeSuffix(".gguf"), f.fileName, f.downloadUrl)
                            }) { Text("Download", fontSize = 11.sp, color = AccentEmerald) }
                        }
                    }
                }
            }
        }

        // Curated Quick Picks
        item { Text("Curated Starter Library", style = MaterialTheme.typography.titleMedium, color = AccentCyan) }
        items(state.curatedModels, key = { it.id }) { entry ->
            val ramWarn = entry.recommendedRamGb > totalGb.toInt() + 1
            Surface(color = BgCard, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${entry.displayName} (${entry.quant})", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text("${entry.approxSizeGb} GB · Rec ${entry.recommendedRamGb}GB+ RAM", fontSize = 11.sp, color = if (ramWarn) AccentAmber else AccentEmerald)
                        }
                        Button(
                            onClick = { vm.downloadModel(entry.id, entry.displayName, entry.fileName, entry.downloadUrl) },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)
                        ) {
                            Text("Get", color = Color(0xFF04131A), fontSize = 12.sp)
                        }
                    }
                    Text(entry.description, fontSize = 12.sp, color = TextSecondary)
                }
            }
        }
    }

    if (showDirectUrlDialog) {
        AlertDialog(
            onDismissRequest = { showDirectUrlDialog = false },
            title = { Text("Download .gguf from URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = customName, onValueChange = { customName = it }, label = { Text("Filename (.gguf)") })
                    OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Direct HuggingFace / HTTP URL") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (customUrl.isNotBlank()) {
                        vm.downloadModel("url-${System.currentTimeMillis()}", customName.removeSuffix(".gguf"), customName, customUrl)
                    }
                    showDirectUrlDialog = false
                }) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { showDirectUrlDialog = false }) { Text("Cancel") } }
        )
    }
}
