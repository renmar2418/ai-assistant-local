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
import androidx.compose.foundation.text.selection.SelectionContainer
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
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.components.*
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
    var showSlashPaletteManual by remember { mutableStateOf(false) }
    var activeOverlayTool by remember { mutableStateOf<InChatOverlayTool?>(null) }

    var expandedUserMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var rewindDialogEditPrefill by remember { mutableStateOf(false) }

    val openOverlay: (InChatOverlayTool, String?) -> Unit = { tool, url ->
        if (tool == InChatOverlayTool.BROWSER && !url.isNullOrBlank()) {
            vm.openBrowserUrl(url)
        }
        activeOverlayTool = tool
    }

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

    val timeline = remember(state.messages) { TurnTimelineGrouper.group(state.messages) }
    val listState = rememberLazyListState()

    // Live `/` Slash Command Autocomplete detection (Jakob's Law!)
    val slashFilterQuery = remember(inputText, showSlashPaletteManual) {
        val t = inputText.trimStart()
        when {
            t.startsWith("/") && !t.contains(' ') -> t.removePrefix("/")
            inputText.endsWith(" /") -> ""
            showSlashPaletteManual -> ""
            else -> null
        }
    }
    val matchingSkills = remember(slashFilterQuery, state.availableSkills) {
        if (slashFilterQuery == null) emptyList()
        else {
            val q = slashFilterQuery.lowercase()
            if (q.isEmpty()) state.availableSkills
            else state.availableSkills.filter {
                it.command.contains(q) || it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
            }
        }
    }

    LaunchedEffect(
        timeline.size,
        state.streamingText.length,
        state.streamingThinking.length,
        state.draftingToolName,
        state.pendingApproval,
        state.pendingQuestion
    ) {
        val total = timeline.size + (if (state.isRunning) 1 else 0) + (if (state.pendingApproval != null) 1 else 0)
        if (total > 0) {
            listState.scrollToItem((total - 1).coerceAtLeast(0))
        }
    }

    val activeModelShort = remember(state.llmConfig, state.loadedGgufPath) {
        when (state.llmConfig.providerType) {
            ModelProviderType.LOCAL_GGUF -> state.llmConfig.modelName.take(18).ifBlank { "GGUF" }
            ModelProviderType.OPENAI_COMPATIBLE -> {
                val raw = state.llmConfig.modelName.trim()
                val tail = raw.substringAfterLast('/')
                val friendly = if (tail.equals("free", ignoreCase = true) || tail.equals("auto", ignoreCase = true)) {
                    raw
                } else tail
                friendly.take(19).ifBlank { "Cloud API" }
            }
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

        // Full-height chronological turn timeline (Law of Proximity: 18dp between turns, 6dp inside turns)
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (timeline.isEmpty() && !state.isRunning) {
                item {
                    AntigravityEmptyState(
                        onPromptPick = { inputText = it },
                        onOpenToolOverlay = { openOverlay(it, null) }
                    )
                }
            }

            // Guardrail warnings (now strictly real injections — zero delimiter_breakout false positives!)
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

            // Pinned active Plan Checklist card
            state.currentPlan?.let { plan ->
                item {
                    PlanChecklistCard(
                        plan = plan,
                        expanded = planExpanded,
                        onToggle = { planExpanded = !planExpanded }
                    )
                }
            }

            // Miller's Law Grouped Timeline (User Bubbles + Compact Activity Groups + Highlightable Markdown Replies)
            items(timeline, key = { it.key }) { entry ->
                when (entry) {
                    is TimelineEntry.UserBubble -> {
                        val msg = entry.message
                        val actionsOpen = expandedUserMsgId == msg.id
                        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (!state.isRunning) {
                                    IconButton(
                                        onClick = { expandedUserMsgId = if (actionsOpen) null else msg.id },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MoreHoriz,
                                            contentDescription = "Message options",
                                            tint = cs.onSurfaceVariant.copy(alpha = 0.65f),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Surface(
                                    color = ext.userBubbleBg,
                                    shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp),
                                    modifier = Modifier.widthIn(max = 300.dp)
                                ) {
                                    SelectionContainer {
                                        Text(
                                            msg.content,
                                            color = cs.onSurface,
                                            fontSize = 14.5.sp,
                                            lineHeight = 21.sp,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                        )
                                    }
                                }
                            }
                            AnimatedVisibility(visible = actionsOpen && !state.isRunning) {
                                Row(
                                    modifier = Modifier.padding(top = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Copy",
                                        fontSize = 11.5.sp,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.clickable {
                                            copyToClipboard(msg.content)
                                            expandedUserMsgId = null
                                        }
                                    )
                                    Text(
                                        "Edit & Re-run",
                                        fontSize = 11.5.sp,
                                        color = cs.primary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable {
                                            expandedUserMsgId = null
                                            requestRewind(msg.id, true)
                                        }
                                    )
                                    Text(
                                        "Rewind",
                                        fontSize = 11.5.sp,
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

                    is TimelineEntry.ActivityGroup -> {
                        TurnActivityGroupCard(
                            group = entry,
                            onCopy = copyToClipboard,
                            onOpenOverlay = openOverlay
                        )
                    }

                    is TimelineEntry.AssistantReply -> {
                        val msg = entry.message
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                    sources = entry.sources,
                                    onCopy = copyToClipboard,
                                    onOpenUrl = { url -> openOverlay(InChatOverlayTool.BROWSER, url) },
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
                }
            }

            // Live streaming turn: Live Thought + Active Skill/Tool Pill + Live Markdown Prose
            if (state.isRunning) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.streamingThinking.isNotBlank()) {
                            ThoughtAccordionCard(
                                thinking = state.streamingThinking,
                                durationMs = 0L,
                                perfSummary = state.activeSkillBadge.orEmpty(),
                                live = true
                            )
                        }
                        state.draftingToolName?.let { toolName ->
                            val liveOverlay = overlayForToolName(toolName)
                            Surface(
                                color = cs.primaryContainer.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, cs.primary.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                                    .clickable(enabled = liveOverlay != null) {
                                        liveOverlay?.let { openOverlay(it, null) }
                                    }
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
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (liveOverlay != null) {
                                        Text(
                                            "Open ${liveOverlay.label.substringBefore(' ')}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.primary
                                        )
                                    }
                                }
                            }
                        }
                        if (state.streamingText.isNotEmpty() || (state.streamingThinking.isBlank() && state.draftingToolName == null)) {
                            EditorialAssistantMessage(
                                content = if (state.streamingText.isEmpty()) "Thinking..." else state.streamingText + "▍",
                                label = activeModelShort,
                                isStreaming = true,
                                onCopy = {},
                                onOpenUrl = { url -> openOverlay(InChatOverlayTool.BROWSER, url) }
                            )
                        }
                    }
                }
            }

            // Stacked Full-Width Interactive Ask-User Card (Fitts's & Hick's Law — zero horizontal clipping!)
            state.pendingQuestion?.let { q ->
                item {
                    PendingQuestionCard(
                        question = q,
                        onPickOption = { chosen -> vm.sendMessage(chosen) }
                    )
                }
            }

            // Smart Human-in-the-Loop Approval Card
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

        // `/` Slash Command Autocomplete Palette above Composer (Jakob's Law + Fitts's Law)
        AnimatedVisibility(visible = matchingSkills.isNotEmpty()) {
            SlashCommandPalette(
                skills = matchingSkills,
                onPickSkill = { skill ->
                    showSlashPaletteManual = false
                    if (skill.command == "compact") {
                        inputText = ""
                        vm.compactCurrentThread()
                    } else {
                        val trimmed = inputText.trim()
                        inputText = when {
                            trimmed.startsWith("/") && !trimmed.contains(' ') -> "/${skill.command} "
                            inputText.endsWith(" /") -> inputText.dropLast(1) + "${skill.command} "
                            trimmed.isEmpty() -> "/${skill.command} "
                            else -> "$trimmed /${skill.command} "
                        }
                    }
                },
                onDismiss = { showSlashPaletteManual = false }
            )
        }

        // Antigravity Floating Composer Card (Fitts's Law thumb-zone targets >= 40-44dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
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
                        onValueChange = {
                            inputText = it
                            if (!it.contains('/')) showSlashPaletteManual = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                "Ask anything or type /grill-me...",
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
                        // [+] Tools, Live Overlays & Attach trigger (40dp target)
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(40.dp)
                                .clickable { showPlusSheet = true }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "Tools and attachments",
                                    tint = cs.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // [/] Built-in Skills Palette trigger (40dp target)
                        Surface(
                            color = if (showSlashPaletteManual) cs.primaryContainer else cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(40.dp)
                                .clickable { showSlashPaletteManual = !showSlashPaletteManual }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    "/",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = if (showSlashPaletteManual) cs.primary else cs.onSurface
                                )
                            }
                        }

                        // [Mode ▾] Permission mode pill
                        Surface(
                            color = modeAccent.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .height(36.dp)
                                .border(0.75.dp, modeAccent.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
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
                                    fontSize = 11.5.sp,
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
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .height(36.dp)
                                .border(0.75.dp, ext.hairline, RoundedCornerShape(18.dp))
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
                                    fontSize = 11.5.sp,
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
                                modifier = Modifier.size(42.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.danger)
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(19.dp))
                            }
                        } else {
                            val canSend = inputText.isNotBlank()
                            FilledIconButton(
                                onClick = {
                                    if (canSend) {
                                        showSlashPaletteManual = false
                                        vm.sendMessage(inputText)
                                        inputText = ""
                                    }
                                },
                                modifier = Modifier.size(42.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = if (canSend) cs.onBackground else cs.surfaceVariant,
                                    contentColor = if (canSend) cs.background else cs.onSurfaceVariant
                                )
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Send", modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // In-Chat Live Tool Overlay Sheet (Browser WebView | Built-in CLI | Workspace Files & RAG)
    activeOverlayTool?.let { tool ->
        InChatToolOverlaySheet(
            tool = tool,
            state = state,
            vm = vm,
            onDismiss = { activeOverlayTool = null },
            onSendToChat = { prompt -> vm.sendMessage(prompt) }
        )
    }

    // [+] Tools, Live Overlays, Execution Style & Attach Sheet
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

                // Pure Chat-First Live Workspace Overlays (replaces separate sidebar tabs!)
                Text("Open Live Tool Overlay", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            showPlusSheet = false
                            openOverlay(InChatOverlayTool.BROWSER, null)
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Browser", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            showPlusSheet = false
                            openOverlay(InChatOverlayTool.TERMINAL, null)
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("CLI", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            showPlusSheet = false
                            openOverlay(InChatOverlayTool.FILES, null)
                        },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Files", fontSize = 12.sp)
                    }
                }

                HorizontalDivider(color = ext.hairline)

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
                                Text(
                                    if (isActive) "Active" else "Use",
                                    fontSize = 11.sp,
                                    color = if (isActive) ext.success else cs.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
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
                }
            }
        }
    }

    // Full Harness Rewind + File Rollback Dialog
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

private fun overlayForToolName(toolName: String): InChatOverlayTool? = when {
    toolName.startsWith("terminal") || toolName.startsWith("termux") -> InChatOverlayTool.TERMINAL
    toolName.startsWith("browser") || toolName.startsWith("web_") -> InChatOverlayTool.BROWSER
    toolName.startsWith("file_") || toolName.startsWith("rag_") -> InChatOverlayTool.FILES
    else -> null
}

/**
 * Miller's Law Grouped Activity Card: collapses N intermediate Thought + Tool steps into ONE sleek card
 * with quick 1-tap live overlay badges and surfaced diffs/plans.
 */
@Composable
private fun TurnActivityGroupCard(
    group: TimelineEntry.ActivityGroup,
    onCopy: (String) -> Unit,
    onOpenOverlay: (InChatOverlayTool, String?) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var expanded by remember(group.key) { mutableStateOf(group.unresolvedError) }
    val uniqueTools = remember(group.steps) {
        group.steps.filter { it.role == ChatRole.TOOL }.mapNotNull { it.toolName }.distinct()
    }
    val overlayShortcuts = remember(uniqueTools) {
        uniqueTools.mapNotNull { overlayForToolName(it) }.distinct()
    }
    val recoveredSuffix = if (group.recoveredErrorCount > 0 && !group.unresolvedError) {
        " (${group.recoveredErrorCount} recovered)"
    } else ""
    val stepLabel = if (group.toolCount > 0) {
        "${group.toolCount} tool step${if (group.toolCount == 1) "" else "s"}$recoveredSuffix"
    } else {
        "${group.steps.size} thought${if (group.steps.size == 1) "" else "s"}"
    }
    val durLabel = if (group.totalDurationMs > 0L) " · ${"%.1f".format(group.totalDurationMs / 1000.0)}s" else ""
    val perfLabel = if (group.lastPerfSummary.isNotBlank()) " · ${group.lastPerfSummary}" else ""

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = if (group.unresolvedError) ext.danger.copy(alpha = 0.08f) else cs.surfaceVariant.copy(alpha = 0.44f),
            shape = RoundedCornerShape(13.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    0.75.dp,
                    if (group.unresolvedError) ext.danger.copy(alpha = 0.45f) else ext.hairline,
                    RoundedCornerShape(13.dp)
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        if (group.unresolvedError) Icons.Default.ErrorOutline else Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (group.unresolvedError) ext.danger else cs.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        "Activity · $stepLabel$durLabel$perfLabel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    overlayShortcuts.take(2).forEach { ov ->
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .border(0.6.dp, ext.hairline, RoundedCornerShape(8.dp))
                                .clickable { onOpenOverlay(ov, null) }
                        ) {
                            Text(
                                ov.label.substringBefore(' '),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }

                // Compact tool name summary line when collapsed
                if (!expanded && uniqueTools.isNotEmpty()) {
                    Text(
                        uniqueTools.joinToString(" → "),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                AnimatedVisibility(visible = expanded) {
                    Column(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        group.steps.forEach { step ->
                            if (step.role == ChatRole.TOOL) {
                                InlineToolStepRow(step = step, onOpenOverlay = onOpenOverlay)
                            } else if (step.thinking.isNotBlank()) {
                                Surface(
                                    color = cs.surface.copy(alpha = 0.65f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    SelectionContainer {
                                        Text(
                                            step.thinking,
                                            fontSize = 11.5.sp,
                                            lineHeight = 16.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Surface unified diffs & plans right outside the collapsed group (Law of Proximity)
        group.diffs.forEach { (toolName, diff) ->
            UnifiedDiffCard(diffText = diff, title = "Diff · $toolName", onCopy = onCopy)
        }
        group.latestPlan?.let { plan ->
            PlanChecklistCard(plan = plan, expanded = true, onToggle = {})
        }
    }
}

@Composable
private fun InlineToolStepRow(
    step: ChatMessage,
    onOpenOverlay: (InChatOverlayTool, String?) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val toolName = step.toolName ?: "tool"
    val overlay = overlayForToolName(toolName)
    var showOut by remember(step.id) { mutableStateOf(!step.toolSuccess) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showOut = !showOut },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                toolName,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (step.toolSuccess) cs.primary else ext.danger,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (step.toolSuccess) "OK ${step.durationMs}ms" else "ERR",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (step.toolSuccess) ext.success else ext.danger
            )
            if (overlay != null) {
                Text(
                    "Open",
                    fontSize = 10.sp,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onOpenOverlay(overlay, null) }
                )
            }
        }
        AnimatedVisibility(visible = showOut && step.content.isNotBlank()) {
            Surface(color = ext.codeBg, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        step.content.take(1600),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SlashCommandPalette(
    skills: List<HarnessSkill>,
    onPickSkill: (HarnessSkill) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .border(1.dp, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Skills & Slash Commands", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = cs.primary, modifier = Modifier.weight(1f))
                Text("Close", fontSize = 11.sp, color = cs.onSurfaceVariant, modifier = Modifier.clickable { onDismiss() })
            }
            skills.take(6).forEach { skill ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPickSkill(skill) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "/${skill.command}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = cs.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(skill.title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                        Text(skill.description, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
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
                SelectionContainer {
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

/**
 * Full-width vertically stacked Ask-User option cards (Fitts's Law & Hick's Law):
 * Zero horizontal clipping, large >= 46dp touch targets, and a green Recommended pill.
 */
@Composable
private fun PendingQuestionCard(
    question: PendingUserQuestion,
    onPickOption: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.primaryContainer.copy(alpha = 0.28f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, cs.primary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, tint = cs.primary, modifier = Modifier.size(17.dp))
                Text("Clarification Needed", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
            }
            SelectionContainer {
                Text(question.question, fontSize = 14.sp, lineHeight = 20.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
            }
            if (question.options.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    question.options.forEachIndexed { idx, opt ->
                        val isRecommended = opt.startsWith("(Recommended)", ignoreCase = true)
                        val displayLabel = opt.removePrefix("(Recommended)").removePrefix("(recommended)").trim()
                        Surface(
                            color = if (isRecommended) cs.surface else cs.surface.copy(alpha = 0.78f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp)
                                .border(
                                    if (isRecommended) 1.dp else 0.75.dp,
                                    if (isRecommended) cs.primary else ext.hairline,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable { onPickOption(opt) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (isRecommended) cs.primary else cs.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${idx + 1}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isRecommended) cs.onPrimary else cs.onSurfaceVariant
                                    )
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (isRecommended) {
                                        Text("Recommended", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = ext.success)
                                    }
                                    Text(displayLabel, fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurface)
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }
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
    sources: List<SourceCitation> = emptyList(),
    onCopy: (String) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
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
            onOpenUrl = onOpenUrl,
            textColor = if (isStreaming && content == "Thinking...") cs.onSurfaceVariant else cs.onBackground
        )

        if (!isStreaming && sources.isNotEmpty() && onOpenUrl != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Sources:", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                sources.forEach { src ->
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .border(0.6.dp, ext.hairline, RoundedCornerShape(10.dp))
                            .clickable { onOpenUrl(src.url) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = cs.primary, modifier = Modifier.size(11.dp))
                            Text(src.domain, fontSize = 10.5.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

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
                SelectionContainer {
                    Text(
                        "${approval.toolCall.name}(${approval.toolCall.argumentsJson})",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = cs.primary,
                        modifier = Modifier.padding(8.dp)
                    )
                }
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
private fun AntigravityEmptyState(
    onPromptPick: (String) -> Unit,
    onOpenToolOverlay: (InChatOverlayTool) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 42.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(ext.sparkleStart, ext.sparkleEnd))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Text(
            "What can I help you build?",
            style = MaterialTheme.typography.titleLarge,
            fontSize = 22.sp,
            color = cs.onBackground
        )
        Text(
            "Unified Agent Harness · Live Web Search, CLI, Files & /grill-me Skills right inside Chat.",
            fontSize = 12.5.sp,
            color = cs.onSurfaceVariant
        )

        // Compact 3-pill live tool dock (Hick's Law: only 3 primary workspace tools)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(
                onClick = { onOpenToolOverlay(InChatOverlayTool.BROWSER) },
                label = { Text("Browser", fontSize = 11.5.sp) },
                leadingIcon = { Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(15.dp)) }
            )
            AssistChip(
                onClick = { onOpenToolOverlay(InChatOverlayTool.TERMINAL) },
                label = { Text("CLI", fontSize = 11.5.sp) },
                leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(15.dp)) }
            )
            AssistChip(
                onClick = { onOpenToolOverlay(InChatOverlayTool.FILES) },
                label = { Text("Files", fontSize = 11.5.sp) },
                leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(15.dp)) }
            )
        }

        Spacer(Modifier.height(4.dp))
        val starters = listOf(
            "/grill-me help me plan my next project",
            "/research compare Tsunami V2 fixie fork specs",
            "/customize show which files customize my agent",
            "List workspace files and summarize welcome.md"
        )
        starters.forEach { sample ->
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
                    .border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))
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
