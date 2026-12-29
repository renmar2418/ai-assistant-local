package com.localagent.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.i18n.LocalAppStrings
import com.localagent.app.core.model.CheckpointRecord
import com.localagent.app.core.model.GraphRunStatus
import com.localagent.app.core.model.InterfaceLayoutMode
import com.localagent.app.core.model.ProjectFolder
import com.localagent.app.core.model.ThreadMetadata
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.screens.SwipeDeleteItemContainer
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAdaptiveLayout
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.ThemePreference

enum class SidebarGroupBy(val label: String) {
    PROJECT("Project"),
    STATUS("Status"),
    NONE("None")
}

enum class SidebarSortBy(val label: String) {
    LAST_PROMPT("Last Prompt"),
    CREATED("Created"),
    TITLE("Title")
}

enum class SidebarFilterMode(val label: String) {
    ALL("All"),
    NEEDS_YOU("Needs You"),
    PINNED("Pinned"),
    SAVED("Saved")
}

internal fun formatCompactRelativeAge(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return ""
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "now"
        diffSec < 3600L -> "${diffSec / 60L}m"
        diffSec < 86_400L -> "${diffSec / 3600L}h"
        diffSec < 86_400L * 30L -> "${diffSec / 86_400L}d"
        diffSec < 86_400L * 365L -> "${diffSec / (86_400L * 30L)}mo"
        else -> "${diffSec / (86_400L * 365L)}y"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AntigravitySidebarDrawer(
    state: MainUiState,
    vm: MainViewModel,
    activeTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
    onCloseDrawer: () -> Unit,
    onRequestRenameThread: (threadId: String, currentTitle: String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val adaptive = LocalAdaptiveLayout
    val haptics = LocalHapticFeedback.current

    var searchQuery by remember { mutableStateOf("") }
    var groupBy by remember { mutableStateOf(SidebarGroupBy.PROJECT) }
    var sortBy by remember { mutableStateOf(SidebarSortBy.LAST_PROMPT) }
    var filterMode by remember { mutableStateOf(SidebarFilterMode.ALL) }
    var archivedOnly by remember { mutableStateOf(false) }
    var showStatusDots by remember { mutableStateOf(false) }

    var showNewProjectMenu by remember { mutableStateOf(false) }
    var showFilterPopover by remember { mutableStateOf(false) }
    var showAdvancedInFilter by remember { mutableStateOf(false) }
    var conversationsExpanded by remember { mutableStateOf(true) }
    val expandedProjectIds = remember { mutableStateMapOf<String, Boolean>() }

    var showCreateProjectDialog by remember { mutableStateOf(false) }
    var newProjectName by remember { mutableStateOf("") }
    var renameProjectTarget by remember { mutableStateOf<ProjectFolder?>(null) }
    var renameProjectText by remember { mutableStateOf("") }
    var moveThreadTargetId by remember { mutableStateOf<String?>(null) }

    val safProjectLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.createSafProject(uri, startChatInProject = true)
            onSelectTab(AppTab.CHAT)
            onCloseDrawer()
        }
    }

    val needsYouCount = remember(state.allThreads) {
        state.allThreads.count { cp ->
            val meta = state.threadMetadata[cp.threadId]
            meta?.archived != true && (
                cp.status == GraphRunStatus.WAITING_APPROVAL ||
                    cp.state.pendingApproval != null ||
                    cp.state.pendingQuestion != null ||
                    cp.state.plan?.awaitingApproval == true
                )
        }
    }

    val filteredSortedThreads = remember(
        state.allThreads,
        state.threadMetadata,
        state.matchingThreadIds,
        searchQuery,
        sortBy,
        filterMode,
        archivedOnly
    ) {
        val q = searchQuery.trim().lowercase()
        val ftsHits = state.matchingThreadIds.orEmpty()
        val base = state.allThreads.filter { cp ->
            val meta = state.threadMetadata[cp.threadId]
            val isArchived = meta?.archived == true
            val archiveMatch = if (archivedOnly) isArchived else !isArchived
            val pinMatch = filterMode != SidebarFilterMode.PINNED || meta?.pinned == true
            val needsYouMatch = filterMode != SidebarFilterMode.NEEDS_YOU ||
                cp.status == GraphRunStatus.WAITING_APPROVAL ||
                cp.state.pendingApproval != null ||
                cp.state.pendingQuestion != null ||
                cp.state.plan?.awaitingApproval == true
            val queryMatch = if (q.isEmpty()) true else {
                val title = meta?.customTitle.orEmpty()
                cp.threadId in ftsHits ||
                    title.lowercase().contains(q) ||
                    cp.state.userPrompt.lowercase().contains(q)
            }
            archiveMatch && pinMatch && needsYouMatch && queryMatch
        }

        val comparator = when (sortBy) {
            SidebarSortBy.LAST_PROMPT -> compareByDescending<CheckpointRecord> {
                state.threadMetadata[it.threadId]?.pinned == true
            }.thenByDescending { it.updatedAtMs }
            SidebarSortBy.CREATED -> compareByDescending<CheckpointRecord> {
                state.threadMetadata[it.threadId]?.pinned == true
            }.thenByDescending { cp ->
                state.threadMetadata[cp.threadId]?.createdAtMs?.takeIf { it > 0L } ?: cp.updatedAtMs
            }
            SidebarSortBy.TITLE -> compareByDescending<CheckpointRecord> {
                state.threadMetadata[it.threadId]?.pinned == true
            }.thenBy { cp ->
                (state.threadMetadata[cp.threadId]?.customTitle?.takeIf { it.isNotBlank() } ?: cp.state.userPrompt)
                    .lowercase()
            }
        }
        base.sortedWith(comparator)
    }

    val filteredProjects = remember(state.projects, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) state.projects
        else state.projects.filter { it.name.lowercase().contains(q) || it.rootPath.lowercase().contains(q) }
    }

    val validProjectIds = remember(state.projects) { state.projects.map { it.id }.toSet() }
    val threadsByProject = remember(filteredSortedThreads, state.threadMetadata, validProjectIds, groupBy) {
        if (groupBy == SidebarGroupBy.PROJECT) {
            filteredSortedThreads.groupBy { cp ->
                state.threadMetadata[cp.threadId]?.projectId?.takeIf { it in validProjectIds }
            }
        } else {
            mapOf(null to filteredSortedThreads)
        }
    }
    val standaloneThreads = threadsByProject[null].orEmpty()

    ModalDrawerSheet(
        modifier = Modifier.width(adaptive.drawerWidth),
        drawerContainerColor = cs.surface,
        drawerContentColor = cs.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            // Compact Search Bar
            Surface(
                color = cs.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(StudioRadii.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Search",
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                "Search projects & chats...",
                                fontSize = 12.sp,
                                color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                vm.searchThreadsFullText(it)
                            },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 12.5.sp, color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear search",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier
                                .size(15.dp)
                                .clickable {
                                    searchQuery = ""
                                    vm.searchThreadsFullText("")
                                }
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Antigravity Mobile Triage & Devices Switcher Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = if (filterMode == SidebarFilterMode.NEEDS_YOU) ext.warning.copy(alpha = 0.2f) else cs.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(StudioRadii.pill),
                    modifier = Modifier
                        .border(
                            StudioBorders.hairline,
                            if (filterMode == SidebarFilterMode.NEEDS_YOU || needsYouCount > 0) ext.warning.copy(alpha = 0.6f) else ext.hairline,
                            RoundedCornerShape(StudioRadii.pill)
                        )
                        .clickable {
                            filterMode = if (filterMode == SidebarFilterMode.NEEDS_YOU) SidebarFilterMode.ALL else SidebarFilterMode.NEEDS_YOU
                        }
                ) {
                    Text(
                        if (needsYouCount > 0) "Needs You · $needsYouCount" else "Needs You",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (needsYouCount > 0 || filterMode == SidebarFilterMode.NEEDS_YOU) ext.warning else cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
                Surface(
                    color = if (groupBy == SidebarGroupBy.STATUS) cs.primaryContainer.copy(alpha = 0.45f) else cs.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(StudioRadii.pill),
                    modifier = Modifier
                        .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
                        .clickable {
                            groupBy = if (groupBy == SidebarGroupBy.STATUS) SidebarGroupBy.PROJECT else SidebarGroupBy.STATUS
                        }
                ) {
                    Text(
                        "By ${groupBy.label}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
                if (state.pairedWorkstations.isNotEmpty()) {
                    val activeWs = state.pairedWorkstations.firstOrNull { it.id == state.activeWorkstationId }
                    Surface(
                        color = if (activeWs != null) ext.success.copy(alpha = 0.16f) else cs.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
                            .clickable {
                                if (activeWs != null) {
                                    vm.selectWorkstation("")
                                } else {
                                    onSelectTab(AppTab.SETTINGS)
                                    onCloseDrawer()
                                }
                            }
                    ) {
                        Text(
                            activeWs?.name?.take(12) ?: "On-Device",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activeWs != null) ext.success else cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // === PROJECTS HEADER (1:1 Antigravity: "Projects" + [folder+] + [sliders]) ===
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Projects",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )

                // [folder+] menu -> "New Project" / "Open Device Folder..."
                Box {
                    IconButton(
                        onClick = { showNewProjectMenu = true },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Outlined.CreateNewFolder,
                            contentDescription = "Create or open project",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showNewProjectMenu,
                        onDismissRequest = { showNewProjectMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = ext.surfaceElevated
                    ) {
                        DropdownMenuItem(
                            text = { Text("New Project", fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                            leadingIcon = {
                                Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(17.dp))
                            },
                            onClick = {
                                showNewProjectMenu = false
                                newProjectName = ""
                                showCreateProjectDialog = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Open Device Folder...", fontSize = 13.sp) },
                            leadingIcon = {
                                Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                            },
                            onClick = {
                                showNewProjectMenu = false
                                safProjectLauncher.launch(null)
                            }
                        )
                    }
                }

                // [sliders] filter/sort/archive popover (1:1 Antigravity replica)
                Box {
                    val hasActiveFilter = archivedOnly || filterMode != SidebarFilterMode.ALL || groupBy != SidebarGroupBy.PROJECT
                    IconButton(
                        onClick = { showFilterPopover = true },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = "Group, sort, and filter",
                            tint = if (hasActiveFilter) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = showFilterPopover,
                        onDismissRequest = { showFilterPopover = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = ext.surfaceElevated,
                        modifier = Modifier.widthIn(min = 228.dp)
                    ) {
                        // Group By
                        FilterMenuRow(
                            label = "Group By",
                            value = groupBy.label,
                            onClick = {
                                groupBy = if (groupBy == SidebarGroupBy.PROJECT) SidebarGroupBy.NONE else SidebarGroupBy.PROJECT
                            }
                        )
                        // Sort By
                        FilterMenuRow(
                            label = "Sort By",
                            value = sortBy.label,
                            onClick = {
                                val nextOrd = (sortBy.ordinal + 1) % SidebarSortBy.entries.size
                                sortBy = SidebarSortBy.entries[nextOrd]
                            }
                        )
                        // Filters
                        FilterMenuRow(
                            label = "Filters",
                            value = if (filterMode == SidebarFilterMode.ALL) "" else filterMode.label,
                            onClick = {
                                val nextOrd = (filterMode.ordinal + 1) % SidebarFilterMode.entries.size
                                filterMode = SidebarFilterMode.entries[nextOrd]
                            }
                        )
                        // Archived Only toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { archivedOnly = !archivedOnly }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Archived Only",
                                fontSize = 13.sp,
                                color = cs.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = archivedOnly,
                                onCheckedChange = { archivedOnly = it },
                                modifier = Modifier.height(22.dp)
                            )
                        }
                        HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedInFilter = !showAdvancedInFilter }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Advanced",
                                fontSize = 12.5.sp,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (showAdvancedInFilter) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        if (showAdvancedInFilter) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showStatusDots = !showStatusDots }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Show Status Dots",
                                    fontSize = 12.sp,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = showStatusDots,
                                    onCheckedChange = { showStatusDots = it },
                                    modifier = Modifier.height(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Main scrollable Projects + Conversations list
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                // --- PROJECTS LIST ---
                if (filteredProjects.isEmpty() && searchQuery.isBlank()) {
                    item(key = "empty_projects_hint") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    newProjectName = ""
                                    showCreateProjectDialog = true
                                }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Outlined.CreateNewFolder,
                                contentDescription = null,
                                tint = cs.onSurfaceVariant.copy(alpha = 0.75f),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                "Create a project folder...",
                                fontSize = 12.5.sp,
                                color = cs.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        }
                    }
                } else {
                    filteredProjects.forEach { proj ->
                        val projThreads = threadsByProject[proj.id].orEmpty()
                        val isActiveProj = state.activeProjectId == proj.id
                        val isExpanded = expandedProjectIds[proj.id] ?: (isActiveProj || projThreads.any { it.threadId == state.threadId })

                        item(key = "proj_${proj.id}") {
                            var projMenuOpen by remember(proj.id) { mutableStateOf(false) }
                            SwipeDeleteItemContainer(
                                onDelete = { vm.deleteProject(proj.id) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isActiveProj) cs.surfaceVariant.copy(alpha = 0.55f) else Color.Transparent)
                                        .combinedClickable(
                                            onClick = {
                                                expandedProjectIds[proj.id] = !isExpanded
                                            },
                                            onLongClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                projMenuOpen = true
                                            }
                                        )
                                        .padding(start = 8.dp, end = 2.dp, top = 5.dp, bottom = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        if (isExpanded && projThreads.isNotEmpty()) Icons.Outlined.FolderOpen else Icons.Outlined.Folder,
                                        contentDescription = null,
                                        tint = if (isActiveProj) cs.primary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(9.dp))
                                    Text(
                                        proj.name,
                                        fontSize = 13.sp,
                                        fontWeight = if (isActiveProj) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isActiveProj) cs.onSurface else cs.onSurface.copy(alpha = 0.88f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    // [⋮] Project actions menu
                                    Box {
                                        IconButton(
                                            onClick = { projMenuOpen = true },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.MoreVert,
                                                contentDescription = "Project options",
                                                tint = cs.onSurfaceVariant.copy(alpha = 0.8f),
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = projMenuOpen,
                                            onDismissRequest = { projMenuOpen = false },
                                            shape = RoundedCornerShape(12.dp),
                                            containerColor = ext.surfaceElevated
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("New Conversation", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    projMenuOpen = false
                                                    vm.newThread(projectId = proj.id)
                                                    onSelectTab(AppTab.CHAT)
                                                    onCloseDrawer()
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Rename Project", fontSize = 13.sp) },
                                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    projMenuOpen = false
                                                    renameProjectTarget = proj
                                                    renameProjectText = proj.name
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Remove Project", fontSize = 13.sp, color = ext.danger) },
                                                leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp)) },
                                                onClick = {
                                                    projMenuOpen = false
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    vm.deleteProject(proj.id)
                                                }
                                            )
                                        }
                                    }
                                    // [+] Start new conversation in this Project
                                    IconButton(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            expandedProjectIds[proj.id] = true
                                            vm.newThread(projectId = proj.id)
                                            onSelectTab(AppTab.CHAT)
                                            onCloseDrawer()
                                        },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Add,
                                            contentDescription = "New chat in ${proj.name}",
                                            tint = cs.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Nested conversations inside this Project (when Group By == Project & expanded)
                        if (groupBy == SidebarGroupBy.PROJECT && isExpanded && filterMode != SidebarFilterMode.SAVED) {
                            items(projThreads, key = { "pchat_${proj.id}_${it.threadId}" }) { cp ->
                                ConversationSidebarRow(
                                    cp = cp,
                                    meta = state.threadMetadata[cp.threadId],
                                    isCurrent = cp.threadId == state.threadId && activeTab == AppTab.CHAT,
                                    indented = true,
                                    showStatusDot = showStatusDots,
                                    onOpen = {
                                        vm.openThread(cp)
                                        onSelectTab(AppTab.CHAT)
                                        onCloseDrawer()
                                    },
                                    onTogglePin = { vm.togglePinThread(cp.threadId) },
                                    onToggleArchive = { vm.toggleArchiveThread(cp.threadId) },
                                    onMoveToProject = { moveThreadTargetId = cp.threadId },
                                    onRename = { title -> onRequestRenameThread(cp.threadId, title) },
                                    onCopyFormatted = { vm.copyThreadAsMarkdown(cp.threadId) },
                                    onDelete = { title -> vm.deleteThread(cp.threadId, title) }
                                )
                            }
                        }
                    }
                }

                // --- CONVERSATIONS HEADER (1:1 Antigravity: "Conversations ⌄" + [+]) ---
                item(key = "conversations_header") {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { conversationsExpanded = !conversationsExpanded }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                when {
                                    filterMode == SidebarFilterMode.SAVED -> "Saved Messages"
                                    archivedOnly -> "Archived"
                                    else -> "Conversations"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurfaceVariant
                            )
                            Icon(
                                if (conversationsExpanded) Icons.Default.KeyboardArrowDown
                                else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = if (conversationsExpanded) "Collapse conversations" else "Expand conversations",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                vm.newThread(projectId = null)
                                onSelectTab(AppTab.CHAT)
                                onCloseDrawer()
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "New conversation",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (conversationsExpanded) {
                    if (filterMode == SidebarFilterMode.SAVED) {
                        val q = searchQuery.trim().lowercase()
                        val bms = if (q.isEmpty()) state.bookmarks else state.bookmarks.filter { it.preview.lowercase().contains(q) }
                        if (bms.isEmpty()) {
                            item(key = "empty_saved") {
                                Text(
                                    "No saved messages yet. Tap Star on any reply.",
                                    fontSize = 12.sp,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        } else {
                            items(bms, key = { "bm_${it.threadId}_${it.messageId}" }) { bm ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            vm.openBookmarkedThread(bm)
                                            onSelectTab(AppTab.CHAT)
                                            onCloseDrawer()
                                        }
                                        .padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Bookmark, contentDescription = null, tint = ext.warning, modifier = Modifier.size(14.dp))
                                    Text(
                                        bm.preview.ifBlank { "(empty message)" },
                                        fontSize = 12.5.sp,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        formatCompactRelativeAge(bm.timestampMs),
                                        fontSize = 11.sp,
                                        color = cs.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else if (standaloneThreads.isEmpty()) {
                        item(key = "empty_conversations") {
                            val emptyMsg = when {
                                archivedOnly -> "No archived conversations"
                                searchQuery.isNotBlank() -> "No matching conversations"
                                else -> "No standalone conversations yet"
                            }
                            Text(
                                emptyMsg,
                                fontSize = 12.sp,
                                color = cs.onSurfaceVariant.copy(alpha = 0.78f),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                            )
                        }
                    } else {
                        items(standaloneThreads, key = { "chat_${it.threadId}" }) { cp ->
                            ConversationSidebarRow(
                                cp = cp,
                                meta = state.threadMetadata[cp.threadId],
                                isCurrent = cp.threadId == state.threadId && activeTab == AppTab.CHAT,
                                indented = false,
                                showStatusDot = showStatusDots,
                                onOpen = {
                                    vm.openThread(cp)
                                    onSelectTab(AppTab.CHAT)
                                    onCloseDrawer()
                                },
                                onTogglePin = { vm.togglePinThread(cp.threadId) },
                                onToggleArchive = { vm.toggleArchiveThread(cp.threadId) },
                                onMoveToProject = { moveThreadTargetId = cp.threadId },
                                onRename = { title -> onRequestRenameThread(cp.threadId, title) },
                                onCopyFormatted = { vm.copyThreadAsMarkdown(cp.threadId) },
                                onDelete = { title -> vm.deleteThread(cp.threadId, title) }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
            Spacer(Modifier.height(8.dp))

            // Compact Navigation Footer: [Models] [Market] [Settings] [Theme]
            val strings = LocalAppStrings.current
            val showMarketplacePill = state.studioPrefs.layoutMode == InterfaceLayoutMode.SOFTWARE_ENGINEERING
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                FooterNavPill(
                    icon = Icons.Default.Memory,
                    label = strings.tabModels,
                    selected = activeTab == AppTab.MODELS,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectTab(AppTab.MODELS)
                        onCloseDrawer()
                    }
                )
                if (showMarketplacePill) {
                    FooterNavPill(
                        icon = Icons.Default.Storefront,
                        label = strings.tabMarketplace,
                        selected = activeTab == AppTab.MARKETPLACE,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onSelectTab(AppTab.MARKETPLACE)
                            onCloseDrawer()
                        }
                    )
                }
                FooterNavPill(
                    icon = Icons.Default.Settings,
                    label = strings.tabSettings,
                    selected = activeTab == AppTab.SETTINGS,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onSelectTab(AppTab.SETTINGS)
                        onCloseDrawer()
                    }
                )
                val nextPref = when (state.themePreference) {
                    ThemePreference.SYSTEM -> ThemePreference.DARK
                    ThemePreference.DARK -> ThemePreference.OLED
                    ThemePreference.OLED -> ThemePreference.LIGHT
                    ThemePreference.LIGHT -> ThemePreference.SYSTEM
                }
                Surface(
                    color = cs.surfaceVariant.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.setThemePreference(nextPref)
                    }
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            when (state.themePreference) {
                                ThemePreference.SYSTEM -> Icons.Default.BrightnessAuto
                                ThemePreference.DARK -> Icons.Default.DarkMode
                                ThemePreference.OLED -> Icons.Default.Contrast
                                ThemePreference.LIGHT -> Icons.Default.LightMode
                            },
                            contentDescription = "Theme: ${state.themePreference.label}",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }

    // Create New Project Dialog
    if (showCreateProjectDialog) {
        AlertDialog(
            onDismissRequest = { showCreateProjectDialog = false },
            title = { Text("New Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Creates a dedicated folder inside your workspace and groups conversations for this project.",
                        fontSize = 12.5.sp,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newProjectName,
                        onValueChange = { newProjectName = it },
                        label = { Text("Project name (e.g. Motion Graphics)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newProjectName.trim().isNotEmpty(),
                    onClick = {
                        val name = newProjectName.trim()
                        showCreateProjectDialog = false
                        vm.createWorkspaceProject(name, startChatInProject = true)
                        onSelectTab(AppTab.CHAT)
                        onCloseDrawer()
                    }
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateProjectDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Rename Project Dialog
    renameProjectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameProjectTarget = null },
            title = { Text("Rename Project") },
            text = {
                OutlinedTextField(
                    value = renameProjectText,
                    onValueChange = { renameProjectText = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameProjectText.trim().isNotEmpty(),
                    onClick = {
                        vm.renameProject(target.id, renameProjectText.trim())
                        renameProjectTarget = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameProjectTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Move Conversation to Project Dialog
    moveThreadTargetId?.let { tid ->
        val currentProjId = state.threadMetadata[tid]?.projectId
        AlertDialog(
            onDismissRequest = { moveThreadTargetId = null },
            title = { Text("Move to Project") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                vm.assignThreadToProject(tid, null)
                                moveThreadTargetId = null
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                        Text("None (Conversations)", fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                        if (currentProjId == null) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                        }
                    }
                    state.projects.forEach { proj ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    vm.assignThreadToProject(tid, proj.id)
                                    moveThreadTargetId = null
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp), tint = cs.primary)
                            Text(proj.name, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (currentProjId == proj.id) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moveThreadTargetId = null }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun FilterMenuRow(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = cs.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (value.isNotBlank()) {
            Text(
                value,
                fontSize = 12.sp,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = cs.onSurfaceVariant,
            modifier = Modifier.size(15.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationSidebarRow(
    cp: CheckpointRecord,
    meta: ThreadMetadata?,
    isCurrent: Boolean,
    indented: Boolean,
    showStatusDot: Boolean,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onMoveToProject: () -> Unit,
    onRename: (String) -> Unit,
    onCopyFormatted: () -> Unit,
    onDelete: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val displayTitle = meta?.customTitle?.takeIf { it.isNotBlank() }
        ?: cp.state.userPrompt.replace('\n', ' ').trim().ifBlank { "Untitled conversation" }
    val isPinned = meta?.pinned == true
    val isArchived = meta?.archived == true
    val ageLabel = remember(cp.updatedAtMs) { formatCompactRelativeAge(cp.updatedAtMs) }
    var menuOpen by remember(cp.threadId) { mutableStateOf(false) }

    SwipeDeleteItemContainer(
        onDelete = { onDelete(displayTitle) }
    ) {
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isCurrent) cs.surfaceVariant.copy(alpha = 0.72f) else cs.surface)
                    .combinedClickable(
                        onClick = onOpen,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuOpen = true
                        }
                    )
                    .padding(
                        start = if (indented) 26.dp else 8.dp,
                        end = 8.dp,
                        top = 7.dp,
                        bottom = 7.dp
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isPinned) {
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = "Pinned",
                        tint = cs.primary,
                        modifier = Modifier.size(11.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                } else if (showStatusDot) {
                    val dotColor = when (cp.status) {
                        GraphRunStatus.WAITING_APPROVAL -> ext.warning
                        GraphRunStatus.FAILED -> ext.danger
                        GraphRunStatus.RUNNING -> cs.primary
                        else -> ext.success
                    }
                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                    Spacer(Modifier.width(7.dp))
                }

                Text(
                    displayTitle,
                    fontSize = 13.sp,
                    fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                    color = if (isCurrent) cs.onSurface else cs.onSurface.copy(alpha = 0.86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (ageLabel.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        ageLabel,
                        fontSize = 11.5.sp,
                        color = cs.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1
                    )
                }
            }

            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                shape = RoundedCornerShape(12.dp),
                containerColor = ext.surfaceElevated
            ) {
                DropdownMenuItem(
                    text = { Text(if (isPinned) "Unpin" else "Pin", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        onTogglePin()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Move to Project...", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        onMoveToProject()
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (isArchived) "Unarchive" else "Archive", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        onToggleArchive()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Rename", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        onRename(displayTitle)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Copy Formatted", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        onCopyFormatted()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Delete", fontSize = 13.sp, color = ext.danger) },
                    leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp)) },
                    onClick = {
                        menuOpen = false
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDelete(displayTitle)
                    }
                )
            }
        }
    }
}

@Composable
private fun FooterNavPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = if (selected) cs.primaryContainer else cs.surfaceVariant.copy(alpha = 0.7f),
        shape = RoundedCornerShape(9.dp),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
