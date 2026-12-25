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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.*
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.*

@Composable
fun ChatScreen(
    state: MainUiState,
    vm: MainViewModel
) {
    var inputText by remember { mutableStateOf("") }
    var planExpanded by remember { mutableStateOf(true) }
    var showTraces by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.pendingApproval) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem((state.messages.size - 1).coerceAtLeast(0))
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(BgDeep)) {
        // Top header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("AI Assistant Local", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val dotColor = when {
                        state.isRunning -> AccentCyan
                        state.pendingApproval != null -> AccentAmber
                        else -> AccentEmerald
                    }
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                    Text(
                        "${state.llmConfig.providerType.label} · ${state.activeNodeLabel}",
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
            }
            // Single vs Multi-Agent Team toggle
            Surface(
                color = if (state.agentMode == AgentMode.MULTI_AGENT) AccentIndigo.copy(alpha = 0.25f) else BgCard,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .border(1.dp, if (state.agentMode == AgentMode.MULTI_AGENT) AccentIndigo else BorderSubtle, RoundedCornerShape(16.dp))
                    .clickable {
                        vm.setAgentMode(if (state.agentMode == AgentMode.SINGLE) AgentMode.MULTI_AGENT else AgentMode.SINGLE)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        if (state.agentMode == AgentMode.MULTI_AGENT) Icons.Default.Groups else Icons.Default.Person,
                        contentDescription = null,
                        tint = if (state.agentMode == AgentMode.MULTI_AGENT) AccentIndigo else TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(state.agentMode.label, fontSize = 11.sp, color = TextPrimary)
                }
            }
            IconButton(onClick = { showTraces = !showTraces }) {
                Icon(Icons.Default.Timeline, contentDescription = "Toggle Tool Trace", tint = if (showTraces) AccentCyan else TextSecondary)
            }
            IconButton(onClick = { vm.newThread() }) {
                Icon(Icons.Default.AddComment, contentDescription = "New Thread", tint = TextSecondary)
            }
        }

        // Resumable checkpoint banner (crash-proof resume!)
        val waitingCp = state.resumableThreads.firstOrNull { it.threadId != state.threadId }
        if (waitingCp != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AccentAmber.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Restore, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Checkpoint saved (${waitingCp.status.name})",
                    color = AccentAmber,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.resumeThread(waitingCp) }) {
                    Text("Resume", color = AccentAmber, fontSize = 12.sp)
                }
            }
        }

        // Main conversation stream
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            contentPadding = PaddingValues(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.messages.isEmpty()) {
                item { WelcomeEmptyState(onPromptPick = { inputText = it }) }
            }

            // Guardrail warnings
            items(state.guardrailWarnings) { warning ->
                Surface(
                    color = AccentRed.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, AccentRed.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = AccentRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(warning, color = AccentRed, fontSize = 12.sp)
                    }
                }
            }

            // Multi-agent parallel status strip
            if (state.multiAgentStatus.isNotEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Multi-Agent Team", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentIndigo)
                            state.multiAgentStatus.forEach { (role, msg) ->
                                Text("• ${role.label}: $msg", fontSize = 11.sp, color = TextSecondary)
                            }
                        }
                    }
                }
            }

            // Collapsible execution plan
            state.currentPlan?.let { plan ->
                item {
                    Surface(
                        color = BgCard,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { planExpanded = !planExpanded },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Checklist, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "Plan (rev ${plan.revision}) · ${plan.steps.count { it.status == PlanStepStatus.COMPLETED }}/${plan.steps.size}",
                                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AccentCyan,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    if (planExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp)
                                )
                            }
                            AnimatedVisibility(visible = planExpanded) {
                                Column(modifier = Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    plan.steps.forEach { step ->
                                        val color = when (step.status) {
                                            PlanStepStatus.COMPLETED -> AccentEmerald
                                            PlanStepStatus.FAILED -> AccentRed
                                            PlanStepStatus.IN_PROGRESS -> AccentCyan
                                            else -> TextSecondary
                                        }
                                        Text("  [${step.status.name.take(4)}] ${step.title}", fontSize = 11.sp, color = color)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Chat messages
            items(state.messages, key = { it.id }) { msg ->
                val isUser = msg.role == ChatRole.USER
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        color = if (isUser) Color(0xFF0E3A4A) else BgCard,
                        shape = RoundedCornerShape(
                            topStart = 14.dp, topEnd = 14.dp,
                            bottomStart = if (isUser) 14.dp else 4.dp,
                            bottomEnd = if (isUser) 4.dp else 14.dp
                        ),
                        modifier = Modifier
                            .widthIn(max = 310.dp)
                            .border(1.dp, if (isUser) AccentCyan.copy(alpha = 0.4f) else BorderSubtle, RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(11.dp)) {
                            if (msg.specialistRole != null) {
                                Text(msg.specialistRole.label, fontSize = 10.sp, color = AccentIndigo, fontWeight = FontWeight.Bold)
                            }
                            Text(msg.content, color = TextPrimary, fontSize = 14.sp, lineHeight = 20.sp)
                        }
                    }
                }
            }

            // Live tool activity cards
            if (state.toolActivity.isNotEmpty() && (showTraces || state.isRunning)) {
                items(state.toolActivity, key = { it.id }) { item ->
                    Surface(
                        color = BgSurface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(item.toolName, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = AccentCyan, fontWeight = FontWeight.Bold)
                                Text(item.status, fontSize = 10.sp, color = if (item.status.startsWith("ERR")) AccentRed else AccentEmerald)
                            }
                            if (item.preview.isNotBlank()) {
                                Text(item.preview, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = TextSecondary, maxLines = 3)
                            }
                        }
                    }
                }
            }

            // Inline Human-in-the-Loop Approval Card!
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
                                ApprovalDecision(approval.approvalId, approved = false, rejectionReason = "User declined in chatbox", actorId = state.policy.ownerActorId)
                            )
                        }
                    )
                }
            }
        }

        // Chatbox Permission Control Strip + Composer!
        Surface(
            color = BgSurface,
            modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // Row 1: Permission Mode pill switch (Sandboxed / Balanced / Unrestricted)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PermissionMode.entries.forEach { mode ->
                        val selected = state.policy.mode == mode
                        val accent = when (mode) {
                            PermissionMode.SANDBOXED -> AccentEmerald
                            PermissionMode.BALANCED -> AccentAmber
                            PermissionMode.UNRESTRICTED -> AccentRed
                        }
                        Surface(
                            color = if (selected) accent.copy(alpha = 0.22f) else BgCard,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .border(1.dp, if (selected) accent else BorderSubtle, RoundedCornerShape(14.dp))
                                .clickable { vm.setPermissionMode(mode) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    when (mode) {
                                        PermissionMode.SANDBOXED -> Icons.Default.Shield
                                        PermissionMode.BALANCED -> Icons.Default.Tune
                                        PermissionMode.UNRESTRICTED -> Icons.Default.Bolt
                                    },
                                    contentDescription = null,
                                    tint = if (selected) accent else TextMuted,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    mode.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) accent else TextSecondary
                                )
                            }
                        }
                    }

                    // Divider
                    Box(modifier = Modifier.width(1.dp).height(18.dp).background(BorderSubtle))

                    // Row 1 cont: Per-tool category toggle chips
                    listOf(ToolCategory.FILES, ToolCategory.TERMINAL, ToolCategory.BROWSER, ToolCategory.GITHUB, ToolCategory.MCP).forEach { cat ->
                        val enabled = state.policy.toggles.isEnabled(cat)
                        Surface(
                            color = if (enabled) AccentCyan.copy(alpha = 0.16f) else BgDeep,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .border(1.dp, if (enabled) AccentCyan.copy(alpha = 0.7f) else BorderSubtle, RoundedCornerShape(12.dp))
                                .clickable { vm.toggleToolCategory(cat) }
                        ) {
                            Text(
                                cat.label,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontSize = 11.sp,
                                color = if (enabled) AccentCyan else TextMuted
                            )
                        }
                    }
                }

                // Row 2: Text field + Send/Stop
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Ask agent (${state.policy.mode.label})...", fontSize = 13.sp, color = TextMuted) },
                        maxLines = 4,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentCyan,
                            unfocusedBorderColor = BorderSubtle,
                            focusedContainerColor = BgCard,
                            unfocusedContainerColor = BgCard,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    if (state.isRunning) {
                        FilledIconButton(
                            onClick = { vm.stopRun() },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentRed)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White)
                        }
                    } else {
                        FilledIconButton(
                            onClick = {
                                if (inputText.isNotBlank()) {
                                    vm.sendMessage(inputText)
                                    inputText = ""
                                }
                            },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentCyan)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color(0xFF04131A))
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
    Surface(
        color = AccentAmber.copy(alpha = 0.12f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().border(1.5.dp, AccentAmber, RoundedCornerShape(14.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = AccentAmber)
                Text("Approval Required (${approval.category.label})", fontWeight = FontWeight.Bold, color = AccentAmber, fontSize = 13.sp)
            }
            if (approval.lethalTrifectaFlagged) {
                Text("⚠ Lethal Trifecta composition risk detected!", color = AccentRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(approval.reason, color = TextPrimary, fontSize = 12.sp)
            Surface(color = BgDeep, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${approval.toolCall.name}(${approval.toolCall.argumentsJson})",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = AccentCyan,
                    modifier = Modifier.padding(8.dp)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Approve & Resume", color = Color(0xFF042016), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Reject", color = AccentRed, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun WelcomeEmptyState(onPromptPick: (String) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(Icons.Default.SmartToy, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(44.dp))
        Text("Desktop-Class Local Agent", style = MaterialTheme.typography.titleLarge)
        Text(
            "100% on-device with Built-in Terminal, Browser, SAF/All Files, Hybrid RAG, Local MCP & GGUF Model Library.",
            color = TextSecondary, fontSize = 12.sp
        )
        Spacer(Modifier.height(4.dp))
        val starters = listOf(
            "List files in my workspace",
            "Run terminal calc 42 * 16 + 7",
            "Search docs in RAG knowledge base",
            "Create a note to remember to test Gemma 3 1B",
            "Open https://example.com in browser"
        )
        starters.forEach { sample ->
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    .clickable { onPromptPick(sample) }
            ) {
                Text(sample, modifier = Modifier.padding(12.dp), fontSize = 13.sp, color = AccentCyan)
            }
        }
    }
}
