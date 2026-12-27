package com.localagent.app.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.AgentMode
import com.localagent.app.core.model.ExecutionStyle
import com.localagent.app.core.model.FileRollbackSnapshot
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.components.InChatOverlayTool
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.theme.LocalAgentColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SlashCommandPalette(
    skills: List<HarnessSkill>,
    onPickSkill: (HarnessSkill) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .border(StudioBorders.subtle, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(StudioRadii.card))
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

/**
 * Thumb-Zone Command Dock Sheet (`+`):
 * Live workspace overlays, Models & Lab quick navigation, Attach File, Execution Style, Team mode, and Tool Toggles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsAndContextSheet(
    state: MainUiState,
    vm: MainViewModel,
    onAttachFile: () -> Unit,
    onAttachPhoto: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onOpenOverlay: (InChatOverlayTool) -> Unit,
    onNavigateTab: (AppTab) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Tools & Context",
                subtitle = "Live Studio overlays, response style & permissions",
                icon = Icons.Default.Tune,
                onDismiss = onDismiss
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onAttachPhoto()
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Photo", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onTakePhoto()
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Camera", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onAttachFile()
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("File", fontSize = 12.sp)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onNavigateTab(AppTab.MODELS)
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Models", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onNavigateTab(AppTab.LAB)
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Lab", fontSize = 12.sp)
                    }
                }

                Text("Open Live Tool Overlay", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onOpenOverlay(InChatOverlayTool.BROWSER)
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Browser", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onOpenOverlay(InChatOverlayTool.TERMINAL)
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("CLI", fontSize = 12.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            onDismiss()
                            onOpenOverlay(InChatOverlayTool.FILES)
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Files", fontSize = 12.sp)
                    }
                }

                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                StudioSectionHeader("Response Mode")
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
                Text(state.policy.executionStyle.description, fontSize = 11.5.sp, color = cs.onSurfaceVariant)

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleSmartContext() }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Smart Auto Context", fontSize = 13.5.sp, color = cs.onSurface)
                        Text("Semantic tool routing & top-3 relevant RAG docs", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.smartContextEnabled, onCheckedChange = { vm.toggleSmartContext() })
                }
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.togglePromptCache() }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("KV Prompt Cache", fontSize = 13.5.sp, color = cs.onSurface)
                        Text("Reuse pinned system & prompt prefix across turns", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = state.policy.promptCacheEnabled, onCheckedChange = { vm.togglePromptCache() })
                }

                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AgentMode.entries.forEach { m ->
                        val selected = state.agentMode == m
                        FilterChip(
                            selected = selected,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.setAgentMode(m)
                            },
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

                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                StudioSectionHeader("Enabled Tool Categories")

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
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionModeSheet(
    currentMode: PermissionMode,
    onSelectMode: (PermissionMode) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Permission Mode",
                subtitle = "Control least-privilege approval boundaries",
                icon = Icons.Default.Shield,
                onDismiss = onDismiss
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PermissionMode.entries.forEach { mode ->
                    val selected = currentMode == mode
                    val accent = when (mode) {
                        PermissionMode.SANDBOXED -> ext.success
                        PermissionMode.BALANCED -> ext.warning
                        PermissionMode.UNRESTRICTED -> ext.danger
                    }
                    Surface(
                        color = if (selected) accent.copy(alpha = 0.12f) else cs.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(StudioBorders.subtle, if (selected) accent else ext.hairline, RoundedCornerShape(StudioRadii.md))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectMode(mode)
                                onDismiss()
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
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
fun RewindRollbackDialog(
    modifiedFiles: List<String>,
    onRewindWithFiles: () -> Unit,
    onRewindChatOnly: () -> Unit,
    onInspectSnapshots: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rewind Conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "This turn modified ${modifiedFiles.size} workspace file(s):",
                    fontSize = 13.sp,
                    color = cs.onSurface
                )
                modifiedFiles.take(6).forEach { p ->
                    Text("• $p", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = cs.primary)
                }
                Text(
                    "Restore those files to their pre-edit state, or rewind chat messages only?",
                    fontSize = 12.sp,
                    color = cs.onSurfaceVariant
                )
                if (onInspectSnapshots != null) {
                    TextButton(
                        onClick = onInspectSnapshots,
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Inspect File Snapshots Individually", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onRewindWithFiles) { Text("Rewind & Restore Files", fontSize = 12.sp) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onRewindChatOnly) { Text("Chat Only", fontSize = 12.sp) }
                TextButton(onClick = onDismiss) { Text("Cancel", fontSize = 12.sp) }
            }
        }
    )
}

/**
 * Wave 1 Add-On Pack 3: Granular File Rollback Inspector Sheet.
 * Lists pre-edit snapshots for the active thread with >512 KB warning badges,
 * expandable unified diff preview, and 1-tap single-file restore without rewinding chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSnapshotsSheet(
    snapshots: List<FileRollbackSnapshot>,
    isRunning: Boolean,
    onLoadDiffPreview: (String) -> String,
    onRestoreSnapshot: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val timeFmt = remember { SimpleDateFormat("MMM d · HH:mm:ss", Locale.US) }
    var expandedSnapshotId by remember { mutableStateOf<String?>(null) }
    var diffCache by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    LaunchedEffect(Unit) {
        onRefresh()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "File Snapshots",
                subtitle = "${snapshots.size} pre-edit rollback point(s) in this chat",
                icon = Icons.Default.History,
                onDismiss = onDismiss
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (snapshots.isEmpty()) {
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(28.dp))
                            Text("No file snapshots in this chat yet", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "When the agent edits, creates, or deletes workspace files, pre-edit snapshots appear here for 1-tap single-file restore.",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    snapshots.forEach { snap ->
                        val skipped = !snap.skippedReason.isNullOrBlank()
                        val expanded = expandedSnapshotId == snap.id
                        val diffText = diffCache[snap.id]
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    StudioBorders.hairline,
                                    if (skipped) ext.warning.copy(alpha = 0.45f) else ext.hairline,
                                    RoundedCornerShape(StudioRadii.md)
                                )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            snap.path,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            buildString {
                                                append(timeFmt.format(Date(snap.timestampMs)))
                                                append(" · ")
                                                append(if (snap.existedBefore) "Pre-edit backup" else "Created in turn")
                                                if (snap.turnUserMessageId.isNotBlank()) {
                                                    append(" · turn ${snap.turnUserMessageId.take(8)}")
                                                }
                                            },
                                            fontSize = 10.5.sp,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                    if (skipped) {
                                        StudioBadge(
                                            label = ">512 KB skipped",
                                            color = ext.warning,
                                            leadingDot = true
                                        )
                                    }
                                }

                                if (skipped) {
                                    Text(
                                        snap.skippedReason.orEmpty(),
                                        fontSize = 11.sp,
                                        color = ext.warning
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            if (expanded) {
                                                expandedSnapshotId = null
                                            } else {
                                                expandedSnapshotId = snap.id
                                                diffCache = diffCache + (snap.id to onLoadDiffPreview(snap.id))
                                            }
                                        },
                                        shape = RoundedCornerShape(StudioRadii.sm),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            if (expanded) Icons.Default.ExpandLess else Icons.Default.Difference,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(if (expanded) "Hide Diff" else "Preview Diff", fontSize = 11.5.sp)
                                    }
                                    Button(
                                        onClick = {
                                            onRestoreSnapshot(snap.id)
                                            diffCache = diffCache - snap.id
                                        },
                                        enabled = !skipped && !isRunning,
                                        shape = RoundedCornerShape(StudioRadii.sm),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("Restore File", fontSize = 11.5.sp)
                                    }
                                }

                                AnimatedVisibility(visible = expanded && diffText != null) {
                                    Surface(
                                        color = cs.background,
                                        shape = RoundedCornerShape(StudioRadii.sm),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .horizontalScroll(rememberScrollState())
                                                .padding(8.dp)
                                        ) {
                                            (diffText ?: "").lines().take(120).forEach { line ->
                                                val lineColor = when {
                                                    line.startsWith("+") && !line.startsWith("+++") -> ext.success
                                                    line.startsWith("-") && !line.startsWith("---") -> ext.danger
                                                    line.startsWith("@@") -> cs.primary
                                                    else -> cs.onSurfaceVariant
                                                }
                                                Text(
                                                    text = line,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.5.sp,
                                                    lineHeight = 15.sp,
                                                    color = lineColor
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
