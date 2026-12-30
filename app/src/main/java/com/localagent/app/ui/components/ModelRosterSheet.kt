package com.localagent.app.ui.components

import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.CloudProviderCatalog
import com.localagent.app.core.llm.CloudProviderPreset
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.llm.ThinkingEffort
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Antigravity-style Multi-API & Multi-Model Roster Bottom Sheet (`[✦ Model ▾]`):
 * - Clipboard API-key auto-detect banner (1-tap Connect!)
 * - 1-Tap "Get Free Key" strip opening signup pages in the user's system browser (for full OAuth & passkey support)
 * - Paste-Key-Only Quick Connect supporting multiple keys per provider without overwriting
 * - Collapsible Plan / Act / Subagent Role Routing card
 * - Searchable grouped models per connected API with 1-tap Activate, `+ @Chat`, live `/models` star-pinning, and health/cooldown badges.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AntigravityModelRosterSheet(
    state: MainUiState,
    vm: MainViewModel,
    onDismiss: () -> Unit,
    onInsertModelChip: (SelectableModelTarget) -> Unit,
    onOpenKeyUrlInBrowser: (String) -> Unit,
    onNavigateTab: (AppTab) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var sheetQuickKey by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var roleRoutingExpanded by remember { mutableStateOf(state.roleRouting.hasAnyCustomBinding()) }
    var browsingProfileId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<Pair<String, String>?>(null) }

    val sheetDetected = remember(sheetQuickKey) { CloudProviderCatalog.detectFromApiKey(sheetQuickKey) }

    val readyProfiles = remember(state.cloudProfiles) {
        state.cloudProfiles.filter { p ->
            val preset = CloudProviderCatalog.byId(p.presetId)
            p.isReady(preset?.requiresApiKey ?: true)
        }
    }
    val providerCounts = remember(state.cloudProfiles) {
        CloudProviderCatalog.countConnectedProviders(state.cloudProfiles)
    }

    val targetsByProfile = remember(state.selectableModels, searchQuery) {
        val q = searchQuery.trim().lowercase()
        state.selectableModels
            .filter { it.providerType == ModelProviderType.OPENAI_COMPATIBLE }
            .filter { t ->
                q.isEmpty() || t.shortLabel.lowercase().contains(q) ||
                    t.modelName.lowercase().contains(q) ||
                    t.providerBadge.lowercase().contains(q)
            }
            .groupBy { it.profileId }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "API Models & Routing",
                subtitle = providerCounts.rosterSubtitle(state.selectableModels.size),
                icon = Icons.Default.AutoAwesome,
                onDismiss = onDismiss
            )
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = StudioSpacing.lg),
                contentPadding = PaddingValues(top = StudioSpacing.sm, bottom = StudioSpacing.xl),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Paste any API key or pick a connected model below.",
                            fontSize = 11.5.sp,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                onDismiss()
                                onNavigateTab(AppTab.MODELS)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Advanced", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

            // Paste-Key-Only Quick Connect + explicit Paste button (no automatic clipboard snooping toast!) + 1-Tap "Get Free Key"
            item {
                Surface(
                    color = cs.primaryContainer.copy(alpha = 0.22f),
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(StudioRadii.md))
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Add / Connect API Key (Multi-Key Supported)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    val clip = runCatching { cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() }.getOrNull().orEmpty()
                                    if (clip.isNotBlank()) sheetQuickKey = clip
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Paste", fontSize = 11.sp)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = sheetQuickKey,
                                onValueChange = { sheetQuickKey = it },
                                placeholder = { Text("AIza..., sk-or-v1-..., gsk_..., sk-ant-...", fontSize = 11.5.sp) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    vm.quickConnectApiKey(sheetQuickKey)
                                    sheetQuickKey = ""
                                },
                                enabled = sheetDetected != null,
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Add", fontSize = 12.sp) }
                        }
                        if (sheetDetected != null) {
                            Text(
                                "✓ Detected ${sheetDetected.displayName} · adds ${sheetDetected.suggestedModels.size} models",
                                fontSize = 11.sp,
                                color = ext.success,
                                fontWeight = FontWeight.Medium
                            )
                        } else if (sheetQuickKey.length >= 6) {
                            Text(
                                "Unknown prefix — tap Advanced to pick DeepSeek / Mistral / SambaNova / LAN.",
                                fontSize = 10.5.sp,
                                color = ext.warning
                            )
                        }

                        // 1-Tap "Get Free Key" system-browser pills (aligned with ProvidersHubTab for OAuth/passkey support)
                        Text("Get Free API Key (opens in your browser — copy key & paste above):", fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CloudProviderCatalog.freeKeyGrabberPresets.forEach { preset ->
                                AssistChip(
                                    onClick = {
                                        onOpenKeyUrlInBrowser(preset.keySignupUrl)
                                    },
                                    label = { Text(preset.shortName, fontSize = 11.sp) },
                                    leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(13.dp)) },
                                    trailingIcon = { Icon(Icons.Default.ArrowOutward, contentDescription = null, modifier = Modifier.size(12.dp)) }
                                )
                            }
                        }
                    }
                }
            }

            // Thinking Effort Selector (Antigravity Low / Medium / High / Extra 'xhigh')
            item {
                Surface(
                    color = cs.surfaceVariant.copy(alpha = 0.42f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Psychology, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                            Text("Thinking Effort", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, modifier = Modifier.weight(1f))
                            Text(
                                state.llmConfig.thinkingEffort.label,
                                fontSize = 11.sp,
                                color = cs.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ThinkingEffort.entries.forEach { eff ->
                                FilterChip(
                                    selected = state.llmConfig.thinkingEffort == eff,
                                    onClick = { vm.setThinkingEffort(eff) },
                                    label = { Text(eff.label, fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // Collapsible Orchestrator + Plan / Act / Subagent Role Routing
            if (state.selectableModels.size >= 2) {
                item {
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.42f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { roleRoutingExpanded = !roleRoutingExpanded },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Filled.AltRoute, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Orchestrator & Role Routing", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    Text(
                                        if (state.roleRouting.orchestratorEnabled) "Orchestrator ON · Planner + fast Executor"
                                        else if (state.roleRouting.hasAnyCustomBinding()) "Custom multi-API phase routing active"
                                        else "Pair a reasoning Planner with a fast Executor",
                                        fontSize = 10.5.sp,
                                        color = cs.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = state.roleRouting.orchestratorEnabled,
                                    onCheckedChange = { vm.toggleOrchestratorMode(it) }
                                )
                                Icon(
                                    if (roleRoutingExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant
                                )
                            }
                            AnimatedVisibility(visible = roleRoutingExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    RoleBindingRow(
                                        roleLabel = "Plan & /grill-me",
                                        selectedTargetId = state.roleRouting.planningTargetId,
                                        targets = state.selectableModels,
                                        onSelect = { tid -> vm.updateRoleRouting { it.copy(planningTargetId = tid) } }
                                    )
                                    RoleBindingRow(
                                        roleLabel = "Act / Execution",
                                        selectedTargetId = state.roleRouting.executionTargetId,
                                        targets = state.selectableModels,
                                        onSelect = { tid -> vm.updateRoleRouting { it.copy(executionTargetId = tid) } }
                                    )
                                    RoleBindingRow(
                                        roleLabel = "Subagents",
                                        selectedTargetId = state.roleRouting.subagentTargetId,
                                        targets = state.selectableModels,
                                        onSelect = { tid -> vm.updateRoleRouting { it.copy(subagentTargetId = tid) } }
                                    )
                                    RoleBindingRow(
                                        roleLabel = "Critic / Checker",
                                        selectedTargetId = state.roleRouting.criticTargetId,
                                        targets = state.selectableModels,
                                        onSelect = { tid -> vm.updateRoleRouting { it.copy(criticTargetId = tid) } }
                                    )
                                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                "Read-Only Diff Critic",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onSurface
                                            )
                                            Text(
                                                if (state.policy.criticGateEnabled) {
                                                    "Reviews edited diffs in an isolated pass before finalizing"
                                                } else if (state.roleRouting.orchestratorEnabled) {
                                                    "Recommended with Orchestrator — reviews edited diffs without breaking Actor cache"
                                                } else {
                                                    "Opt-in checker for modified workspace files (cloud-first)"
                                                },
                                                fontSize = 10.sp,
                                                color = if (state.roleRouting.orchestratorEnabled && !state.policy.criticGateEnabled) cs.primary else cs.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = state.policy.criticGateEnabled,
                                            onCheckedChange = { on -> vm.updatePolicy { it.copy(criticGateEnabled = on) } }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Search bar when multiple models exist
            if (state.selectableModels.size >= 5) {
                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Filter models (gemini, free, llama, claude...)", fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Grouped Connected Cloud APIs & their Multi-Model Rosters
            if (readyProfiles.isNotEmpty()) {
                val sectionTitle = when {
                    providerCounts.cloudApiKeyCount > 0 && providerCounts.customEndpointCount > 0 ->
                        "Connected Cloud APIs & LAN"
                    providerCounts.customEndpointCount > 0 ->
                        "Connected LAN / Custom Endpoints"
                    else -> "Connected Cloud APIs"
                }
                item {
                    Text(sectionTitle, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                }
                readyProfiles.forEach { prof ->
                    val effId = prof.effectiveId()
                    val preset = CloudProviderCatalog.byId(prof.presetId)
                    val modelsForProf = targetsByProfile[effId].orEmpty()
                    val health = state.providerHealth[effId]
                    val coolingSec = health?.cooldownRemainingSec() ?: 0L
                    val isBrowsing = browsingProfileId == effId
                    val liveFetched = state.fetchedCloudModels[effId].orEmpty()

                    item(key = "prof-$effId") {
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.32f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                // Profile Header + Health / Cooldown Badge + Browse /models + Delete
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (coolingSec > 0L) ext.warning else ext.success)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            prof.friendlyAccountName(preset),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onSurface
                                        )
                                        val healthText = when {
                                            coolingSec > 0L -> "Rate-limit cooldown (${coolingSec}s) · ${health?.totalRequests ?: 0} req"
                                            health != null && health.totalRequests > 0 -> "${health.totalRequests} req · avg ${health.avgLatencyMs}ms"
                                            else -> preset?.badge ?: "Connected"
                                        }
                                        Text(healthText, fontSize = 10.5.sp, color = if (coolingSec > 0L) ext.warning else cs.onSurfaceVariant)
                                    }
                                    TextButton(
                                        onClick = {
                                            if (isBrowsing) {
                                                browsingProfileId = null
                                            } else {
                                                browsingProfileId = effId
                                                if (liveFetched.isEmpty()) {
                                                    vm.fetchCloudModels(effId, prof.baseUrl, prof.apiKey)
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            if (state.fetchingCloudModelsFor == effId) "Loading..." else if (isBrowsing) "Hide" else "+ Pin /models",
                                            fontSize = 11.sp
                                        )
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteProfile = effId to prof.friendlyAccountName(preset) },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Remove key", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    }
                                }

                                // Pinned Model Rows (1-tap Activate OR `+ @Chat` compare chip!)
                                modelsForProf.forEach { target ->
                                    Surface(
                                        color = if (target.isActive) ext.success.copy(alpha = 0.13f) else cs.surface,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .border(
                                                if (target.isActive) 1.dp else 0.6.dp,
                                                if (target.isActive) ext.success else ext.hairline,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .clickable {
                                                vm.activateModelTarget(target)
                                                onDismiss()
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    target.shortLabel,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = if (target.isActive) FontWeight.Bold else FontWeight.Medium,
                                                    color = cs.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (target.modelName != target.shortLabel) {
                                                    Text(
                                                        target.modelName,
                                                        fontSize = 10.sp,
                                                        color = cs.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Surface(
                                                color = cs.primaryContainer.copy(alpha = 0.5f),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.clickable {
                                                    onInsertModelChip(target)
                                                    onDismiss()
                                                }
                                            ) {
                                                Text(
                                                    "+ @Chat",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cs.primary,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                                )
                                            }
                                            if (target.isActive) {
                                                Icon(Icons.Default.CheckCircle, contentDescription = "Active", tint = ext.success, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                // Live `/models` discovery & star-pinning drawer
                                AnimatedVisibility(visible = isBrowsing) {
                                    Column(
                                        modifier = Modifier.padding(top = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val pinnedSet = prof.rosterModels(preset).toSet()
                                        if (liveFetched.isEmpty()) {
                                            Text(
                                                if (state.fetchingCloudModelsFor == effId) "Fetching live /models..." else "No live /models returned yet.",
                                                fontSize = 11.sp,
                                                color = cs.onSurfaceVariant
                                            )
                                        } else {
                                            Text("Tap ☆ to pin/unpin into Chatbox Roster:", fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                                            liveFetched.take(18).forEach { mId ->
                                                val isPinned = mId in pinnedSet
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { vm.togglePinModelOnProfile(effId, mId) }
                                                        .padding(vertical = 4.dp, horizontal = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        if (isPinned) Icons.Default.Star else Icons.Default.StarBorder,
                                                        contentDescription = null,
                                                        tint = if (isPinned) ext.warning else cs.onSurfaceVariant,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(
                                                        mId,
                                                        fontSize = 11.5.sp,
                                                        color = cs.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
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
                }
            }

            // Engine Mode Selector
            item {
                HorizontalDivider(color = ext.hairline)
                Spacer(Modifier.height(4.dp))
                Text("Engine Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModelProviderType.entries.forEach { p ->
                        val selected = state.llmConfig.providerType == p
                        FilterChip(
                            selected = selected,
                            onClick = {
                                vm.updateLlmConfig(state.llmConfig.copy(providerType = p))
                                onDismiss()
                            },
                            label = {
                                Text(
                                    when (p) {
                                        ModelProviderType.LOCAL_GGUF -> "GGUF"
                                        ModelProviderType.OPENAI_COMPATIBLE -> "Cloud/LAN"
                                        ModelProviderType.MOCK -> "Mock"
                                    },
                                    fontSize = 11.5.sp
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Installed Local GGUF Models
            if (state.installedModels.isNotEmpty()) {
                item {
                    HorizontalDivider(color = ext.hairline)
                    Spacer(Modifier.height(4.dp))
                    Text("Installed Local GGUF Models", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                }
                state.installedModels.forEach { m ->
                    item(key = "gguf-${m.id}") {
                        val isLoaded = state.loadedGgufPath == m.filePath
                        val isLoading = state.loadingModelId == m.id
                        Surface(
                            color = if (isLoaded) ext.success.copy(alpha = 0.12f) else cs.surfaceVariant.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, if (isLoaded) ext.success else ext.hairline, RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.loadGgufModel(m)
                                    onDismiss()
                                }
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(m.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    Text("${m.quant} · ${m.sizeBytes / (1024 * 1024)} MB", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                }
                                if (isLoading) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else if (isLoaded) {
                                    Text("Loaded", fontSize = 11.sp, color = ext.success, fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Load", fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    pendingDeleteProfile?.let { (delId, delLabel) ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            title = { Text("Remove API Key?") },
            text = { Text("Remove saved API key profile \"$delLabel\"? You can reconnect it anytime.", fontSize = 13.sp) },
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

@Composable
private fun RoleBindingRow(
    roleLabel: String,
    selectedTargetId: String,
    targets: List<SelectableModelTarget>,
    onSelect: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(roleLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = selectedTargetId.isBlank(),
                onClick = { onSelect("") },
                label = { Text("Active", fontSize = 10.5.sp) }
            )
            targets.take(10).forEach { t ->
                FilterChip(
                    selected = selectedTargetId == t.targetId,
                    onClick = { onSelect(t.targetId) },
                    label = {
                        Text(
                            "${t.providerBadge}: ${t.shortLabel.take(16)}",
                            fontSize = 10.5.sp,
                            maxLines = 1
                        )
                    }
                )
            }
        }
    }
}
