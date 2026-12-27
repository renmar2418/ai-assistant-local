package com.localagent.app.ui.screens.models

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

fun LazyListScope.discoverModelsTabContent(
    state: MainUiState,
    vm: MainViewModel,
    hfQuery: String,
    onHfQueryChange: (String) -> Unit,
    installedIds: Set<String>,
    installedUrls: Set<String>,
    totalGb: Double,
    onSwitchToInstalled: () -> Unit
) {
    item {
        val cs = MaterialTheme.colorScheme
        StudioSectionHeader(title = "Search Hugging Face GGUF")
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = hfQuery,
                onValueChange = onHfQueryChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.searchHuggingFace(hfQuery) }),
                placeholder = { Text("gemma, qwen, llama, mistral...", fontSize = 12.sp) }
            )
            Button(
                onClick = { vm.searchHuggingFace(hfQuery) },
                enabled = !state.hfSearching,
                shape = RoundedCornerShape(StudioRadii.md)
            ) {
                if (state.hfSearching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = cs.onPrimary)
                else Text("Search", fontSize = 12.sp)
            }
        }
    }

    items(state.hfSearchResults, key = { it.repoId }) { repo ->
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        val files = state.hfRepoFiles[repo.repoId]
        val loadingFiles = state.loadingRepoFilesId == repo.repoId
        StudioCard {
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

    item {
        Spacer(Modifier.height(StudioSpacing.xs))
        StudioSectionHeader(title = "Curated Starter Library (Verified)")
    }
    items(state.curatedModels, key = { it.id }) { entry ->
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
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
            shape = RoundedCornerShape(StudioRadii.card),
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    StudioBorders.hairline,
                    if (isInstalled) ext.success.copy(alpha = 0.6f) else ext.hairline,
                    RoundedCornerShape(StudioRadii.card)
                )
        ) {
            Column(modifier = Modifier.padding(StudioSpacing.md), verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
                                StudioBadge(label = "Fast on Phone", color = ext.success)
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
                            OutlinedButton(onClick = onSwitchToInstalled, shape = RoundedCornerShape(StudioRadii.sm)) {
                                Text("Installed", color = ext.success, fontSize = 12.sp)
                            }
                        }
                        isDownloading -> {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                        else -> {
                            Button(
                                onClick = { vm.downloadModel(entry.id, entry.displayName, entry.fileName, entry.downloadUrl) },
                                shape = RoundedCornerShape(StudioRadii.sm)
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
