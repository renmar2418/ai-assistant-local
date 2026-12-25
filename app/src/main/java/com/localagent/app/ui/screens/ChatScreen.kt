package com.localagent.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.CloudProviderCatalog
import com.localagent.app.core.model.*
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.components.MarkdownRenderer
import com.localagent.app.ui.components.UnifiedDiffCard
import com.localagent.app.ui.theme.LocalAgentColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: MainUiState,
    vm: MainViewModel,
    onNavigateTab: (AppTab) -> Unit = {}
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

    var showPlusSheet by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var expandedUserMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var rewindDialogEditPrefill by remember { mutableStateOf(false) }

    val requestRewind: (String, Boolean) -> Unit = { msgId, prefillEdit ->
        val files = vm.getRollbackFilesForMessage(msgId)
        if (files.isNotEmpty()) {
            rewindDialogMsgId = msgId
            rewindDialogFiles = files
            rewindDialogEditPrefill = prefillEdit
        } else {
            vm.rewindToMessage(msgId, restoreFiles = false) { removed ->
                if (prefillEdit) inputText = removed
            }
        }
    }

    val attachFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.attachDocumentUri(uri) { relPath ->
                inputText = if (inputText.isBlank()) "Inspect $relPath " else "$inputText @$relPath "
            }
        }
    }

    val listState = rememberLazyListState()

    LaunchedEffect(
        state.messages.size,
        state.streamingText.length,
        state.streamingThinking.length,
        state.draftingToolName,
        state.pendingApproval,
        state.pendingQuestion
    ) {
        val total = state.messages.size + (if (state.isRunning) 1 else 0) + (if (state.pendingApproval != null) 1 else 0)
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

        // Full-height chronological turn timeline
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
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

            // Pinned active Plan Checklist card (when update_plan or PLANNING mode sets a plan)
            state.currentPlan?.let { plan ->
                item {
                    PlanChecklistCard(
                        plan = plan,
                        expanded = planExpanded,
                        onToggle = { planExpanded = !planExpanded }
                    )
                }
            }

            // Persisted Chronological Turn Timeline (USER + ASSISTANT + TOOL inline!)
            items(state.messages, key = { it.id }) { msg ->
                when (msg.role) {
                    ChatRole.USER -> {
                        val actionsOpen = expandedUserMsgId == msg.id
                        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                            Surface(
                                color = ext.userBubbleBg,
                                shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                                modifier = Modifier
                                    .widthIn(max = 310.dp)
                                    .clickable {
                                        expandedUserMsgId = if (actionsOpen) null else msg.id
                                    }
                            ) {
                                Text(
                                    msg.content,
                                    color = cs.onSurface,
                                    fontSize = 14.5.sp,
                                    lineHeight = 21.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                )
                            }
                            AnimatedVisibility(visible = actionsOpen && !state.isRunning) {
                                Row(
                                    modifier = Modifier.padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Copy",
                                        fontSize = 11.sp,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.clickable {
                                            copyToClipboard(msg.content)
                                            expandedUserMsgId = null
                                        }
                                    )
                                    Text(
                                        "Edit & Re-run",
                                        fontSize = 11.sp,
                                        color = cs.primary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable {
                                            expandedUserMsgId = null
                                            requestRewind(msg.id, true)
                                        }
                                    )
                                    Text(
                                        "Rewind",
                                        fontSize = 11.sp,
                                        color = ext.warning,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable {
                                            expandedUserMsgId = null
                                            requestRewind(msg.id, false)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    ChatRole.TOOL -> {
                        InlineToolCallCard(
                            msg = msg,
                            onCopy = copyToClipboard,
                            onNavigateTab = onNavigateTab
                        )
                    }

                    ChatRole.ASSISTANT -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (msg.thinking.isNotBlank() || msg.perfSummary.isNotBlank() || msg.durationMs > 0L) {
                                ThoughtAccordionCard(
                                    thinking = msg.thinking,
                                    durationMs = msg.durationMs,
                                    perfSummary = msg.perfSummary,
                                    live = false
                                )
                            }
                            if (msg.content.isNotBlank()) {
                                EditorialAssistantMessage(
                                    content = msg.content,
                                    label = msg.specialistRole?.label ?: activeModelShort,
                                    isStreaming = false,
                                    onCopy = copyToClipboard,
                                    onRetry = if (!state.isRunning) {
                                        { vm.retryFromMessage(msg.id) }
                                    } else null,
                                    onRewind = if (!state.isRunning) {
                                        { requestRewind(msg.id, false) }
                                    } else null
                                )
                            }
                        }
                    }

                    ChatRole.SYSTEM -> Unit
                }
            }

            // Live streaming turn: Live Thought + Tool Drafting Pill + Live Markdown Prose
            if (state.isRunning) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.streamingThinking.isNotBlank()) {
                            ThoughtAccordionCard(
                                thinking = state.streamingThinking,
                                durationMs = 0L,
                                perfSummary = "",
                                live = true
                            )
                        }
                        state.draftingToolName?.let { toolName ->
                            Surface(
                                color = cs.primaryContainer.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, cs.primary.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = cs.primary)
                                    Text(
                                        "Running `$toolName`...",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = cs.primary,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                        if (state.streamingText.isNotEmpty() || (state.streamingThinking.isBlank() && state.draftingToolName == null)) {
                            EditorialAssistantMessage(
                                content = if (state.streamingText.isEmpty()) "Thinking..." else state.streamingText + "▍",
                                label = activeModelShort,
                                isStreaming = true,
                                onCopy = {}
                            )
                        }
                    }
                }
            }

            // Interactive Ask-User Quick-Reply Card
            state.pendingQuestion?.let { q ->
                item {
                    PendingQuestionCard(
                        question = q,
                        onPickOption = { chosen -> vm.sendMessage(chosen) }
                    )
                }
            }

            // Smart Human-in-the-Loop Approval Card (Diff Preview + Edit Args + Allow for Chat)
            state.pendingApproval?.let { approval ->
                item {
                    SmartApprovalCard(
                        approval = approval,
                        onCopy = copyToClipboard,
                        onApprove = { editedArgs, allowForSession ->
                            vm.submitApproval(
                                ApprovalDecision(
                                    approvalId = approval.approvalId,
                                    approved = true,
                                    editedArgumentsJson = editedArgs,
                                    actorId = state.policy.ownerActorId,
                                    allowForSession = allowForSession
                                )
                            )
                        },
                        onReject = { reason ->
                            vm.submitApproval(
                                ApprovalDecision(
                                    approvalId = approval.approvalId,
                                    approved = false,
                                    rejectionReason = reason.ifBlank { "User declined in chatbox" },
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

    // [+] Tools, Execution Style, Team & File Attach Sheet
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tools & Context", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
                    FilledTonalButton(
                        onClick = {
                            showPlusSheet = false
                            attachFileLauncher.launch(arrayOf("*/*"))
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Attach File", fontSize = 12.sp)
                    }
                }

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
                        Text("Semantic tool routing & top-3 relevant RAG docs", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.smartContextEnabled, onCheckedChange = { vm.toggleSmartContext() })
                }
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.togglePromptCache() }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("KV Prompt Cache", fontSize = 13.sp, color = cs.onSurface)
                        Text("Reuse pinned system & prompt prefix across turns", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.promptCacheEnabled, onCheckedChange = { vm.togglePromptCache() })
                }

                HorizontalDivider(color = ext.hairline)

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

                listOf(
                    ToolCategory.FILES,
                    ToolCategory.TERMINAL,
                    ToolCategory.BROWSER,
                    ToolCategory.GITHUB,
                    ToolCategory.MCP,
                    ToolCategory.ANDROID,
                    ToolCategory.HARNESS
                ).forEach { cat ->
                    val enabled = state.policy.toggles.isEnabled(cat)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { vm.toggleToolCategory(cat) }
                            .padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(cat.label, fontSize = 13.5.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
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
                                leadingIcon = { Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(14.dp)) }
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

    // [✦ Model ▾] Instant Model Switcher Sheet (Paste-Key-Only Quick Connect + Free Cloud + Local GGUF)
    if (showModelSheet) {
        var sheetQuickKey by remember { mutableStateOf("") }
        val sheetDetected = remember(sheetQuickKey) { CloudProviderCatalog.detectFromApiKey(sheetQuickKey) }
        val readyCloudProfiles = remember(state.cloudProfiles) {
            state.cloudProfiles.filter { p ->
                val preset = CloudProviderCatalog.byId(p.presetId)
                p.isReady(preset?.requiresApiKey ?: true)
            }
        }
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Switch Model", style = MaterialTheme.typography.titleMedium, color = cs.onSurface, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            showModelSheet = false
                            onNavigateTab(AppTab.MODELS)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Advanced", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Zero-config Paste API Key Only bar right inside the chat switcher!
                Surface(
                    color = cs.primaryContainer.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Quick Connect (Paste API Key Only)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = sheetQuickKey,
                                onValueChange = { sheetQuickKey = it },
                                placeholder = { Text("sk-or-v1-..., AIza..., gsk_...", fontSize = 11.5.sp) },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    vm.quickConnectApiKey(sheetQuickKey)
                                    sheetQuickKey = ""
                                    showModelSheet = false
                                },
                                enabled = sheetDetected != null,
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Use", fontSize = 12.sp) }
                        }
                        if (sheetDetected != null) {
                            Text(
                                "✓ Detected ${sheetDetected.displayName} · ${sheetDetected.defaultModel}",
                                fontSize = 11.sp,
                                color = ext.success,
                                fontWeight = FontWeight.Medium
                            )
                        } else if (sheetQuickKey.length >= 6) {
                            Text(
                                "Unknown key prefix — tap Advanced to pick a custom provider.",
                                fontSize = 11.sp,
                                color = ext.warning
                            )
                        }
                    }
                }

                // 1-tap Free Cloud Presets
                Text("Connected Cloud APIs", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                if (readyCloudProfiles.isNotEmpty()) {
                    readyCloudProfiles.forEach { prof ->
                        val isActive = state.llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                            state.llmConfig.activeCloudPresetId == prof.presetId
                        Surface(
                            color = if (isActive) ext.success.copy(alpha = 0.13f) else cs.surfaceVariant.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, if (isActive) ext.success else ext.hairline, RoundedCornerShape(12.dp))
                                .clickable {
                                    vm.activateCloudProfile(prof)
                                    showModelSheet = false
                                }
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Cloud, contentDescription = null, tint = if (isActive) ext.success else cs.primary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(prof.displayName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    Text(prof.modelName, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (isActive) {
                                    Text("Active", fontSize = 11.sp, color = ext.success, fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Use", fontSize = 11.sp, color = cs.primary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                } else {
                    Surface(
                        color = cs.primaryContainer.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.75.dp, cs.primary.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .clickable {
                                showModelSheet = false
                                onNavigateTab(AppTab.MODELS)
                            }
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Bolt, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Add a Free Cloud API (Gemini, Groq, OpenRouter)", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                Text("Get 100–1,500 tok/s speed instead of slow phone CPU inference.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                HorizontalDivider(color = ext.hairline)
                Text("Engine Mode", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModelProviderType.entries.forEach { p ->
                        val selected = state.llmConfig.providerType == p
                        FilterChip(
                            selected = selected,
                            onClick = {
                                vm.updateLlmConfig(state.llmConfig.copy(providerType = p))
                                showModelSheet = false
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

    // Full Harness Rewind + File Rollback Dialog (Claude Code /rewind style)
    rewindDialogMsgId?.let { targetId ->
        AlertDialog(
            onDismissRequest = { rewindDialogMsgId = null },
            title = { Text("Rewind Conversation") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "This turn modified ${rewindDialogFiles.size} workspace file(s):",
                        fontSize = 13.sp,
                        color = cs.onSurface
                    )
                    rewindDialogFiles.take(6).forEach { p ->
                        Text("• $p", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = cs.primary)
                    }
                    Text(
                        "Restore those files to their pre-edit state, or rewind chat messages only?",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val prefill = rewindDialogEditPrefill
                    rewindDialogMsgId = null
                    vm.rewindToMessage(targetId, restoreFiles = true) { removed ->
                        if (prefill) inputText = removed
                    }
                }) { Text("Rewind & Restore Files", fontSize = 12.sp) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        val prefill = rewindDialogEditPrefill
                        rewindDialogMsgId = null
                        vm.rewindToMessage(targetId, restoreFiles = false) { removed ->
                            if (prefill) inputText = removed
                        }
                    }) { Text("Chat Only", fontSize = 12.sp) }
                    TextButton(onClick = { rewindDialogMsgId = null }) { Text("Cancel", fontSize = 12.sp) }
                }
            }
        )
    }
}

@Composable
private fun ThoughtAccordionCard(
    thinking: String,
    durationMs: Long,
    perfSummary: String,
    live: Boolean
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var expanded by remember(live) { mutableStateOf(live) }
    val timeLabel = when {
        live -> "Thinking..."
        durationMs > 0L -> "Thought for ${"%.1f".format(durationMs / 1000.0)}s"
        else -> "Thought"
    }
    val perfLabel = if (perfSummary.isNotBlank()) " · $perfSummary" else ""

    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.42f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = thinking.isNotBlank()) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (live) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.6.dp, color = cs.primary)
                } else {
                    Icon(Icons.Default.Psychology, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    "$timeLabel$perfLabel",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (thinking.isNotBlank()) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            AnimatedVisibility(visible = expanded && thinking.isNotBlank()) {
                Text(
                    thinking,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun InlineToolCallCard(
    msg: ChatMessage,
    onCopy: (String) -> Unit,
    onNavigateTab: (AppTab) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val toolName = msg.toolName ?: "tool"
    var expanded by remember(msg.id) { mutableStateOf(!msg.toolSuccess || msg.diffPreview != null) }

    val jumpTarget: Pair<String, AppTab>? = when {
        toolName.startsWith("terminal") -> "Shell" to AppTab.TERMINAL
        toolName.startsWith("browser") -> "Web" to AppTab.BROWSER
        toolName.startsWith("file_") || toolName.startsWith("rag_") -> "Files" to AppTab.FILES
        else -> null
    }

    val icon = when {
        toolName.startsWith("terminal") -> Icons.Default.Terminal
        toolName.startsWith("browser") -> Icons.Default.Public
        toolName.startsWith("file_") -> Icons.Default.Description
        toolName.startsWith("github") -> Icons.Default.Code
        toolName.startsWith("android") || toolName.startsWith("clipboard") -> Icons.Default.PhoneAndroid
        toolName == "update_plan" -> Icons.Default.Checklist
        else -> Icons.Default.Build
    }

    Surface(
        color = if (msg.toolSuccess) cs.surfaceVariant.copy(alpha = 0.48f) else ext.danger.copy(alpha = 0.08f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                0.75.dp,
                if (msg.toolSuccess) ext.hairline else ext.danger.copy(alpha = 0.45f),
                RoundedCornerShape(12.dp)
            )
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (msg.toolSuccess) cs.primary else ext.danger,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    toolName,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val statusText = if (msg.toolSuccess) {
                    if (msg.durationMs > 0L) "OK ${msg.durationMs}ms" else "OK"
                } else "ERR"
                Text(
                    statusText,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (msg.toolSuccess) ext.success else ext.danger
                )
                if (jumpTarget != null) {
                    Surface(
                        color = cs.surface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .border(0.6.dp, ext.hairline, RoundedCornerShape(8.dp))
                            .clickable { onNavigateTab(jumpTarget.second) }
                    ) {
                        Text(
                            jumpTarget.first,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = cs.primary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }

            msg.diffPreview?.takeIf { it.isNotBlank() }?.let { diff ->
                UnifiedDiffCard(diffText = diff, title = "Applied Diff", onCopy = onCopy)
            }

            msg.planSnapshot?.let { plan ->
                PlanChecklistCard(plan = plan, expanded = true, onToggle = {})
            }

            AnimatedVisibility(visible = expanded && msg.content.isNotBlank()) {
                Surface(
                    color = ext.codeBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        msg.content.take(1800),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanChecklistCard(
    plan: ExecutionPlan,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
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
                    .clickable { onToggle() },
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
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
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

@Composable
private fun PendingQuestionCard(
    question: PendingUserQuestion,
    onPickOption: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.primaryContainer.copy(alpha = 0.35f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, cs.primary.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                Text("Clarification Needed", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
            }
            Text(question.question, fontSize = 13.5.sp, color = cs.onSurface)
            if (question.options.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    question.options.forEach { opt ->
                        SuggestionChip(
                            onClick = { onPickOption(opt) },
                            label = { Text(opt, fontSize = 12.sp) }
                        )
                    }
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
    onCopy: (String) -> Unit,
    onRetry: (() -> Unit)? = null,
    onRewind: (() -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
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

        MarkdownRenderer(
            markdown = content,
            onCopy = onCopy,
            textColor = if (isStreaming && content == "Thinking...") cs.onSurfaceVariant else cs.onBackground
        )

        if (!isStreaming && content.isNotBlank()) {
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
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

                if (onRetry != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRetry() }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Retry", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        Text("Retry", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }

                if (onRewind != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRewind() }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Rewind", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        Text("Rewind", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartApprovalCard(
    approval: PendingApproval,
    onCopy: (String) -> Unit,
    onApprove: (editedArgsJson: String?, allowForSession: Boolean) -> Unit,
    onReject: (reason: String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var editExpanded by remember(approval.approvalId) { mutableStateOf(false) }
    var editedArgs by remember(approval.approvalId) { mutableStateOf(approval.toolCall.argumentsJson) }
    var rejectExpanded by remember(approval.approvalId) { mutableStateOf(false) }
    var rejectNote by remember(approval.approvalId) { mutableStateOf("") }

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
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (editExpanded) "Hide Args" else "Edit Args",
                    fontSize = 11.sp,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { editExpanded = !editExpanded }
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

            approval.diffPreview?.takeIf { it.isNotBlank() }?.let { diff ->
                UnifiedDiffCard(diffText = diff, title = "Proposed File Diff", onCopy = onCopy)
            }

            Surface(color = ext.codeBg, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${approval.toolCall.name}(${approval.toolCall.argumentsJson})",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = cs.primary,
                    modifier = Modifier.padding(8.dp)
                )
            }

            AnimatedVisibility(visible = editExpanded) {
                OutlinedTextField(
                    value = editedArgs,
                    onValueChange = { editedArgs = it },
                    label = { Text("Arguments JSON", fontSize = 11.sp) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5
                )
            }

            AnimatedVisibility(visible = rejectExpanded) {
                OutlinedTextField(
                    value = rejectNote,
                    onValueChange = { rejectNote = it },
                    label = { Text("Optional rejection feedback for agent", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            val modifiedArgs = editedArgs.takeIf { it.trim() != approval.toolCall.argumentsJson.trim() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onApprove(modifiedArgs, false) },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Approve & Resume", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        if (rejectExpanded) onReject(rejectNote) else onReject("")
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(0.8f)
                ) {
                    Text("Reject", color = ext.danger, fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (approval.riskLevel != ToolRiskLevel.DESTRUCTIVE && !approval.lethalTrifectaFlagged) {
                    TextButton(
                        onClick = { onApprove(modifiedArgs, true) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            "Allow '${approval.toolCall.name}' for this chat",
                            fontSize = 11.5.sp,
                            color = cs.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                TextButton(
                    onClick = { rejectExpanded = !rejectExpanded },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        if (rejectExpanded) "Hide note" else "Reject with note",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant
                    )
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
            "On-device Agent Harness with Surgical Code Tools, Termux, Browser, RAG & GGUF.",
            fontSize = 13.sp,
            color = cs.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        val starters = listOf(
            "List files in my workspace and summarize welcome.md",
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
