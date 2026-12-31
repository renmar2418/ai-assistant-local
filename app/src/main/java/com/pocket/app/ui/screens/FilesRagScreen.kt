package com.pocket.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocket.app.ui.MainUiState
import com.pocket.app.ui.MainViewModel
import androidx.compose.foundation.clickable
import com.pocket.app.ui.components.ClipboardFormatter
import com.pocket.app.ui.components.EnhancedFileViewerSheet
import com.pocket.app.ui.designsystem.StudioBorders
import java.io.File
import com.pocket.app.ui.designsystem.StudioCard
import com.pocket.app.ui.designsystem.StudioRadii
import com.pocket.app.ui.designsystem.StudioSectionHeader
import com.pocket.app.ui.designsystem.StudioSpacing
import com.pocket.app.ui.theme.LocalAgentColors

@Composable
fun FilesRagScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var ragQuery by remember { mutableStateOf("") }
    var targetCollection by remember { mutableStateOf("default") }
    var showCreateFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("notes.md") }
    var newFileBody by remember { mutableStateOf("") }
    var fileTreeFilter by remember { mutableStateOf("") }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var browsePocketRoot by remember { mutableStateOf(false) }
    var pocketSubPath by remember { mutableStateOf(".") }

    previewFile?.let { f ->
        EnhancedFileViewerSheet(
            file = f,
            onCopyText = { text -> ClipboardFormatter.copyRawCode(ctx, f.name, text) },
            onDismiss = { previewFile = null }
        )
    }

    // Refresh All Files Access & SAF permissions automatically when returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshAllState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addSafFolder(uri)
    }

    val activeEntries = remember(state.workspaceEntries, browsePocketRoot, pocketSubPath) {
        if (browsePocketRoot) vm.listPocketEntries(pocketSubPath) else state.workspaceEntries
    }
    val filteredEntries = remember(activeEntries, fileTreeFilter) {
        val q = fileTreeFilter.trim().lowercase()
        if (q.isEmpty()) activeEntries
        else activeEntries.filter { it.name.lowercase().contains(q) || it.path.lowercase().contains(q) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(cs.background),
        contentPadding = PaddingValues(StudioSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Files & Smart Memory (RAG)", style = MaterialTheme.typography.titleLarge, color = cs.onBackground)
            Text("Share specific folders safely by default, or enable optional All Files Access.", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }

        // Permissions Card
        item {
            StudioCard {
                StudioSectionHeader(title = "Storage Permissions")
                Row(horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                    Button(
                        onClick = { safLauncher.launch(null) },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(StudioSpacing.xs))
                        Text("Allow a Folder", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { showCreateFile = true }, shape = RoundedCornerShape(StudioRadii.md), modifier = Modifier.weight(1f)) {
                        Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null, tint = ext.success, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(StudioSpacing.xs))
                        Text("New File", color = ext.success, fontSize = 12.sp)
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("All Files Access (Optional)", fontSize = 13.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
                        Text(
                            if (state.allFilesPermissionGranted) "OS permission granted" else "Not granted — tap switch to open Settings",
                            fontSize = 11.sp,
                            color = if (state.allFilesPermissionGranted) ext.success else ext.warning
                        )
                    }
                    Switch(
                        checked = state.policy.allFilesAccessEnabled && state.allFilesPermissionGranted,
                        onCheckedChange = { enabled ->
                            if (enabled && !state.allFilesPermissionGranted) {
                                vm.openAllFilesSettings(ctx)
                            } else {
                                vm.updatePolicy { it.copy(allFilesAccessEnabled = enabled) }
                            }
                        }
                    )
                }
            }
        }

        // Granted SAF folders
        if (state.safGrants.isNotEmpty()) {
            item { StudioSectionHeader(title = "Allowed Folders (${state.safGrants.size})") }
            items(state.safGrants, key = { it.uriString }) { grant ->
                Surface(
                    color = cs.surface,
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier.fillMaxWidth().border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.FolderShared, contentDescription = null, tint = ext.success)
                        Spacer(Modifier.width(StudioSpacing.sm))
                        Text(grant.displayName, modifier = Modifier.weight(1f), fontSize = 13.sp, color = cs.onSurface)
                        IconButton(onClick = { vm.removeSafFolder(grant.uriString) }) {
                            Icon(Icons.Default.Close, contentDescription = "Revoke", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Workspace & Pocket Harness (.pocket) Files Browser
        item {
            StudioSectionHeader(
                title = if (browsePocketRoot) {
                    "Pocket Harness (.pocket/$pocketSubPath · ${filteredEntries.size}/${activeEntries.size})"
                } else {
                    "Workspace Files (${filteredEntries.size}/${activeEntries.size})"
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !browsePocketRoot,
                    onClick = { browsePocketRoot = false },
                    label = { Text("Workspace", fontSize = 11.sp) }
                )
                FilterChip(
                    selected = browsePocketRoot,
                    onClick = {
                        browsePocketRoot = true
                        pocketSubPath = "."
                    },
                    label = { Text("Pocket (.pocket)", fontSize = 11.sp) }
                )
                if (browsePocketRoot && pocketSubPath != ".") {
                    AssistChip(
                        onClick = {
                            val parent = pocketSubPath.trim('/').substringBeforeLast('/', "")
                            pocketSubPath = parent.ifBlank { "." }
                        },
                        label = { Text("↑ Up", fontSize = 11.sp) }
                    )
                }
            }
            OutlinedTextField(
                value = fileTreeFilter,
                onValueChange = { fileTreeFilter = it },
                placeholder = { Text("Filter files & folders…", fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = {
                    if (fileTreeFilter.isNotEmpty()) {
                        IconButton(onClick = { fileTreeFilter = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear filter", modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
        }
        items(filteredEntries, key = { "${it.source}:${it.path}" }) { entry ->
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
                    .clickable {
                        if (entry.isDirectory && browsePocketRoot) {
                            pocketSubPath = if (pocketSubPath == ".") entry.name else "$pocketSubPath/${entry.name}"
                        } else if (!entry.isDirectory) {
                            val f = File(entry.path)
                            if (f.exists() && f.isFile) previewFile = f
                        }
                    }
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.isDirectory) ext.warning else cs.primary
                    )
                    Spacer(Modifier.width(StudioSpacing.sm))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.name, fontSize = 13.sp, color = cs.onSurface)
                        Text("${entry.source} · ${if (entry.isDirectory) "dir" else "${entry.sizeBytes}B"}", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    if (!entry.isDirectory) {
                        IconButton(
                            onClick = {
                                val f = File(entry.path)
                                if (f.exists() && f.isFile) previewFile = f
                            }
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = "Preview", tint = cs.primary, modifier = Modifier.size(18.dp))
                        }
                        TextButton(onClick = { vm.ingestWorkspaceFile(entry, targetCollection) }) {
                            Text("Add to Memory", fontSize = 11.sp, color = ext.success)
                        }
                    }
                }
            }
        }

        // Local RAG Knowledge Base & Named Collections (Wave 3)
        item {
            Spacer(Modifier.height(StudioSpacing.xs))
            StudioSectionHeader(title = "Smart File Memory (RAG · ${state.ragDocs.size} docs)")
            OutlinedTextField(
                value = targetCollection,
                onValueChange = { targetCollection = it },
                label = { Text("Collection name for saved docs (e.g. default, work, study)", fontSize = 11.sp) },
                singleLine = true,
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
            val allCollections = remember(state.ragCollections) {
                (listOf("all") + state.ragCollections).distinct()
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                allCollections.forEach { col ->
                    FilterChip(
                        selected = state.selectedRagCollection.equals(col, ignoreCase = true),
                        onClick = { vm.selectRagCollection(col) },
                        label = { Text(if (col == "all") "All Collections" else "@rag:$col", fontSize = 11.sp) }
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                OutlinedTextField(
                    value = ragQuery,
                    onValueChange = { ragQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(StudioRadii.md),
                    placeholder = { Text("Search indexed docs by keywords & meaning...", fontSize = 12.sp) }
                )
                Button(onClick = { vm.searchRag(ragQuery) }, shape = RoundedCornerShape(StudioRadii.md)) { Text("Search", fontSize = 12.sp) }
            }
        }

        items(state.ragSearchResults, key = { it.chunkId }) { hit ->
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier.fillMaxWidth().border(StudioBorders.subtle, cs.tertiary.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(StudioSpacing.xs)) {
                    Text("${hit.docTitle} · RRF=${"%.4f".format(hit.rrfScore)} · Cos=${"%.2f".format(hit.cosineScore)}", fontSize = 11.sp, color = cs.tertiary, fontWeight = FontWeight.Bold)
                    Text(hit.content, fontSize = 12.sp, color = cs.onSurface, maxLines = 4)
                }
            }
        }

        val visibleRagDocs = if (state.selectedRagCollection.equals("all", ignoreCase = true)) {
            state.ragDocs
        } else {
            state.ragDocs.filter { it.collection.equals(state.selectedRagCollection, ignoreCase = true) }
        }
        items(visibleRagDocs, key = { it.docId }) { doc ->
            SwipeDeleteItemContainer(onDelete = { vm.deleteRagDoc(doc.docId) }) {
                Surface(
                    color = cs.surface,
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier.fillMaxWidth().border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(StudioSpacing.sm))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(doc.title, fontSize = 13.sp, color = cs.onSurface)
                            Text("[${doc.collection}] · ${doc.chunkCount} chunks · ${doc.sourceUri}", fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1)
                        }
                        IconButton(onClick = { vm.deleteRagDoc(doc.docId) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = ext.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    if (showCreateFile) {
        AlertDialog(
            onDismissRequest = { showCreateFile = false },
            title = { Text("Create Workspace File") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(StudioSpacing.sm)) {
                    OutlinedTextField(value = newFileName, onValueChange = { newFileName = it }, label = { Text("Filename") }, shape = RoundedCornerShape(StudioRadii.md))
                    OutlinedTextField(value = newFileBody, onValueChange = { newFileBody = it }, label = { Text("Content") }, minLines = 3, shape = RoundedCornerShape(StudioRadii.md))
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.createWorkspaceFile(newFileName, newFileBody)
                    showCreateFile = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showCreateFile = false }) { Text("Cancel") } }
        )
    }
}
