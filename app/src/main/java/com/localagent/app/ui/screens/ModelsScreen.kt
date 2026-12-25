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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.PerformancePreset
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.LocalAgentColors

@Composable
fun ModelsScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    var selectedTab by remember { mutableIntStateOf(if (state.installedModels.isNotEmpty()) 0 else 1) }
    var hfQuery by remember { mutableStateOf("qwen2.5") }
    var hfTokenInput by remember { mutableStateOf("") }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("custom-model.gguf") }
    var apiBaseUrl by remember(state.llmConfig.baseUrl) { mutableStateOf(state.llmConfig.baseUrl) }
    var apiModel by remember(state.llmConfig.modelName) { mutableStateOf(state.llmConfig.modelName) }
    var apiKey by remember(state.llmConfig.apiKey) { mutableStateOf(state.llmConfig.apiKey) }

    val ggufPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLocalGguf(uri)
    }
    val loraPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.applyLoraFromUri(uri)
    }

    val totalGb = state.totalRamBytes / (1024.0 * 1024.0 * 1024.0)
    val availGb = state.availRamBytes / (1024.0 * 1024.0 * 1024.0)
    val installedIds = remember(state.installedModels) { state.installedModels.map { it.id }.toSet() }
    val installedUrls = remember(state.installedModels) { state.installedModels.map { it.sourceUrl }.toSet() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
    ) {
        // Header + RAM & Backend Pill
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Models", style = MaterialTheme.typography.titleLarge, color = cs.onBackground, modifier = Modifier.weight(1f))
                Surface(
                    color = (if (state.nativeBackendCompiled) ext.success else ext.warning).copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        if (state.nativeBackendCompiled) "llama.cpp READY" else "BRIDGE READY",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.nativeBackendCompiled) ext.success else ext.warning,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Text(
                "RAM: ${"%.1f".format(availGb)} GB free / ${"%.1f".format(totalGb)} GB total · Active: ${state.llmConfig.providerType.label}",
                fontSize = 12.sp,
                color = cs.onSurfaceVariant
            )

            // Active / Failed Download Card (with Pause / Retry / Dismiss)
            state.activeDownload?.let { prog ->
                val isErr = prog.error != null
                Surface(
                    color = if (isErr) ext.danger.copy(alpha = 0.10f) else cs.surface,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, if (isErr) ext.danger else cs.primary, RoundedCornerShape(14.dp))
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (isErr) "Failed: ${prog.fileName}" else "Downloading: ${prog.fileName}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isErr) ext.danger else cs.primary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isErr) {
                                TextButton(onClick = { vm.retryLastDownload() }) { Text("Retry", fontSize = 11.sp) }
                                IconButton(onClick = { vm.dismissDownload() }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                }
                            } else {
                                IconButton(onClick = { vm.cancelDownload() }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Pause, contentDescription = "Pause", tint = ext.warning, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        if (isErr) {
                            Text(prog.error.orEmpty(), fontSize = 11.sp, color = ext.danger)
                        } else {
                            if (prog.totalBytes > 0L) {
                                LinearProgressIndicator(progress = { prog.percent }, modifier = Modifier.fillMaxWidth(), color = cs.primary)
                                Text(
                                    "${prog.bytesDownloaded / (1024 * 1024)} MB / ${prog.totalBytes / (1024 * 1024)} MB (${(prog.percent * 100).toInt()}%)",
                                    fontSize = 11.sp,
                                    color = cs.onSurfaceVariant
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cs.primary)
                                Text("${prog.bytesDownloaded / (1024 * 1024)} MB downloaded...", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

        // 3-Tab Switcher
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = cs.surface,
            contentColor = cs.primary
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Installed (${state.installedModels.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Discover", fontSize = 12.sp) }
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text("Providers", fontSize = 12.sp) }
            )
        }

        // Tab Contents
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (selectedTab) {
                // --- INSTALLED TAB ---
                0 -> {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { ggufPicker.launch(arrayOf("*/*")) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Import .gguf", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { showDirectUrlDialog = true },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Direct URL", fontSize = 12.sp)
                            }
                        }
                    }

                    // Speed Preset Card (ARMv8.2 SIMD · Flash Attn · Q8 KV)
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = cs.surface),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Speed Preset", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
                                    Text(
                                        "ARMv8.2 SIMD · Flash Attn · Q8 KV",
                                        fontSize = 10.sp,
                                        color = ext.success,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PerformancePreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = state.llmConfig.performancePreset == preset,
                                            onClick = { vm.applyPerformancePreset(preset) },
                                            label = { Text(preset.label, fontSize = 12.sp) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                Text(
                                    "${state.llmConfig.threads} decode / ${state.llmConfig.prefillThreads} prefill threads · ctx ${state.llmConfig.contextLength}",
                                    fontSize = 11.sp,
                                    color = cs.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (state.installedModels.isEmpty()) {
                        item {
                            Surface(
                                color = cs.surfaceVariant.copy(alpha = 0.5f),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Memory, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(32.dp))
                                    Text("No offline .gguf models installed yet", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                    Text("Open Discover to download Gemma, Qwen, Llama, or any Hugging Face GGUF.", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                    TextButton(onClick = { selectedTab = 1 }) { Text("Browse Models") }
                                }
                            }
                        }
                    } else {
                        items(state.installedModels, key = { it.id }) { m ->
                            val isLoaded = state.loadedGgufPath == m.filePath
                            val isLoading = state.loadingModelId == m.id
                            Surface(
                                color = cs.surface,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, if (isLoaded) ext.success else ext.hairline, RoundedCornerShape(14.dp))
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(m.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Text("${m.quant} · ${m.sizeBytes / (1024 * 1024)} MB", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                    if (isLoading) {
                                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                    } else if (isLoaded) {
                                        TextButton(onClick = { vm.unloadGgufModel() }) {
                                            Text("Unload", color = ext.warning, fontSize = 12.sp)
                                        }
                                    } else {
                                        Button(
                                            onClick = { vm.loadGgufModel(m) },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                        ) { Text("Load", fontSize = 12.sp) }
                                    }
                                    IconButton(onClick = { vm.deleteLocalModel(m) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = ext.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Optional LoRA Adapter card (Skill 9: Domain fine-tuning adapter)
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = cs.surface),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("LoRA Adapter (Optional)", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                Text(
                                    if (state.loadedLoraPath.isNotBlank()) "Active: ${state.loadedLoraPath.substringAfterLast('/')}"
                                    else "Attach a small .gguf LoRA adapter on top of your loaded base model.",
                                    fontSize = 11.sp,
                                    color = if (state.loadedLoraPath.isNotBlank()) ext.success else cs.onSurfaceVariant
                                )
                                Text("Adapter Scale: ${"%.2f".format(state.loraScale)}", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.loraScale,
                                    onValueChange = { vm.setLoraScale(it) },
                                    valueRange = 0.2f..1.5f
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { loraPicker.launch(arrayOf("*/*")) },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Import & Apply LoRA", fontSize = 12.sp) }
                                    if (state.loadedLoraPath.isNotBlank()) {
                                        TextButton(onClick = { vm.clearLora() }) {
                                            Text("Clear", color = ext.danger, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // --- DISCOVER TAB ---
                1 -> {
                    item {
                        Text("Search Hugging Face GGUF", style = MaterialTheme.typography.titleMedium, color = cs.onBackground)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = hfQuery,
                                onValueChange = { hfQuery = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                placeholder = { Text("gemma, qwen, llama, mistral...", fontSize = 12.sp) }
                            )
                            Button(
                                onClick = { vm.searchHuggingFace(hfQuery) },
                                enabled = !state.hfSearching,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (state.hfSearching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = cs.onPrimary)
                                else Text("Search", fontSize = 12.sp)
                            }
                        }
                    }

                    items(state.hfSearchResults, key = { it.repoId }) { repo ->
                        val files = state.hfRepoFiles[repo.repoId]
                        val loadingFiles = state.loadingRepoFilesId == repo.repoId
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(repo.repoId, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
                                        Text("↓ ${repo.downloads} · ♥ ${repo.likes}", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                    if (loadingFiles) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    } else {
                                        TextButton(onClick = { vm.loadRepoFiles(repo.repoId) }) {
                                            Text(if (files == null) "Files" else "Refresh", fontSize = 12.sp)
                                        }
                                    }
                                }
                                if (files != null && files.isEmpty()) {
                                    Text("No .gguf files found in this repo.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                }
                                files?.take(10)?.forEach { f ->
                                    val isShard = f.fileName.contains(Regex("-\\d{5}-of-\\d{5}"))
                                    val isInstalled = f.downloadUrl in installedUrls
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            "${f.fileName.substringAfterLast('/')} (${f.sizeBytes / (1024 * 1024)} MB)${if (isShard) " [shard]" else ""}",
                                            fontSize = 11.sp,
                                            color = if (isShard) ext.warning else cs.onSurfaceVariant,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (isInstalled) {
                                            Text("Installed", fontSize = 11.sp, color = ext.success, fontWeight = FontWeight.SemiBold)
                                        } else {
                                            TextButton(onClick = {
                                                vm.downloadModel(
                                                    "hf-${repo.repoId}-${f.fileName}",
                                                    f.fileName.substringAfterLast('/').removeSuffix(".gguf"),
                                                    f.fileName,
                                                    f.downloadUrl
                                                )
                                            }) { Text("Get", fontSize = 11.sp, color = cs.primary) }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Spacer(Modifier.height(4.dp))
                        Text("Curated Starter Library (Verified)", style = MaterialTheme.typography.titleMedium, color = cs.onBackground)
                    }
                    items(state.curatedModels, key = { it.id }) { entry ->
                        val ramWarn = entry.recommendedRamGb > totalGb.toInt() + 1
                        val isInstalled = entry.id in installedIds || entry.downloadUrl in installedUrls
                        val isDownloading = state.activeDownload?.modelId == entry.id && state.activeDownload.isRunning
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, if (isInstalled) ext.success.copy(alpha = 0.6f) else ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${entry.displayName} (${entry.quant})", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                "${entry.approxSizeGb} GB · Rec ${entry.recommendedRamGb}GB+ RAM",
                                                fontSize = 11.sp,
                                                color = if (ramWarn) ext.warning else ext.success
                                            )
                                            if ("Fast on Phone" in entry.tags) {
                                                Surface(
                                                    color = ext.success.copy(alpha = 0.14f),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Text(
                                                        "Fast on Phone",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = ext.success,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    when {
                                        isInstalled -> {
                                            OutlinedButton(onClick = { selectedTab = 0 }, shape = RoundedCornerShape(10.dp)) {
                                                Text("Installed", color = ext.success, fontSize = 12.sp)
                                            }
                                        }
                                        isDownloading -> {
                                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                        }
                                        else -> {
                                            Button(
                                                onClick = { vm.downloadModel(entry.id, entry.displayName, entry.fileName, entry.downloadUrl) },
                                                shape = RoundedCornerShape(10.dp)
                                            ) { Text("Get", fontSize = 12.sp) }
                                        }
                                    }
                                }
                                Text(entry.description, fontSize = 12.sp, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }

                // --- PROVIDERS TAB ---
                2 -> {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Active Inference Provider", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                ModelProviderType.entries.forEach { pType ->
                                    val selected = state.llmConfig.providerType == pType
                                    Surface(
                                        color = if (selected) cs.primaryContainer.copy(alpha = 0.6f) else cs.surfaceVariant.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth().border(1.dp, if (selected) cs.primary else ext.hairline, RoundedCornerShape(12.dp))
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(selected = selected, onClick = { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) })
                                            Spacer(Modifier.width(4.dp))
                                            Text(pType.label, fontSize = 13.sp, color = cs.onSurface, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                                        }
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

                    // Optional Hugging Face Token for gated repos
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Hugging Face Token (Optional)", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                Text("Needed only for gated repos returning HTTP 401/403.", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                OutlinedTextField(
                                    value = hfTokenInput,
                                    onValueChange = { hfTokenInput = it },
                                    label = { Text(if (state.hfTokenSet) "Token saved (paste to replace)" else "hf_...") },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        if (hfTokenInput.isNotBlank()) { vm.saveHfToken(hfTokenInput); hfTokenInput = "" }
                                    }) { Text("Save Token", fontSize = 12.sp) }
                                    if (state.hfTokenSet) {
                                        OutlinedButton(onClick = { vm.clearHfToken() }) {
                                            Text("Clear", color = ext.danger, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Local llama.cpp Tuning Sliders
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("On-Device Inference Tuning", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                Text("Context Length: ${state.llmConfig.contextLength}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.llmConfig.contextLength.toFloat(),
                                    onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(contextLength = it.toInt())) },
                                    valueRange = 1024f..8192f,
                                    steps = 6
                                )
                                Text("Decode Threads: ${state.llmConfig.threads}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.llmConfig.threads.toFloat(),
                                    onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(threads = it.toInt())) },
                                    valueRange = 1f..8f,
                                    steps = 6
                                )
                                Text("Prefill Threads: ${state.llmConfig.prefillThreads}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.llmConfig.prefillThreads.toFloat(),
                                    onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(prefillThreads = it.toInt())) },
                                    valueRange = 1f..8f,
                                    steps = 6
                                )
                                Text("Temperature: ${"%.2f".format(state.llmConfig.temperature)}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.llmConfig.temperature,
                                    onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(temperature = it)) },
                                    valueRange = 0f..1.2f
                                )
                            }
                        }
                    }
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
