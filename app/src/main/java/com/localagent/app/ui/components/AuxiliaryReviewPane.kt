package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.AgentArtifactRecord
import com.localagent.app.core.model.SubagentWorktreeRecord
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

enum class AuxiliaryPaneTab(val label: String) {
    ARTIFACTS("Artifacts"),
    DIFFS("Files Changed"),
    SUBAGENTS("Worktrees & Swarm"),
    SCHEDULES("Schedules")
}

/**
 * v1.4.14 Pillar 4 & 5 — Google Antigravity Auxiliary Review Pane:
 * Displays reviewable Artifacts (with Proceed / Request Changes feedback gate),
 * Files Changed unified diffs, Isolated Subagent Worktrees (with Diff, Merge & Discard) + Swarm Board,
 * and Scheduled Automations / Timers — both in the 600dp+ Split Inspector and phone Bottom Sheet.
 */
@Composable
fun AuxiliaryReviewPane(
    state: MainUiState,
    vm: MainViewModel,
    onSendToChat: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    var selectedTab by remember { mutableStateOf(AuxiliaryPaneTab.ARTIFACTS) }
    var selectedArtifact by remember { mutableStateOf<AgentArtifactRecord?>(null) }
    var selectedSnapshotDiff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var selectedWorktreeDiff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var adjustNote by remember { mutableStateOf("") }
    var adjustingArtifactId by remember { mutableStateOf<String?>(null) }

    val artifacts = state.threadArtifacts
    val worktrees = state.threadWorktrees

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
    ) {
        ScrollableTabRow(
            selectedTabIndex = selectedTab.ordinal,
            edgePadding = 12.dp,
            containerColor = cs.surface,
            contentColor = cs.primary,
            divider = { HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline) }
        ) {
            AuxiliaryPaneTab.entries.forEach { tab ->
                val countBadge = when (tab) {
                    AuxiliaryPaneTab.ARTIFACTS -> artifacts.size
                    AuxiliaryPaneTab.DIFFS -> state.threadSnapshots.map { it.path }.distinct().size
                    AuxiliaryPaneTab.SUBAGENTS -> worktrees.size + state.swarmBoard.size
                    AuxiliaryPaneTab.SCHEDULES -> state.automations.count { it.enabled } + state.customSchedules.size
                }
                Tab(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    text = {
                        Text(
                            if (countBadge > 0) "${tab.label} ($countBadge)" else tab.label,
                            fontSize = 12.sp,
                            fontWeight = if (selectedTab == tab) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = StudioSpacing.md),
            contentPadding = PaddingValues(vertical = StudioSpacing.md),
            verticalArrangement = Arrangement.spacedBy(StudioSpacing.md)
        ) {
            when (selectedTab) {
                AuxiliaryPaneTab.ARTIFACTS -> {
                    if (artifacts.isEmpty()) {
                        item {
                            EmptyAuxCard(
                                title = "No Artifacts in This Conversation Yet",
                                subtitle = "Ask the agent to run `/plan`, create an architecture doc, or call `write_artifact` to review rich Markdown, Mermaid diagrams, and widgets here."
                            )
                        }
                    } else {
                        items(artifacts, key = { it.id }) { art ->
                            val isExpanded = selectedArtifact?.id == art.id
                            StudioCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedArtifact = if (isExpanded) null else art },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Description, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(art.title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Text(art.fileName, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant)
                                    }
                                    if (art.requestFeedback && !art.feedbackResolved) {
                                        StudioBadge(label = "Review", color = ext.warning)
                                    } else if (art.feedbackResolved) {
                                        StudioBadge(label = "Approved", color = ext.success)
                                    }
                                    Icon(
                                        if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        tint = cs.onSurfaceVariant
                                    )
                                }
                                Text(art.summary, fontSize = 12.sp, color = cs.onSurfaceVariant)

                                if (isExpanded) {
                                    val body = remember(art.id, art.updatedAtMs) { vm.readArtifactBody(art) }
                                    HorizontalDivider(color = ext.hairline, modifier = Modifier.padding(vertical = 6.dp))
                                    MarkdownRenderer(
                                        markdown = body,
                                        onCopy = { txt -> ClipboardFormatter.copyRawCode(ctx, art.fileName, txt) }
                                    )
                                }

                                if (art.requestFeedback && !art.feedbackResolved) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                vm.approveArtifactAndProceed(art)
                                                onSendToChat("Proceed with artifact `${art.fileName}` (${art.title}).")
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                                            shape = RoundedCornerShape(StudioRadii.sm),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Proceed", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                adjustingArtifactId = if (adjustingArtifactId == art.id) null else art.id
                                            },
                                            shape = RoundedCornerShape(StudioRadii.sm),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Request Changes", fontSize = 12.sp)
                                        }
                                    }
                                    if (adjustingArtifactId == art.id) {
                                        OutlinedTextField(
                                            value = adjustNote,
                                            onValueChange = { adjustNote = it },
                                            placeholder = { Text("Describe changes for ${art.fileName}...", fontSize = 12.sp) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Button(
                                            onClick = {
                                                val note = adjustNote.trim()
                                                if (note.isNotEmpty()) {
                                                    adjustNote = ""
                                                    adjustingArtifactId = null
                                                    onSendToChat("Please update artifact `${art.fileName}`: $note")
                                                }
                                            },
                                            shape = RoundedCornerShape(StudioRadii.sm)
                                        ) {
                                            Text("Send Feedback", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                AuxiliaryPaneTab.DIFFS -> {
                    if (state.threadSnapshots.isEmpty()) {
                        item {
                            EmptyAuxCard(
                                title = "No Modified Workspace Files Yet",
                                subtitle = "Every `file_write`, `file_edit`, and `file_delete` in this conversation automatically records a rollback snapshot and unified diff here."
                            )
                        }
                    } else {
                        items(state.threadSnapshots, key = { it.id }) { snap ->
                            StudioCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        snap.path,
                                        fontSize = 12.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = {
                                        val diff = vm.getSnapshotDiffPreview(snap.id)
                                        selectedSnapshotDiff = if (selectedSnapshotDiff?.first == snap.id) null else (snap.id to diff)
                                    }) {
                                        Text(if (selectedSnapshotDiff?.first == snap.id) "Hide Diff" else "Diff", fontSize = 11.5.sp)
                                    }
                                    if (!snap.preForkReadOnly) {
                                        OutlinedButton(
                                            onClick = { vm.restoreSingleSnapshot(snap.id) },
                                            enabled = !state.isRunning,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("Restore", fontSize = 11.sp)
                                        }
                                    }
                                }
                                if (selectedSnapshotDiff?.first == snap.id) {
                                    UnifiedDiffCard(
                                        diffText = selectedSnapshotDiff!!.second,
                                        title = snap.path,
                                        onCopy = { txt -> ClipboardFormatter.copyRawCode(ctx, snap.path, txt) }
                                    )
                                }
                            }
                        }
                    }
                }

                AuxiliaryPaneTab.SUBAGENTS -> {
                    if (worktrees.isEmpty() && state.swarmBoard.isEmpty()) {
                        item {
                            EmptyAuxCard(
                                title = "No Isolated Worktrees or Swarm Posts Yet",
                                subtitle = "Subagents launched with `workspace=\"branch\"` or `\"share\"` edit inside isolated `.harness/worktrees/<id>/` sandboxes so you can inspect diffs and merge safely."
                            )
                        }
                    }
                    if (worktrees.isNotEmpty()) {
                        item { StudioSectionHeader(title = "Isolated Subagent Worktrees (${worktrees.size})") }
                        items(worktrees, key = { it.worktreeId }) { wt ->
                            WorktreeReviewCard(
                                wt = wt,
                                expandedDiff = selectedWorktreeDiff?.takeIf { it.first == wt.worktreeId }?.second,
                                onToggleDiff = {
                                    selectedWorktreeDiff = if (selectedWorktreeDiff?.first == wt.worktreeId) {
                                        null
                                    } else {
                                        wt.worktreeId to vm.getWorktreeDiffPreview(wt.worktreeId)
                                    }
                                },
                                onMerge = { vm.mergeSubagentWorktree(wt.worktreeId) },
                                onDiscard = { vm.discardSubagentWorktree(wt.worktreeId) },
                                onCopy = { txt -> ClipboardFormatter.copyRawCode(ctx, wt.worktreeId, txt) }
                            )
                        }
                    }
                    if (state.swarmBoard.isNotEmpty()) {
                        item { StudioSectionHeader(title = "Swarm Message Board (${state.swarmBoard.size})") }
                        items(state.swarmBoard.reversed(), key = { it.id }) { post ->
                            StudioCard {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("@${post.sender}", fontWeight = FontWeight.Bold, fontSize = 12.5.sp, color = cs.primary)
                                    Text(post.role, fontSize = 11.5.sp, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                                    StudioBadge(
                                        label = post.status,
                                        color = if (post.status == "DONE") ext.success else cs.primary
                                    )
                                }
                                Text(post.content, fontSize = 12.5.sp, color = cs.onSurface)
                            }
                        }
                    }
                }

                AuxiliaryPaneTab.SCHEDULES -> {
                    if (state.customSchedules.isNotEmpty()) {
                        item { StudioSectionHeader(title = "/schedule Timers & Prompt Crons (${state.customSchedules.size})") }
                        items(state.customSchedules, key = { it.id }) { sch ->
                            StudioCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(sch.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Text(
                                            "${sch.scheduleSpec} · SANDBOXED read-only",
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                    TextButton(onClick = { vm.cancelCustomSchedule(sch.id) }) {
                                        Text("Cancel", fontSize = 11.5.sp, color = ext.danger)
                                    }
                                }
                                Text(sch.prompt, fontSize = 12.sp, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                    item { StudioSectionHeader(title = "Background Sidecar Routines") }
                    items(state.automations, key = { it.id }) { auto ->
                        StudioCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(auto.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    Text("Every ${auto.intervalHours}h · Sandboxed", fontSize = 11.sp, color = cs.onSurfaceVariant)
                                }
                                Switch(
                                    checked = auto.enabled,
                                    onCheckedChange = { enabled -> vm.toggleAutomationRoutine(auto.id, enabled) }
                                )
                            }
                            if (auto.lastRunSummary.isNotBlank()) {
                                Text(auto.lastRunSummary, fontSize = 11.5.sp, color = cs.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorktreeReviewCard(
    wt: SubagentWorktreeRecord,
    expandedDiff: String?,
    onToggleDiff: () -> Unit,
    onMerge: () -> Unit,
    onDiscard: () -> Unit,
    onCopy: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    StudioCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.AccountTree, contentDescription = null, tint = cs.primary, modifier = Modifier.size(17.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("${wt.subagentName} (${wt.mode})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                Text(
                    "${wt.modifiedFiles.size} file(s) changed · ${wt.relativeDir}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = cs.onSurfaceVariant
                )
            }
            StudioBadge(
                label = wt.status,
                color = when (wt.status) {
                    "MERGED" -> ext.success
                    "DISCARDED" -> cs.onSurfaceVariant
                    else -> ext.warning
                }
            )
        }
        if (wt.summary.isNotBlank()) {
            Text(wt.summary, fontSize = 12.sp, color = cs.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onToggleDiff, shape = RoundedCornerShape(StudioRadii.sm)) {
                Text(if (expandedDiff != null) "Hide Diff" else "View Diff", fontSize = 11.5.sp)
            }
            if (wt.status == "READY_TO_MERGE" || wt.status == "ACTIVE") {
                Button(
                    onClick = onMerge,
                    colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                    shape = RoundedCornerShape(StudioRadii.sm)
                ) {
                    Text("Merge to Workspace", fontSize = 11.5.sp)
                }
                TextButton(onClick = onDiscard) {
                    Text("Discard", fontSize = 11.5.sp, color = ext.danger)
                }
            }
        }
        if (expandedDiff != null) {
            UnifiedDiffCard(diffText = expandedDiff, title = wt.worktreeId, onCopy = onCopy)
        }
    }
}

@Composable
private fun EmptyAuxCard(title: String, subtitle: String) {
    val cs = MaterialTheme.colorScheme
    StudioCard {
        Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        Text(subtitle, fontSize = 12.sp, lineHeight = 18.sp, color = cs.onSurfaceVariant)
    }
}
