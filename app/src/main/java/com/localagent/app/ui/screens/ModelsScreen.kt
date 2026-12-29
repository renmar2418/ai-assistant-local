package com.localagent.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.screens.models.discoverModelsTabContent
import com.localagent.app.ui.screens.models.installedModelsTabContent
import com.localagent.app.ui.screens.models.providersHubTabContent
import com.localagent.app.ui.theme.LocalAgentColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    var selectedTab by remember {
        mutableIntStateOf(
            if (state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE) 2
            else if (state.installedModels.isNotEmpty()) 0
            else 1
        )
    }
    var hfQuery by remember { mutableStateOf("qwen2.5") }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var customName by remember { mutableStateOf("custom-model.gguf") }
    var pendingDeleteModel by remember { mutableStateOf<LocalModelInfo?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<Pair<String, String>?>(null) }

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
                .padding(horizontal = StudioSpacing.lg, vertical = StudioSpacing.md),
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

            // Low-memory auto-unload notice banner
            state.lowMemoryNotice?.let { notice ->
                Surface(
                    color = ext.warning.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(StudioBorders.hairline, ext.warning.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = ext.warning, modifier = Modifier.size(16.dp))
                        Text(notice, fontSize = 11.5.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.dismissLowMemoryNotice() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }

            // Active / Failed Download Card
            state.activeDownload?.let { prog ->
                val isErr = prog.error != null
                Surface(
                    color = if (isErr) ext.danger.copy(alpha = 0.10f) else cs.surface,
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(StudioBorders.subtle, if (isErr) ext.danger else cs.primary, RoundedCornerShape(StudioRadii.md))
                ) {
                    Column(modifier = Modifier.padding(StudioSpacing.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

        // Studio SecondaryTabRow (replaces deprecated TabRow)
        SecondaryTabRow(
            selectedTabIndex = selectedTab,
            containerColor = cs.surface,
            contentColor = cs.primary
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                modifier = Modifier.testTag("models_tab_installed"),
                text = { Text("Installed (${state.installedModels.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                modifier = Modifier.testTag("models_tab_discover"),
                text = { Text("Discover", fontSize = 12.sp) }
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                modifier = Modifier.testTag("models_tab_providers"),
                text = { Text("Providers", fontSize = 12.sp) }
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (selectedTab) {
                0 -> installedModelsTabContent(
                    state = state,
                    vm = vm,
                    onPickGguf = { ggufPicker.launch(arrayOf("*/*")) },
                    onShowDirectUrl = { showDirectUrlDialog = true },
                    onPickLora = { loraPicker.launch(arrayOf("*/*")) },
                    onNavigateDiscover = { selectedTab = 1 },
                    onRequestDeleteModel = { pendingDeleteModel = it }
                )
                1 -> discoverModelsTabContent(
                    state = state,
                    vm = vm,
                    hfQuery = hfQuery,
                    onHfQueryChange = { hfQuery = it },
                    installedIds = installedIds,
                    installedUrls = installedUrls,
                    totalGb = totalGb,
                    onSwitchToInstalled = { selectedTab = 0 }
                )
                2 -> providersHubTabContent(
                    state = state,
                    vm = vm,
                    onRequestDeleteProfile = { id, label -> pendingDeleteProfile = id to label }
                )
            }
        }
    }

    if (showDirectUrlDialog) {
        AlertDialog(
            onDismissRequest = { showDirectUrlDialog = false },
            title = { Text("Download .gguf from URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                    OutlinedTextField(value = customName, onValueChange = { customName = it }, label = { Text("Filename (.gguf)") }, shape = RoundedCornerShape(StudioRadii.md))
                    OutlinedTextField(value = customUrl, onValueChange = { customUrl = it }, label = { Text("Direct HuggingFace / HTTP URL") }, shape = RoundedCornerShape(StudioRadii.md))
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

    pendingDeleteModel?.let { victim ->
        AlertDialog(
            onDismissRequest = { pendingDeleteModel = null },
            title = { Text("Delete Local Model?") },
            text = {
                Text(
                    "Permanently delete \"${victim.name}\" (${victim.sizeBytes / (1024 * 1024)} MB) from device storage?",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteLocalModel(victim)
                        pendingDeleteModel = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.danger, contentColor = cs.onError)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteModel = null }) { Text("Cancel") }
            }
        )
    }

    pendingDeleteProfile?.let { (delId, delLabel) ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            title = { Text("Remove API Key?") },
            text = { Text("Remove saved API key profile \"$delLabel\" from Keystore?", fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteCloudProfile(delId)
                        pendingDeleteProfile = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.danger, contentColor = cs.onError)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) { Text("Cancel") }
            }
        )
    }
}
