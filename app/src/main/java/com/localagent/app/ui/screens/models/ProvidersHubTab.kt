package com.localagent.app.ui.screens.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.CloudProviderCatalog
import com.localagent.app.core.llm.OpenAiCompatibleClient
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

fun LazyListScope.providersHubTabContent(
    state: MainUiState,
    vm: MainViewModel,
    onRequestDeleteProfile: (profileId: String, label: String) -> Unit
) {
    // 1) Paste-Key-Only Quick Connect StudioCard
    item {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        var quickApiKey by remember { mutableStateOf("") }
        var quickOverridePresetId by remember { mutableStateOf<String?>(null) }
        var showQuickKey by remember { mutableStateOf(false) }

        val detectedPreset = remember(quickApiKey, quickOverridePresetId) {
            CloudProviderCatalog.detectFromApiKey(quickApiKey)
                ?: quickOverridePresetId?.let { CloudProviderCatalog.byId(it) }
        }
        val providerCounts = remember(state.cloudProfiles) {
            CloudProviderCatalog.countConnectedProviders(state.cloudProfiles)
        }

        StudioCard {
            StudioSectionHeader(
                title = "Quick Connect (API Key Only)",
                trailing = {
                    StudioBadge(
                        label = providerCounts.badgeLabel(),
                        color = ext.success,
                        leadingDot = true,
                        modifier = Modifier.testTag("providers_ready_badge")
                    )
                }
            )
            Text(
                "No Base URL or Model ID needed — paste any free key and tap Connect.",
                fontSize = 11.5.sp,
                color = cs.onSurfaceVariant
            )
            OutlinedTextField(
                value = quickApiKey,
                onValueChange = {
                    quickApiKey = it
                    if (CloudProviderCatalog.detectFromApiKey(it) != null) quickOverridePresetId = null
                },
                label = { Text("Paste API Key (sk-or-v1-..., AIza..., gsk_..., csk-...)") },
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                visualTransformation = if (showQuickKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showQuickKey = !showQuickKey }) {
                        Icon(
                            if (showQuickKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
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
                    shape = RoundedCornerShape(StudioRadii.sm),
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
                Text("Key prefix not recognized — pick its provider:", fontSize = 11.sp, color = ext.warning)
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
                shape = RoundedCornerShape(StudioRadii.md),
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

            val readyClouds = state.cloudProfiles.filter { p ->
                val pr = CloudProviderCatalog.byId(p.presetId)
                p.isReady(pr?.requiresApiKey ?: true) && p.presetId != "custom"
            }
            if (readyClouds.isNotEmpty()) {
                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                Text("Connected API Keys (${readyClouds.size})", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                readyClouds.forEach { prof ->
                    val effId = prof.effectiveId()
                    val preset = CloudProviderCatalog.byId(prof.presetId)
                    val activeProfId = state.llmConfig.activeCloudProfileId.ifBlank { state.llmConfig.activeCloudPresetId }
                    val isActive = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE && activeProfId == effId
                    val health = state.providerHealth[effId]
                    val coolingSec = health?.cooldownRemainingSec() ?: 0L
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(StudioBorders.hairline, if (isActive) ext.success else ext.hairline, RoundedCornerShape(StudioRadii.sm))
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
                        Spacer(Modifier.width(StudioSpacing.sm))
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
                            onClick = { onRequestDeleteProfile(effId, prof.friendlyAccountName(preset)) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = "Remove API key", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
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

    // 2) Collapsible Advanced Editor (preserves profileId, accountLabel & pinnedModels on Save!)
    item {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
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
        var advancedExpanded by remember { mutableStateOf(false) }
        var openRouterFreeOnly by remember { mutableStateOf(true) }
        var enableProfileFailover by remember(selectedPresetId, savedForSelected.enabledForFailover) {
            mutableStateOf(savedForSelected.enabledForFailover)
        }

        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { advancedExpanded = !advancedExpanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Advanced · Model, Base URL & LAN", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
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
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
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
                            Text(if (selectedPreset.requiresApiKey) "${selectedPreset.shortName} API Key" else "API Key (optional for LAN)")
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(StudioRadii.md),
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle key", modifier = Modifier.size(18.dp))
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = apiModel,
                        onValueChange = { apiModel = it },
                        label = { Text("Model ID") },
                        singleLine = true,
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    )

                    val modelSuggestions = remember(selectedPresetId, state.fetchedCloudModels, openRouterFreeOnly) {
                        val live = state.fetchedCloudModels[selectedPresetId].orEmpty()
                        val combined = (selectedPreset.suggestedModels + live).distinct()
                        val filtered = if (selectedPresetId == "openrouter" && openRouterFreeOnly) {
                            combined.filter { it == "openrouter/free" || it.endsWith(":free") }
                        } else combined
                        filtered.take(40)
                    }
                    if (selectedPresetId == "openrouter") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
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
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { enableProfileFailover = !enableProfileFailover },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Include in Auto-Failover Pool", fontSize = 12.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                        Switch(checked = enableProfileFailover, onCheckedChange = { enableProfileFailover = it })
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                        Button(
                            onClick = {
                                val cleanBase = OpenAiCompatibleClient.normalizeBaseUrl(apiBaseUrl)
                                apiBaseUrl = cleanBase
                                // Preserve profileId, accountLabel, and pinnedModels so multi-key accounts & pins aren't wiped!
                                vm.saveCloudProfile(
                                    savedForSelected.copy(
                                        presetId = selectedPreset.id,
                                        displayName = savedForSelected.displayName.ifBlank { selectedPreset.displayName },
                                        baseUrl = cleanBase,
                                        modelName = apiModel.trim(),
                                        apiKey = apiKey.trim(),
                                        contextLength = savedForSelected.contextLength.coerceAtLeast(selectedPreset.defaultContextLength),
                                        maxTokens = savedForSelected.maxTokens.coerceAtLeast(selectedPreset.defaultMaxTokens),
                                        enabledForFailover = enableProfileFailover
                                    ),
                                    activate = true
                                )
                            },
                            shape = RoundedCornerShape(StudioRadii.md),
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
                            shape = RoundedCornerShape(StudioRadii.md),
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
                            shape = RoundedCornerShape(StudioRadii.md),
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

    // 3) Smart Auto-Failover & Active Engine Mode StudioCard
    item {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        StudioCard {
            StudioSectionHeader(title = "Smart Auto-Failover & Engine")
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

            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
            Text("Inference Engine Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
            ModelProviderType.entries.forEach { pType ->
                val selected = state.llmConfig.providerType == pType
                Surface(
                    color = if (selected) cs.primaryContainer.copy(alpha = 0.6f) else cs.surfaceVariant.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(if (selected) StudioBorders.subtle else StudioBorders.hairline, if (selected) cs.primary else ext.hairline, RoundedCornerShape(StudioRadii.md))
                        .clickable { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = StudioSpacing.md, vertical = StudioSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = { vm.updateLlmConfig(state.llmConfig.copy(providerType = pType)) })
                        Spacer(Modifier.width(StudioSpacing.xs))
                        Text(pType.label, fontSize = 13.sp, color = cs.onSurface, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }

    // 4) Optional Hugging Face Token StudioCard
    item {
        val cs = MaterialTheme.colorScheme
        val ext = LocalAgentColors
        var hfTokenInput by remember { mutableStateOf("") }
        StudioCard {
            StudioSectionHeader(title = "Hugging Face Token (Optional)")
            Text("Needed only for gated repos returning HTTP 401/403.", fontSize = 12.sp, color = cs.onSurfaceVariant)
            OutlinedTextField(
                value = hfTokenInput,
                onValueChange = { hfTokenInput = it },
                label = { Text(if (state.hfTokenSet) "Token saved (paste to replace)" else "hf_...") },
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                Button(
                    onClick = { if (hfTokenInput.isNotBlank()) { vm.saveHfToken(hfTokenInput); hfTokenInput = "" } },
                    shape = RoundedCornerShape(StudioRadii.md)
                ) { Text("Save Token", fontSize = 12.sp) }
                if (state.hfTokenSet) {
                    OutlinedButton(onClick = { vm.clearHfToken() }, shape = RoundedCornerShape(StudioRadii.md)) {
                        Text("Clear", color = ext.danger, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    // 5) Inference Tuning Sliders (Wave 2 Perf: commits SharedPreferences ONLY onValueChangeFinished!)
    item {
        val cs = MaterialTheme.colorScheme
        val isCloud = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE
        val maxCtx = if (isCloud) 131072f else 8192f
        var draftCtx by remember(state.llmConfig.contextLength, isCloud) {
            mutableFloatStateOf(state.llmConfig.contextLength.toFloat().coerceIn(1024f, maxCtx))
        }
        var draftDecodeThreads by remember(state.llmConfig.threads) { mutableFloatStateOf(state.llmConfig.threads.toFloat().coerceIn(1f, 8f)) }
        var draftPrefillThreads by remember(state.llmConfig.prefillThreads) { mutableFloatStateOf(state.llmConfig.prefillThreads.toFloat().coerceIn(1f, 8f)) }
        var draftMaxOut by remember(state.llmConfig.maxTokens) { mutableFloatStateOf(state.llmConfig.maxTokens.toFloat().coerceIn(512f, 8192f)) }
        var draftTemp by remember(state.llmConfig.temperature) { mutableFloatStateOf(state.llmConfig.temperature.coerceIn(0f, 1.2f)) }

        StudioCard {
            StudioSectionHeader(title = if (isCloud) "Cloud Inference Tuning" else "On-Device Inference Tuning")
            Text("Context Length: ${draftCtx.toInt()}", fontSize = 12.sp, color = cs.onSurfaceVariant)
            Slider(
                value = draftCtx,
                onValueChange = { draftCtx = it },
                onValueChangeFinished = { vm.updateLlmConfig(state.llmConfig.copy(contextLength = draftCtx.toInt())) },
                valueRange = 1024f..maxCtx
            )
            if (!isCloud) {
                Text("Decode Threads: ${draftDecodeThreads.toInt()}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                Slider(
                    value = draftDecodeThreads,
                    onValueChange = { draftDecodeThreads = it },
                    onValueChangeFinished = { vm.updateLlmConfig(state.llmConfig.copy(threads = draftDecodeThreads.toInt())) },
                    valueRange = 1f..8f,
                    steps = 6
                )
                Text("Prefill Threads: ${draftPrefillThreads.toInt()}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                Slider(
                    value = draftPrefillThreads,
                    onValueChange = { draftPrefillThreads = it },
                    onValueChangeFinished = { vm.updateLlmConfig(state.llmConfig.copy(prefillThreads = draftPrefillThreads.toInt())) },
                    valueRange = 1f..8f,
                    steps = 6
                )
            } else {
                Text("Max Output Tokens: ${draftMaxOut.toInt()}", fontSize = 12.sp, color = cs.onSurfaceVariant)
                Slider(
                    value = draftMaxOut,
                    onValueChange = { draftMaxOut = it },
                    onValueChangeFinished = { vm.updateLlmConfig(state.llmConfig.copy(maxTokens = draftMaxOut.toInt())) },
                    valueRange = 512f..8192f
                )
            }
            Text("Temperature: ${"%.2f".format(draftTemp)}", fontSize = 12.sp, color = cs.onSurfaceVariant)
            Slider(
                value = draftTemp,
                onValueChange = { draftTemp = it },
                onValueChangeFinished = { vm.updateLlmConfig(state.llmConfig.copy(temperature = draftTemp)) },
                valueRange = 0f..1.2f
            )
        }
    }
}
