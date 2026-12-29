package com.localagent.app.ui.screens.models

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.PerformancePreset
import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

fun LazyListScope.installedModelsTabContent(
    state: MainUiState,
    vm: MainViewModel,
    onPickGguf: () -> Unit,
    onShowDirectUrl: () -> Unit,
    onPickLora: () -> Unit,
    onNavigateDiscover: () -> Unit,
    onRequestDeleteModel: (LocalModelInfo) -> Unit
) {
    item {
        Row(horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
            Button(
                onClick = onPickGguf,
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import .gguf", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onShowDirectUrl,
                shape = RoundedCornerShape(StudioRadii.md),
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
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        StudioCard {
            StudioSectionHeader(
                title = "Speed Preset",
                trailing = {
                    StudioBadge(label = "ARMv8.2 · Flash Attn · Q8 KV", color = ext.success)
                }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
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
                "${state.llmConfig.threads} decode / ${state.llmConfig.prefillThreads} prefill threads · ctx ${state.llmConfig.performancePreset.contextLength}",
                fontSize = 11.sp,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("models_speed_preset_info")
            )
        }
    }

    if (state.installedModels.isEmpty()) {
        item {
            val cs = MaterialTheme.colorScheme
            StudioCard(containerColor = cs.surfaceVariant.copy(alpha = 0.45f)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = StudioSpacing.md).testTag("models_empty_state"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
                ) {
                    Icon(Icons.Default.Memory, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(32.dp))
                    Text("No offline .gguf models installed yet", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                    Text("Open Discover to download Gemma, Qwen, Llama, or any Hugging Face GGUF.", fontSize = 12.sp, color = cs.onSurfaceVariant)
                    TextButton(onClick = onNavigateDiscover) { Text("Browse Models") }
                }
            }
        }
    } else {
        items(state.installedModels, key = { it.id }) { m ->
            val cs = MaterialTheme.colorScheme
            val ext = LocalAgentColors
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
                shape = RoundedCornerShape(StudioRadii.card),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        if (isLoaded) StudioBorders.subtle else StudioBorders.hairline,
                        if (isLoaded) ext.success else ext.hairline,
                        RoundedCornerShape(StudioRadii.card)
                    )
            ) {
                Column(modifier = Modifier.padding(StudioSpacing.md), verticalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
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
                            Spacer(Modifier.width(StudioSpacing.sm))
                        } else if (isLoaded) {
                            TextButton(onClick = { vm.unloadGgufModel() }) {
                                Text("Unload", color = ext.warning, fontSize = 12.sp)
                            }
                        } else {
                            Button(
                                onClick = { vm.loadGgufModel(m) },
                                shape = RoundedCornerShape(StudioRadii.sm),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) { Text("Load", fontSize = 12.sp) }
                        }
                        IconButton(onClick = { onRequestDeleteModel(m) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete model", tint = ext.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                    ramEst.warning?.let { warn ->
                        Text(warn, fontSize = 11.sp, color = ramBadgeColor)
                    }
                    if (isLoaded) {
                        HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
                        ) {
                            FilledTonalButton(
                                onClick = { vm.benchmarkActiveLocalModel() },
                                enabled = !state.isBenchmarkingLocal && !state.isRunning,
                                shape = RoundedCornerShape(StudioRadii.sm),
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

    // Optional LoRA Adapter card (debounced slider commit)
    item {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        var draftLoraScale by remember(state.loraScale) { mutableFloatStateOf(state.loraScale) }
        StudioCard {
            StudioSectionHeader(title = "LoRA Adapter (Optional)")
            Text(
                if (state.loadedLoraPath.isNotBlank()) "Active: ${state.loadedLoraPath.substringAfterLast('/')}"
                else "Attach a small .gguf LoRA adapter on top of your loaded base model.",
                fontSize = 11.sp,
                color = if (state.loadedLoraPath.isNotBlank()) ext.success else cs.onSurfaceVariant
            )
            Text("Adapter Scale: ${"%.2f".format(draftLoraScale)}", fontSize = 11.sp, color = cs.onSurfaceVariant)
            Slider(
                value = draftLoraScale,
                onValueChange = { draftLoraScale = it },
                onValueChangeFinished = { vm.setLoraScale(draftLoraScale) },
                valueRange = 0.2f..1.5f
            )
            Row(horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                OutlinedButton(
                    onClick = onPickLora,
                    shape = RoundedCornerShape(StudioRadii.sm),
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
