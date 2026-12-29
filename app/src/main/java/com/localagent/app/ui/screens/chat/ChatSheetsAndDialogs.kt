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
 * Antigravity-inspired Plus (`+`) Menu:
 * Applies Hick's Law & Progressive Disclosure — essential actions first in a clean scannable list,
 * with advanced composer options tucked cleanly under "More options".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsAndContextSheet(
    state: MainUiState,
    vm: MainViewModel,
    onAttachFile: () -> Unit,
    onAttachPhoto: () -> Unit = {},
    onTakePhoto: () -> Unit = {},
    onSelectFolder: () -> Unit = {},
    onOpenMentions: () -> Unit = {},
    onOpenSkills: () -> Unit = {},
    onOpenLiveVoice: () -> Unit = {},
    onOpenLocalhostPreview: () -> Unit = {},
    onOpenOverlay: (InChatOverlayTool) -> Unit,
    onNavigateTab: (AppTab) -> Unit,
    onOpenPermissionsSettings: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    var showMoreOptions by remember { mutableStateOf(false) }
    var showProjectPickerDialog by remember { mutableStateOf(false) }
    var quickProjectName by remember { mutableStateOf("") }

    if (showProjectPickerDialog) {
        AlertDialog(
            onDismissRequest = { showProjectPickerDialog = false },
            title = { Text("Create or Open Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = quickProjectName,
                        onValueChange = { quickProjectName = it },
                        label = { Text("New project name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (state.projects.isNotEmpty()) {
                        Text("Existing Projects", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                        state.projects.take(6).forEach { proj ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (state.activeProjectId == proj.id) cs.surfaceVariant else cs.surface,
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        showProjectPickerDialog = false
                                        onDismiss()
                                        vm.assignThreadToProject(state.threadId, proj.id)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                                Text(proj.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = quickProjectName.trim().isNotEmpty(),
                    onClick = {
                        val name = quickProjectName.trim()
                        showProjectPickerDialog = false
                        onDismiss()
                        vm.createWorkspaceProject(name, startChatInProject = true)
                    }
                ) {
                    Text("Create Project")
                }
            },
            dismissButton = {
                TextButton(onClick = { showProjectPickerDialog = false }) {
                    Text("Cancel")
                }
            }
        )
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
                title = "Add to Chat",
                subtitle = "Attach context, open tools, or run actions",
                icon = Icons.Default.AddCircleOutline,
                onDismiss = onDismiss
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Primary essential actions (clean, low cognitive load)
                PlusMenuActionRow(
                    icon = Icons.Default.AttachFile,
                    label = "Attach File",
                    subtitle = "Add a document to the workspace",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onAttachFile()
                    }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss()
                            onAttachPhoto()
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Photo", fontSize = 12.5.sp)
                    }
                    FilledTonalButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss()
                            onTakePhoto()
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Camera", fontSize = 12.5.sp)
                    }
                }
                PlusMenuActionRow(
                    icon = Icons.Default.CreateNewFolder,
                    label = "Select Folder",
                    subtitle = "Grant access to a folder on your device",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onSelectFolder()
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.FolderSpecial,
                    label = "Create or Open Project",
                    subtitle = state.activeProjectId?.let { pid ->
                        state.projects.firstOrNull { it.id == pid }?.let { "Active: ${it.name}" }
                    } ?: "Create a workspace project folder or switch project",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        quickProjectName = ""
                        showProjectPickerDialog = true
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.AlternateEmail,
                    label = "@Mention",
                    subtitle = "Reference files, models, or knowledge docs",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenMentions()
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.AutoAwesome,
                    label = "Actions & Skills (/)",
                    subtitle = "Run /plan, /grill-me, /research, or /review",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenSkills()
                    }
                )

                HorizontalDivider(
                    color = ext.hairline,
                    thickness = StudioBorders.hairline,
                    modifier = Modifier.padding(vertical = 6.dp)
                )

                // Built-in Workspace Overlays
                PlusMenuActionRow(
                    icon = Icons.Default.DashboardCustomize,
                    label = "Auxiliary Review Pane",
                    subtitle = "Artifacts (${state.threadArtifacts.size}), Files Changed, Subagent Worktrees & Schedules",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenOverlay(InChatOverlayTool.AUXILIARY)
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.GraphicEq,
                    label = "Live Voice Mode",
                    subtitle = "Full-duplex conversation with hardware echo cancellation",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenLiveVoice()
                    }
                )
                if (state.studioPrefs.layoutMode == com.localagent.app.core.model.InterfaceLayoutMode.SOFTWARE_ENGINEERING) {
                    PlusMenuActionRow(
                        icon = Icons.Default.Preview,
                        label = "Localhost Live Preview",
                        subtitle = "Preview local dev servers (127.0.0.1) with viewport & console",
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss()
                            onOpenLocalhostPreview()
                        }
                    )
                }
                PlusMenuActionRow(
                    icon = Icons.Default.Public,
                    label = "Browser",
                    subtitle = "Open the live in-chat web browser",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenOverlay(InChatOverlayTool.BROWSER)
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.Folder,
                    label = "Workspace Files & Knowledge",
                    subtitle = "Browse files and indexed RAG documents",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenOverlay(InChatOverlayTool.FILES)
                    }
                )
                PlusMenuActionRow(
                    icon = Icons.Default.Terminal,
                    label = "Terminal",
                    subtitle = "Open the on-device workspace terminal",
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDismiss()
                        onOpenOverlay(InChatOverlayTool.TERMINAL)
                    }
                )

                HorizontalDivider(
                    color = ext.hairline,
                    thickness = StudioBorders.hairline,
                    modifier = Modifier.padding(vertical = 6.dp)
                )

                // Progressive Disclosure: Advanced Composer Controls
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showMoreOptions = !showMoreOptions }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("More options", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                        Text(
                            "${state.policy.executionStyle.label} style · ${if (state.agentMode == AgentMode.SINGLE) "Single agent" else "Multi-agent team"}",
                            fontSize = 11.5.sp,
                            color = cs.onSurfaceVariant
                        )
                    }
                    Icon(
                        if (showMoreOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant
                    )
                }

                AnimatedVisibility(visible = showMoreOptions) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StudioSectionHeader("Claude Output Style (/output-style)")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.availableOutputStyles.forEach { style ->
                                FilterChip(
                                    selected = state.studioPrefs.activeOutputStyleId.equals(style.id, ignoreCase = true),
                                    onClick = { vm.selectOutputStyle(style.id) },
                                    label = { Text(style.name, fontSize = 11.5.sp) }
                                )
                            }
                        }

                        StudioSectionHeader("Response Style")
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

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AgentMode.entries.forEach { m ->
                                FilterChip(
                                    selected = state.agentMode == m,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        vm.setAgentMode(m)
                                    },
                                    label = { Text(if (m == AgentMode.SINGLE) "Single Agent" else "Team Mode", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(
                                            if (m == AgentMode.SINGLE) Icons.Default.Person else Icons.Default.Groups,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { vm.toggleSmartContext() }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Smart Context", fontSize = 13.sp, color = cs.onSurface)
                                Text("Attach relevant knowledge base excerpts automatically", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                            Switch(checked = state.policy.smartContextEnabled, onCheckedChange = { vm.toggleSmartContext() })
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { vm.togglePromptCache() }.padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Prompt Cache", fontSize = 13.sp, color = cs.onSurface)
                                Text("Reuse system prompt prefix for faster follow-ups", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            }
                            Switch(checked = state.policy.promptCacheEnabled, onCheckedChange = { vm.togglePromptCache() })
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenPermissionsSettings()
                                },
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Shield, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Permissions", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onNavigateTab(AppTab.SETTINGS)
                                },
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Settings", fontSize = 12.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun PlusMenuActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
            Text(subtitle, fontSize = 11.5.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = cs.onSurfaceVariant.copy(alpha = 0.6f), modifier = Modifier.size(17.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionModeSheet(
    currentMode: PermissionMode,
    onSelectMode: (PermissionMode) -> Unit,
    onOpenSettingsPermissions: (() -> Unit)? = null,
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
                title = "Local Permissions",
                subtitle = "Controls what the assistant can run without asking",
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
                        color = if (selected) accent.copy(alpha = 0.12f) else cs.surfaceVariant.copy(alpha = 0.45f),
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
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(mode.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    if (selected) {
                                        StudioBadge(label = "Saved in Settings", color = accent)
                                    }
                                }
                                Text(mode.shortDescription, fontSize = 12.sp, color = cs.onSurfaceVariant)
                            }
                            if (selected) Icon(Icons.Default.Check, contentDescription = "Selected", tint = accent)
                        }
                    }
                }
                if (onOpenSettingsPermissions != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenSettingsPermissions()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Manage tool & folder permissions in Settings →", fontSize = 12.sp, color = cs.primary)
                    }
                }
                Spacer(Modifier.height(6.dp))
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
