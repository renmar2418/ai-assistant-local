package com.localagent.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.CloudProviderCatalog
import com.localagent.app.core.llm.OpenAiCompatibleClient
import com.localagent.app.core.llm.PerformancePreset
import com.localagent.app.core.llm.SavedCloudProfile
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.theme.LocalAgentColors

@Composable
fun ModelsScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    var selectedTab by remember { mutableIntStateOf(if (state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE) 2 else if (state.installedModels.isNotEmpty()) 0 else 1) }
    var hfQuery by remember { mutableStateOf("qwen2.5") }
    var hfTokenInput by remember { mutableStateOf("") }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("custom-model.gguf") }
    var selectedPresetId by remember(state.llmConfig.activeCloudPresetId) {
        mutableStateOf(state.llmConfig.activeCloudPresetId.ifBlank { "gemini" })
    }
    val selectedPreset = remember(selectedPresetId) {
        CloudProviderCatalog.byId(selectedPresetId) ?: CloudProviderCatalog.presets.first()
    }
    val savedForSelected = remember(selectedPresetId, state.cloudProfiles) {
        state.cloudProfiles.firstOrNull { it.presetId == selectedPresetId }
            ?: CloudProviderCatalog.defaultProfileFor(selectedPreset)
    }
    var apiBaseUrl by remember(selectedPresetId, savedForSelected.baseUrl) { mutableStateOf(savedForSelected.baseUrl) }
    var apiModel by remember(selectedPresetId, savedForSelected.modelName) { mutableStateOf(savedForSelected.modelName) }
    var apiKey by remember(selectedPresetId, savedForSelected.apiKey) { mutableStateOf(savedForSelected.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var quickApiKey by remember { mutableStateOf("") }
    var quickOverridePresetId by remember { mutableStateOf<String?>(null) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var openRouterFreeOnly by remember { mutableStateOf(true) }
    var enableProfileFailover by remember(selectedPresetId, savedForSelected.enabledForFailover) {
        mutableStateOf(savedForSelected.enabledForFailover)
    }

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
                StudioBadge(
                    label = if (state.nativeBackendCompiled) "llama.cpp READY" else "BRIDGE READY",
                    color = if (state.nativeBackendCompiled) ext.success else ext.warning,
                    leadingDot = true
                )
            }
            Text(
                "RAM: ${"%.1f".format(availGb)} GB free / ${"%.1f".format(totalGb)} GB total · Active: ${state.llmConfig.providerType.label}",
                fontSize = 12.sp,
                color = cs.onSurfaceVariant
            )

            // Low-memory auto-unload notice banner (Wave 1 Pack 2)
            state.lowMemoryNotice?.let { notice ->
                Surface(
                    color = ext.warning.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, ext.warning.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = ext.warning, modifier = Modifier.size(16.dp))
                        Text(notice, fontSize = 11.5.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.dismissLowMemoryNotice() }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }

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
                            val localCtx = state.llmConfig.performancePreset.contextLength
                            val ramEst = remember(m.sizeBytes, localCtx, state.availRamBytes) {
                                vm.estimateGgufRam(m.sizeBytes, localCtx)
                            }
                            val ramBadgeColor = when {
                                ramEst.totalMb > ramEst.availableRamMb && ramEst.availableRamMb > 0L -> ext.danger
                                !ramEst.fitsComfortably -> ext.warning
                                else -> ext.success
                            }
                            Surface(
                                color = cs.surface,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, if (isLoaded) ext.success else ext.hairline, RoundedCornerShape(14.dp))
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(m.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                            Text("${m.quant} · ${m.sizeBytes / (1024 * 1024)} MB", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                            StudioBadge(
                                                label = "~${ramEst.totalMb} MB est. / ${ramEst.availableRamMb} MB free",
                                                color = ramBadgeColor,
                                                leadingDot = true
                                            )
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
                                    ramEst.warning?.let { warn ->
                                        Text(warn, fontSize = 11.sp, color = ramBadgeColor)
                                    }
                                    if (isLoaded) {
                                        HorizontalDivider(color = ext.hairline)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            FilledTonalButton(
                                                onClick = { vm.benchmarkActiveLocalModel() },
                                                enabled = !state.isBenchmarkingLocal && !state.isRunning,
                                                shape = RoundedCornerShape(10.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                if (state.isBenchmarkingLocal) {
                                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                                    Spacer(Modifier.width(6.dp))
                                                    Text("Benchmarking...", fontSize = 11.5.sp)
                                                } else {
                                                    Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(5.dp))
                                                    Text("Benchmark", fontSize = 11.5.sp)
                                                }
                                            }
                                            state.localBenchmarkResult?.let { bench ->
                                                if (bench.success) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            "Prefill ${"%.1f".format(bench.prefillTps)} tok/s · Decode ${"%.1f".format(bench.decodeTps)} tok/s",
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = ext.success
                                                        )
                                                        Text(
                                                            "KV: ${bench.kvMode.ifBlank { "default" }} · ${bench.totalMs} ms",
                                                            fontSize = 10.sp,
                                                            color = cs.onSurfaceVariant
                                                        )
                                                    }
                                                } else {
                                                    Text(
                                                        bench.error ?: "Benchmark failed",
                                                        fontSize = 11.sp,
                                                        color = ext.danger,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            }
                                        }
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
                                    val localCtx = state.llmConfig.performancePreset.contextLength
                                    val fRamEst = remember(f.downloadUrl, f.sizeBytes, localCtx, state.availRamBytes) {
                                        if (f.sizeBytes > 0L) vm.estimateGgufRam(f.sizeBytes, localCtx) else null
                                    }
                                    val fRamColor = when {
                                        fRamEst == null -> cs.onSurfaceVariant
                                        fRamEst.totalMb > fRamEst.availableRamMb && fRamEst.availableRamMb > 0L -> ext.danger
                                        !fRamEst.fitsComfortably -> ext.warning
                                        else -> ext.success
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "${f.fileName.substringAfterLast('/')} (${f.sizeBytes / (1024 * 1024)} MB)${if (isShard) " [shard]" else ""}",
                                                fontSize = 11.sp,
                                                color = if (isShard) ext.warning else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (fRamEst != null) {
                                                Text(
                                                    "~${fRamEst.totalMb} MB est. / ${fRamEst.availableRamMb} MB free",
                                                    fontSize = 10.sp,
                                                    color = fRamColor
                                                )
                                            }
                                        }
                                        if (isInstalled) {
                                            Text("Installed", fontSize = 11.sp, color = ext.success, fontWeight = FontWeight.SemiBold)
                                        } else {
                                            TextButton(
                                                enabled = !isShard,
                                                onClick = {
                                                    vm.downloadModel(
                                                        "hf-${repo.repoId}-${f.fileName}",
                                                        f.fileName.substringAfterLast('/').removeSuffix(".gguf"),
                                                        f.fileName,
                                                        f.downloadUrl
                                                    )
                                                }
                                            ) { Text(if (isShard) "Shard" else "Get", fontSize = 11.sp, color = if (isShard) ext.warning else cs.primary) }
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
                        val localCtx = state.llmConfig.performancePreset.contextLength
                        val ramEst = remember(entry.id, localCtx, state.availRamBytes) {
                            vm.estimateGgufRam((entry.approxSizeGb * 1024.0 * 1024.0 * 1024.0).toLong(), localCtx)
                        }
                        val ramBadgeColor = when {
                            ramEst.totalMb > ramEst.availableRamMb && ramEst.availableRamMb > 0L -> ext.danger
                            !ramEst.fitsComfortably -> ext.warning
                            else -> ext.success
                        }
                        val ramWarn = entry.recommendedRamGb > totalGb.toInt() + 1 || !ramEst.fitsComfortably
                        val isInstalled = entry.id in installedIds || entry.downloadUrl in installedUrls
                        val isDownloading = state.activeDownload?.modelId == entry.id && state.activeDownload.isRunning
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, if (isInstalled) ext.success.copy(alpha = 0.6f) else ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
                                        StudioBadge(
                                            label = "~${ramEst.totalMb} MB est. / ${ramEst.availableRamMb} MB free",
                                            color = ramBadgeColor,
                                            leadingDot = true
                                        )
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
                                ramEst.warning?.let { warn ->
                                    Text(warn, fontSize = 10.5.sp, color = ramBadgeColor)
                                }
                            }
                        }
                    }
                }

                // --- PROVIDERS TAB (Paste-Key-Only Quick Connect + Collapsible Advanced + Smart Auto-Failover) ---
                2 -> {
                    item {
                        val detectedPreset = remember(quickApiKey, quickOverridePresetId) {
                            CloudProviderCatalog.detectFromApiKey(quickApiKey)
                                ?: quickOverridePresetId?.let { CloudProviderCatalog.byId(it) }
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = cs.surface),
                            modifier = Modifier.fillMaxWidth().border(1.dp, cs.primary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Quick Connect (Paste API Key Only)", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                        Text(
                                            "No Base URL or Model ID needed — paste any free key and tap Connect.",
                                            fontSize = 11.5.sp,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                    Surface(
                                        color = ext.success.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        val readyCount = state.cloudProfiles.count { p ->
                                            val pr = CloudProviderCatalog.byId(p.presetId)
                                            p.isReady(pr?.requiresApiKey ?: true)
                                        }
                                        Text(
                                            "$readyCount Ready",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ext.success,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = quickApiKey,
                                    onValueChange = {
                                        quickApiKey = it
                                        if (CloudProviderCatalog.detectFromApiKey(it) != null) {
                                            quickOverridePresetId = null
                                        }
                                    },
                                    label = { Text("Paste API Key (sk-or-v1-..., AIza..., gsk_..., csk-...)") },
                                    singleLine = true,
                                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { showApiKey = !showApiKey }) {
                                            Icon(
                                                if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = "Toggle key visibility",
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )

                                if (detectedPreset != null) {
                                    Surface(
                                        color = ext.success.copy(alpha = 0.12f),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = ext.success, modifier = Modifier.size(15.dp))
                                            Text(
                                                "Detected: ${detectedPreset.displayName} · ${detectedPreset.defaultModel}",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = ext.success
                                            )
                                        }
                                    }
                                } else if (quickApiKey.trim().length >= 6) {
                                    Text(
                                        "Key prefix not recognized — pick its provider:",
                                        fontSize = 11.sp,
                                        color = ext.warning
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        CloudProviderCatalog.presets.filter { it.id != "custom" }.forEach { pr ->
                                            FilterChip(
                                                selected = quickOverridePresetId == pr.id,
                                                onClick = { quickOverridePresetId = pr.id },
                                                label = { Text(pr.shortName, fontSize = 11.sp) }
                                            )
                                        }
                                    }
                                }

                                Button(
                                    onClick = {
                                        vm.quickConnectApiKey(quickApiKey, overridePresetId = quickOverridePresetId)
                                        quickApiKey = ""
                                        quickOverridePresetId = null
                                    },
                                    enabled = detectedPreset != null && !state.quickConnecting,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (state.quickConnecting) {
                                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = cs.onPrimary)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Connecting...", fontSize = 12.5.sp)
                                    } else {
                                        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (detectedPreset != null) "Connect ${detectedPreset.shortName}" else "Paste Key to Connect",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }

                                // 1-tap Get Free Key shortcuts
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Get Free Key:", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    CloudProviderCatalog.presets.filter { it.keySignupUrl.isNotBlank() }.take(5).forEach { pr ->
                                        AssistChip(
                                            onClick = { vm.openExternalUrl(pr.keySignupUrl) },
                                            label = { Text(pr.shortName, fontSize = 11.sp) },
                                            trailingIcon = { Icon(Icons.Default.ArrowOutward, contentDescription = null, modifier = Modifier.size(12.dp)) }
                                        )
                                    }
                                }

                                // Connected Cloud Keys quick switcher (supports multiple keys per provider + health badges)
                                val readyClouds = state.cloudProfiles.filter { p ->
                                    val pr = CloudProviderCatalog.byId(p.presetId)
                                    p.isReady(pr?.requiresApiKey ?: true) && p.presetId != "custom"
                                }
                                if (readyClouds.isNotEmpty()) {
                                    HorizontalDivider(color = ext.hairline)
                                    Text("Connected API Keys (${readyClouds.size})", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                                    readyClouds.forEach { prof ->
                                        val effId = prof.effectiveId()
                                        val preset = CloudProviderCatalog.byId(prof.presetId)
                                        val activeProfId = state.llmConfig.activeCloudProfileId.ifBlank { state.llmConfig.activeCloudPresetId }
                                        val isActive = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                                            activeProfId == effId
                                        val health = state.providerHealth[effId]
                                        val coolingSec = health?.cooldownRemainingSec() ?: 0L
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .border(0.75.dp, if (isActive) ext.success else ext.hairline, RoundedCornerShape(10.dp))
                                                .clickable { vm.activateCloudProfile(prof) }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(if (coolingSec > 0L) ext.warning else if (isActive) ext.success else cs.primary)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    "${prof.friendlyAccountName(preset)} · ${prof.rosterModels(preset).size} models",
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cs.onSurface
                                                )
                                                Text(
                                                    if (coolingSec > 0L) "Cooldown ${coolingSec}s · ${prof.modelName}" else prof.modelName,
                                                    fontSize = 11.sp,
                                                    color = if (coolingSec > 0L) ext.warning else cs.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                if (isActive) "Active" else "Use",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isActive) ext.success else cs.primary
                                            )
                                            IconButton(
                                                onClick = { vm.deleteCloudProfile(effId) },
                                                modifier = Modifier.size(26.dp)
                                            ) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                                            }
                                        }
                                    }
                                }

                                state.cloudTestStatus?.let { status ->
                                    val isOk = status.startsWith("OK:") || status.startsWith("Loaded")
                                    Text(status, fontSize = 11.5.sp, color = if (isOk) ext.success else ext.danger)
                                }
                            }
                        }
                    }

                    // Collapsible Advanced: Pick Specific Model, Base URL, Live /models Fetch, or Custom LAN/Ollama
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = cs.surface),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { advancedExpanded = !advancedExpanded },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Advanced · Change Model, Base URL & LAN", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                        Text("Customize model ID, browse live /models, or connect Ollama / LM Studio.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                    Icon(
                                        if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = "Toggle Advanced",
                                        tint = cs.onSurfaceVariant
                                    )
                                }

                                AnimatedVisibility(visible = advancedExpanded) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        // Horizontal 1-tap preset selector chips
                                        Row(
                                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            CloudProviderCatalog.presets.forEach { preset ->
                                                val prof = state.cloudProfiles.firstOrNull { it.presetId == preset.id }
                                                val isReady = prof?.isReady(preset.requiresApiKey) == true
                                                val isSelected = selectedPresetId == preset.id
                                                val isActive = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                                                    state.llmConfig.activeCloudPresetId == preset.id
                                                FilterChip(
                                                    selected = isSelected,
                                                    onClick = { selectedPresetId = preset.id },
                                                    label = {
                                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                                            if (isReady) {
                                                                Box(
                                                                    modifier = Modifier.size(6.dp).clip(CircleShape)
                                                                        .background(if (isActive) ext.success else cs.primary)
                                                                )
                                                            }
                                                            Text(preset.shortName, fontSize = 12.sp)
                                                        }
                                                    }
                                                )
                                            }
                                        }

                                        OutlinedTextField(
                                            value = apiKey,
                                            onValueChange = { apiKey = it },
                                            label = {
                                                Text(
                                                    if (selectedPreset.requiresApiKey) "${selectedPreset.shortName} API Key"
                                                    else "API Key (optional for LAN)"
                                                )
                                            },
                                            singleLine = true,
                                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        OutlinedTextField(
                                            value = apiModel,
                                            onValueChange = { apiModel = it },
                                            label = { Text("Model ID") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        val modelSuggestions = remember(selectedPresetId, state.fetchedCloudModels, openRouterFreeOnly) {
                                            val live = state.fetchedCloudModels[selectedPresetId].orEmpty()
                                            val combined = (selectedPreset.suggestedModels + live).distinct()
                                            val filtered = if (selectedPresetId == "openrouter" && openRouterFreeOnly) {
                                                combined.filter { it == "openrouter/free" || it.endsWith(":free") }
                                            } else {
                                                combined
                                            }
                                            filtered.take(40)
                                        }
                                        if (selectedPresetId == "openrouter") {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                FilterChip(
                                                    selected = openRouterFreeOnly,
                                                    onClick = { openRouterFreeOnly = !openRouterFreeOnly },
                                                    label = { Text("Free only (${modelSuggestions.size})", fontSize = 11.sp) }
                                                )
                                                Text("Tap Models to refresh live :free list", fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            modelSuggestions.forEach { mId ->
                                                AssistChip(
                                                    onClick = { apiModel = mId },
                                                    label = {
                                                        Text(
                                                            mId.substringAfterLast('/'),
                                                            fontSize = 11.sp,
                                                            color = if (apiModel == mId) cs.primary else cs.onSurfaceVariant
                                                        )
                                                    }
                                                )
                                            }
                                        }

                                        OutlinedTextField(
                                            value = apiBaseUrl,
                                            onValueChange = { apiBaseUrl = it },
                                            label = { Text("Base URL") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )

                                        Row(
                                            modifier = Modifier.fillMaxWidth().clickable { enableProfileFailover = !enableProfileFailover },
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Include in Auto-Failover Pool", fontSize = 12.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                                            Switch(checked = enableProfileFailover, onCheckedChange = { enableProfileFailover = it })
                                        }

                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    val cleanBase = OpenAiCompatibleClient.normalizeBaseUrl(apiBaseUrl)
                                                    apiBaseUrl = cleanBase
                                                    vm.saveCloudProfile(
                                                        SavedCloudProfile(
                                                            presetId = selectedPreset.id,
                                                            displayName = selectedPreset.displayName,
                                                            baseUrl = cleanBase,
                                                            modelName = apiModel.trim(),
                                                            apiKey = apiKey.trim(),
                                                            contextLength = selectedPreset.defaultContextLength,
                                                            maxTokens = selectedPreset.defaultMaxTokens,
                                                            enabledForFailover = enableProfileFailover
                                                        ),
                                                        activate = true
                                                    )
                                                },
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.weight(1.3f)
                                            ) {
                                                Text("Save & Use", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val cleanBase = OpenAiCompatibleClient.normalizeBaseUrl(apiBaseUrl)
                                                    apiBaseUrl = cleanBase
                                                    vm.testCloudConnection(selectedPreset.id, cleanBase, apiKey, apiModel)
                                                },
                                                enabled = state.testingCloudPresetId == null,
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.weight(0.85f)
                                            ) {
                                                if (state.testingCloudPresetId == selectedPreset.id) {
                                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                                } else {
                                                    Text("Test", fontSize = 12.sp)
                                                }
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val cleanBase = OpenAiCompatibleClient.normalizeBaseUrl(apiBaseUrl)
                                                    apiBaseUrl = cleanBase
                                                    vm.fetchCloudModels(selectedPreset.id, cleanBase, apiKey)
                                                },
                                                enabled = state.fetchingCloudModelsFor == null,
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier.weight(0.95f)
                                            ) {
                                                if (state.fetchingCloudModelsFor == selectedPreset.id) {
                                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                                } else {
                                                    Text("Models", fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Smart Auto-Failover & Active Engine Mode Card
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = cs.surface),
                            modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Smart Auto-Failover & Engine", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleAutoFailover() },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Auto-Failover on 429 / 5xx", fontSize = 13.sp, color = cs.onSurface)
                                        Text("Rotate automatically to your next configured free cloud API when rate-limited.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                    Switch(checked = state.llmConfig.autoFailoverEnabled, onCheckedChange = { vm.toggleAutoFailover() })
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleOfflineLocalFallback() },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Offline Local GGUF Fallback", fontSize = 13.sp, color = cs.onSurface)
                                        Text("Fall back to a loaded .gguf model automatically when the phone is offline.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                    Switch(checked = state.llmConfig.offlineLocalFallbackEnabled, onCheckedChange = { vm.toggleOfflineLocalFallback() })
                                }

                                HorizontalDivider(color = ext.hairline)
                                Text("Inference Engine Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                                ModelProviderType.entries.forEach { pType ->
                                    val selected = state.llmConfig.providerType == pType
                                    Surface(
                                        color = if (selected) cs.primaryContainer.copy(alpha = 0.6f) else cs.surfaceVariant.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .border(1.dp, if (selected) cs.primary else ext.hairline, RoundedCornerShape(12.dp))
                                            .clickable { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) }
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(selected = selected, onClick = { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) })
                                            Spacer(Modifier.width(4.dp))
                                            Text(pType.label, fontSize = 13.sp, color = cs.onSurface, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                                        }
                                    }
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

                    // Inference Tuning Sliders (scales dynamically between Cloud 128K and On-Device 8K)
                    item {
                        val isCloud = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE
                        val maxCtx = if (isCloud) 131072f else 8192f
                        Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    if (isCloud) "Cloud Inference Tuning" else "On-Device Inference Tuning",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurface
                                )
                                Text("Context Length: ${state.llmConfig.contextLength}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                Slider(
                                    value = state.llmConfig.contextLength.toFloat().coerceIn(1024f, maxCtx),
                                    onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(contextLength = it.toInt())) },
                                    valueRange = 1024f..maxCtx
                                )
                                if (!isCloud) {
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
                                } else {
                                    Text("Max Output Tokens: ${state.llmConfig.maxTokens}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                                    Slider(
                                        value = state.llmConfig.maxTokens.toFloat().coerceIn(512f, 8192f),
                                        onValueChange = { vm.updateLlmConfig(state.llmConfig.copy(maxTokens = it.toInt())) },
                                        valueRange = 512f..8192f
                                    )
                                }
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
