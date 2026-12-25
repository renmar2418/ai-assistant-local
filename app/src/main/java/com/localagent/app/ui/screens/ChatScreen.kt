package com.localagent.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.shadow
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.*
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.ToolActivityItem
import com.localagent.app.ui.theme.LocalAgentColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: MainUiState,
    vm: MainViewModel
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    val copyToClipboard: (String) -> Unit = { text ->
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("AI Assistant Local", text))
    }

    var inputText by remember { mutableStateOf("") }
    var planExpanded by remember { mutableStateOf(false) }
    var toolsAccordionExpanded by remember { mutableStateOf(false) }

    var showPlusSheet by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.streamingText.length, state.pendingApproval) {
        val total = state.messages.size + (if (state.isRunning) 1 else 0)
        if (total > 0) {
            listState.scrollToItem((total - 1).coerceAtLeast(0))
        }
    }

    val activeModelShort = remember(state.llmConfig, state.loadedGgufPath) {
        when (state.llmConfig.providerType) {
            ModelProviderType.LOCAL_GGUF -> state.llmConfig.modelName.take(18).ifBlank { "GGUF" }
            ModelProviderType.OPENAI_COMPATIBLE -> state.llmConfig.modelName.take(18).ifBlank { "LAN API" }
            ModelProviderType.MOCK -> "Mock"
        }
    }

    val modeAccent = when (state.policy.mode) {
        PermissionMode.SANDBOXED -> ext.success
        PermissionMode.BALANCED -> ext.warning
        PermissionMode.UNRESTRICTED -> ext.danger
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .imePadding()
    ) {
        // Resumable checkpoint banner
        val waitingCp = state.resumableThreads.firstOrNull { it.threadId != state.threadId }
        if (waitingCp != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ext.warning.copy(alpha = 0.12f))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Restore, contentDescription = null, tint = ext.warning, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Interrupted run saved (${waitingCp.status.name})",
                    color = ext.warning,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.resumeThread(waitingCp) }) {
                    Text("Resume", color = ext.warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Full-height editorial conversation stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (state.messages.isEmpty() && !state.isRunning) {
                item {
                    AntigravityEmptyState(onPromptPick = { inputText = it })
                }
            }

            // Guardrail warnings
            items(state.guardrailWarnings) { warning ->
                Surface(
                    color = ext.danger.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, ext.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(warning, color = ext.danger, fontSize = 12.sp)
                    }
                }
            }

            // Multi-agent status pill strip
            if (state.multiAgentStatus.isNotEmpty()) {
                item {
                    Surface(
                        color = cs.tertiaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, cs.tertiary.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Multi-Agent Team", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.tertiary)
                            state.multiAgentStatus.forEach { (role, msg) ->
                                Text("• ${role.label}: $msg", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // Collapsible Plan/Steps card (shown when a plan exists)
            state.currentPlan?.let { plan ->
                item {
                    val done = plan.steps.count { it.status == PlanStepStatus.COMPLETED }
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { planExpanded = !planExpanded },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Checklist, contentDescription = null, tint = cs.primary, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Steps · $done/${plan.steps.size} (rev ${plan.revision})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    if (planExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            AnimatedVisibility(visible = planExpanded) {
                                Column(
                                    modifier = Modifier.padding(top = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    plan.steps.forEach { step ->
                                        val iconColor = when (step.status) {
                                            PlanStepStatus.COMPLETED -> ext.success
                                            PlanStepStatus.FAILED -> ext.danger
                                            PlanStepStatus.IN_PROGRESS -> cs.primary
                                            else -> cs.onSurfaceVariant
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(iconColor))
                                            Text(step.title, fontSize = 12.sp, color = cs.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Messages (compact user pills vs full-width editorial assistant replies with Copy!)
            items(state.messages, key = { it.id }) { msg ->
                if (msg.role == ChatRole.USER) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Surface(
                            color = ext.userBubbleBg,
                            shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                            modifier = Modifier.widthIn(max = 310.dp)
                        ) {
                            Text(
                                msg.content,
                                color = cs.onSurface,
                                fontSize = 14.5.sp,
                                lineHeight = 21.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    }
                } else {
                    EditorialAssistantMessage(
                        content = msg.content,
                        label = msg.specialistRole?.label ?: activeModelShort,
                        isStreaming = false,
                        onCopy = copyToClipboard
                    )
                }
            }

            // Antigravity Thought / Tool Activity Accordion
            if (state.toolActivity.isNotEmpty() || (!state.isRunning && (state.thoughtDurationMs > 0L || state.lastPerfSummary.isNotBlank()))) {
                item {
                    ToolActivityAccordion(
                        items = state.toolActivity,
                        thoughtMs = state.thoughtDurationMs,
                        perfSummary = state.lastPerfSummary,
                        expanded = toolsAccordionExpanded || state.isRunning,
                        onToggle = { toolsAccordionExpanded = !toolsAccordionExpanded }
                    )
                }
            }

            // Live streaming assistant reply (shows Thinking... before first token, then streams tokens with cursor!)
            if (state.isRunning) {
                item {
                    EditorialAssistantMessage(
                        content = if (state.streamingText.isEmpty()) "Thinking..." else state.streamingText + "▍",
                        label = activeModelShort,
                        isStreaming = true,
                        onCopy = {}
                    )
                }
            }

            // Inline Human-in-the-Loop Approval Card
            state.pendingApproval?.let { approval ->
                item {
                    ApprovalCard(
                        approval = approval,
                        onApprove = {
                            vm.submitApproval(
                                ApprovalDecision(approval.approvalId, approved = true, actorId = state.policy.ownerActorId)
                            )
                        },
                        onReject = {
                            vm.submitApproval(
                                ApprovalDecision(
                                    approval.approvalId,
                                    approved = false,
                                    rejectionReason = "User declined in chatbox",
                                    actorId = state.policy.ownerActorId
                                )
                            )
                        }
                    )
                }
            }
        }

        // Antigravity Floating Composer Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Surface(
                color = ext.composerBg,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(
                        elevation = 6.dp,
                        shape = RoundedCornerShape(24.dp),
                        ambientColor = Color.Black.copy(alpha = 0.14f),
                        spotColor = Color.Black.copy(alpha = 0.14f)
                    )
                    .border(1.dp, ext.hairline, RoundedCornerShape(24.dp))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
                ) {
                    TextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                "Ask anything...",
                                fontSize = 15.sp,
                                color = cs.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        },
                        maxLines = 5,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            color = cs.onSurface
                        ),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = cs.primary
                        )
                    )

                    // Single compact toolbar tucked inside composer card
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // [+] Tools, Style & Attach trigger
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(34.dp)
                                .clickable { showPlusSheet = true }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "Tools and attachments",
                                    tint = cs.onSurface,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        // [Mode ▾] Permission mode pill
                        Surface(
                            color = modeAccent.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .height(32.dp)
                                .border(0.75.dp, modeAccent.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                                .clickable { showModeSheet = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    when (state.policy.mode) {
                                        PermissionMode.SANDBOXED -> Icons.Default.Shield
                                        PermissionMode.BALANCED -> Icons.Default.Tune
                                        PermissionMode.UNRESTRICTED -> Icons.Default.Bolt
                                    },
                                    contentDescription = null,
                                    tint = modeAccent,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    state.policy.mode.label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = modeAccent,
                                    maxLines = 1
                                )
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = modeAccent, modifier = Modifier.size(14.dp))
                            }
                        }

                        // [✦ Model ▾] Instant model switcher pill
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(32.dp)
                                .border(0.75.dp, ext.hairline, RoundedCornerShape(16.dp))
                                .clickable { showModelSheet = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(13.dp))
                                Text(
                                    activeModelShort,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // Antigravity Circular Up-Arrow Send / Square Stop button
                        if (state.isRunning) {
                            FilledIconButton(
                                onClick = { vm.stopRun() },
                                modifier = Modifier.size(36.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.danger)
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        } else {
                            val canSend = inputText.isNotBlank()
                            FilledIconButton(
                                onClick = {
                                    if (canSend) {
                                        vm.sendMessage(inputText)
                                        inputText = ""
                                    }
                                },
                                modifier = Modifier.size(36.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (canSend) cs.onBackground else cs.surfaceVariant,
                                    contentColor = if (canSend) cs.background else cs.onSurfaceVariant
                                )
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Send", modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // [+] Tools, Execution Style (Auto/Fast/Planning), Team & File Attach Sheet
    if (showPlusSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPlusSheet = false },
            containerColor = cs.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Tools & Context", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)

                // Execution Style: Auto / Fast / Planning
                Text("Response Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExecutionStyle.entries.forEach { st ->
                        FilterChip(
                            selected = state.policy.executionStyle == st,
                            onClick = { vm.setExecutionStyle(st) },
                            label = { Text(st.label, fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text(state.policy.executionStyle.description, fontSize = 11.sp, color = cs.onSurfaceVariant)

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleSmartContext() }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Smart Auto Context", fontSize = 13.sp, color = cs.onSurface)
                        Text("Omit unused tools & inject top-3 relevant RAG docs", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.smartContextEnabled, onCheckedChange = { vm.toggleSmartContext() })
                }
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.togglePromptCache() }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("KV Prompt Cache", fontSize = 13.sp, color = cs.onSurface)
                        Text("Reuse prompt prefix across turns for faster replies", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.promptCacheEnabled, onCheckedChange = { vm.togglePromptCache() })
                }

                HorizontalDivider(color = ext.hairline)

                // Agent Mode Switch
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgentMode.entries.forEach { m ->
                        val selected = state.agentMode == m
                        FilterChip(
                            selected = selected,
                            onClick = { vm.setAgentMode(m) },
                            label = { Text(if (m == AgentMode.SINGLE) "Single Agent" else "Multi-Agent Team", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(
                                    if (m == AgentMode.SINGLE) Icons.Default.Person else Icons.Default.Groups,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HorizontalDivider(color = ext.hairline)
                Text("Enabled Tool Categories", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)

                listOf(ToolCategory.FILES, ToolCategory.TERMINAL, ToolCategory.BROWSER, ToolCategory.GITHUB, ToolCategory.MCP).forEach { cat ->
                    val enabled = state.policy.toggles.isEnabled(cat)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { vm.toggleToolCategory(cat) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(cat.label, fontSize = 14.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                        Switch(checked = enabled, onCheckedChange = { vm.toggleToolCategory(cat) })
                    }
                }

                if (state.workspaceEntries.isNotEmpty()) {
                    HorizontalDivider(color = ext.hairline)
                    Text("Quick-Reference Workspace File", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.workspaceEntries.filter { !it.isDirectory }.take(8).forEach { f ->
                            AssistChip(
                                onClick = {
                                    inputText = if (inputText.isBlank()) "Read file ${f.path} " else "$inputText @${f.path} "
                                    showPlusSheet = false
                                },
                                label = { Text(f.name, fontSize = 11.sp) },
                                leadingIcon = { Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(14.dp)) }
                            )
                        }
                    }
                }
            }
        }
    }

    // [Mode ▾] Permission Mode Sheet
    if (showModeSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModeSheet = false },
            containerColor = cs.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Permission Mode", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                PermissionMode.entries.forEach { mode ->
                    val selected = state.policy.mode == mode
                    val accent = when (mode) {
                        PermissionMode.SANDBOXED -> ext.success
                        PermissionMode.BALANCED -> ext.warning
                        PermissionMode.UNRESTRICTED -> ext.danger
                    }
                    Surface(
                        color = if (selected) accent.copy(alpha = 0.12f) else cs.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, if (selected) accent else ext.hairline, RoundedCornerShape(14.dp))
                            .clickable {
                                vm.setPermissionMode(mode)
                                showModeSheet = false
                            }
                    ) {
                        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (mode) {
                                    PermissionMode.SANDBOXED -> Icons.Default.Shield
                                    PermissionMode.BALANCED -> Icons.Default.Tune
                                    PermissionMode.UNRESTRICTED -> Icons.Default.Bolt
                                },
                                contentDescription = null,
                                tint = accent
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(mode.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                Text(mode.shortDescription, fontSize = 12.sp, color = cs.onSurfaceVariant)
                            }
                            if (selected) Icon(Icons.Default.CheckCircle, contentDescription = null, tint = accent)
                        }
                    }
                }
            }
        }
    }

    // [✦ Model ▾] Instant Model Switcher Sheet
    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            containerColor = cs.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Switch Model", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)

                ModelProviderType.entries.forEach { p ->
                    val selected = state.llmConfig.providerType == p
                    Surface(
                        color = if (selected) cs.primaryContainer.copy(alpha = 0.65f) else cs.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, if (selected) cs.primary else ext.hairline, RoundedCornerShape(12.dp))
                            .clickable {
                                vm.updateLlmConfig(state.llmConfig.copy(providerType = p))
                                showModelSheet = false
                            }
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(p.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface, modifier = Modifier.weight(1f))
                            if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                if (state.installedModels.isNotEmpty()) {
                    HorizontalDivider(color = ext.hairline)
                    Text("Installed Local GGUF Models", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                    state.installedModels.forEach { m ->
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
                                    showModelSheet = false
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
                } else {
                    Text(
                        "No local .gguf models yet. Open Models from the sidebar to browse Hugging Face or import one.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorialAssistantMessage(
    content: String,
    label: String,
    isStreaming: Boolean,
    onCopy: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val segments = remember(content) { splitCodeBlocks(content) }
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isStreaming) {
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp, color = cs.primary)
            } else {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
            }
            Text(
                label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant
            )
        }

        segments.forEach { seg ->
            if (seg.isCode) {
                Surface(
                    color = ext.codeBg,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceVariant.copy(alpha = 0.55f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                seg.lang.ifBlank { "code" },
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "Copy",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                                modifier = Modifier.clickable { onCopy(seg.text) }
                            )
                        }
                        Text(
                            seg.text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = cs.onSurface,
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp)
                        )
                    }
                }
            } else if (seg.text.isNotBlank()) {
                Text(
                    seg.text,
                    color = if (isStreaming && content == "Thinking...") cs.onSurfaceVariant else cs.onBackground,
                    fontSize = 14.5.sp,
                    lineHeight = 22.sp
                )
            }
        }

        if (!isStreaming && content.isNotBlank()) {
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            onCopy(content)
                            copied = true
                        }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy response",
                        tint = if (copied) ext.success else cs.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        if (copied) "Copied" else "Copy",
                        fontSize = 11.sp,
                        color = if (copied) ext.success else cs.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolActivityAccordion(
    items: List<ToolActivityItem>,
    thoughtMs: Long,
    perfSummary: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val timeLabel = if (thoughtMs > 0L) "Thought for ${"%.1f".format(thoughtMs / 1000.0)}s" else "Activity"
    val toolsLabel = if (items.isNotEmpty()) " · ${items.size} tool${if (items.size == 1) "" else "s"}" else ""
    val perfLabel = if (perfSummary.isNotBlank()) " · $perfSummary" else ""

    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { if (items.isNotEmpty()) onToggle() },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "$timeLabel$toolsLabel$perfLabel",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (items.isNotEmpty()) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            AnimatedVisibility(visible = expanded && items.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                item.toolName,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = cs.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                item.status,
                                fontSize = 10.sp,
                                color = if (item.status.startsWith("ERR")) ext.danger else ext.success
                            )
                        }
                        if (item.preview.isNotBlank()) {
                            Text(
                                item.preview,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalCard(
    approval: PendingApproval,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = ext.warning.copy(alpha = 0.10f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ext.warning.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = ext.warning, modifier = Modifier.size(18.dp))
                Text(
                    "Approval Required · ${approval.category.label}",
                    fontWeight = FontWeight.SemiBold,
                    color = ext.warning,
                    fontSize = 13.sp
                )
            }
            if (approval.lethalTrifectaFlagged) {
                Text(
                    "⚠ Lethal Trifecta composition risk flagged",
                    color = ext.danger,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(approval.reason, color = cs.onSurface, fontSize = 12.sp)
            Surface(color = ext.codeBg, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${approval.toolCall.name}(${approval.toolCall.argumentsJson})",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = cs.primary,
                    modifier = Modifier.padding(8.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Approve & Resume", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onReject,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Reject", color = ext.danger, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun AntigravityEmptyState(onPromptPick: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(ext.sparkleStart, ext.sparkleEnd))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
        }
        Text(
            "What can I help you build?",
            style = MaterialTheme.typography.titleLarge,
            fontSize = 23.sp,
            color = cs.onBackground
        )
        Text(
            "100% on-device agent with Terminal, Browser, Files, RAG, GitHub & GGUF models.",
            fontSize = 13.sp,
            color = cs.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        val starters = listOf(
            "List files in my workspace",
            "Run terminal calc 42 * 16 + 7",
            "Search docs in RAG knowledge base",
            "Create a note to remember to test Gemma 3 1B",
            "Open https://example.com in browser"
        )
        starters.forEach { sample ->
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, ext.hairline, RoundedCornerShape(16.dp))
                    .clickable { onPromptPick(sample) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(sample, fontSize = 13.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
                    Icon(Icons.Default.ArrowOutward, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

private data class MessageSegment(val isCode: Boolean, val lang: String, val text: String)

private fun splitCodeBlocks(text: String): List<MessageSegment> {
    val result = mutableListOf<MessageSegment>()
    val regex = Regex("```([a-zA-Z0-9_+-]*)\\n?(.*?)```", RegexOption.DOT_MATCHES_ALL)
    var lastEnd = 0
    for (m in regex.findAll(text)) {
        if (m.range.first > lastEnd) {
            result.add(MessageSegment(false, "", text.substring(lastEnd, m.range.first).trim()))
        }
        result.add(MessageSegment(true, m.groupValues[1], m.groupValues[2].trimEnd()))
        lastEnd = m.range.last + 1
    }
    if (lastEnd < text.length) {
        result.add(MessageSegment(false, "", text.substring(lastEnd).trim()))
    }
    return if (result.isEmpty()) listOf(MessageSegment(false, "", text)) else result
}
