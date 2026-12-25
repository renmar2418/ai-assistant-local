package com.localagent.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.LocalAgentColors

@Composable
fun FilesRagScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    var ragQuery by remember { mutableStateOf("") }
    var showCreateFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("notes.md") }
    var newFileBody by remember { mutableStateOf("") }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addSafFolder(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(cs.background),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Files & Local RAG", style = MaterialTheme.typography.titleLarge, color = cs.onBackground)
            Text("Least-privilege SAF folder grants by default, plus optional All Files Access.", fontSize = 12.sp, color = cs.onSurfaceVariant)
        }

        // Permissions Card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = cs.surface), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(14.dp))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Storage Permissions", style = MaterialTheme.typography.titleMedium, color = cs.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { safLauncher.launch(null) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Grant SAF Folder", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { showCreateFile = true }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null, tint = ext.success, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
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
        }

        // Granted SAF folders
        if (state.safGrants.isNotEmpty()) {
            item { Text("Authorized SAF Folders", style = MaterialTheme.typography.titleMedium, color = cs.onBackground) }
            items(state.safGrants, key = { it.uriString }) { grant ->
                Surface(
                    color = cs.surface,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.FolderShared, contentDescription = null, tint = ext.success)
                        Spacer(Modifier.width(8.dp))
                        Text(grant.displayName, modifier = Modifier.weight(1f), fontSize = 13.sp, color = cs.onSurface)
                        IconButton(onClick = { vm.removeSafFolder(grant.uriString) }) {
                            Icon(Icons.Default.Close, contentDescription = "Revoke", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Workspace Files
        item { Text("Workspace Files (${state.workspaceEntries.size})", style = MaterialTheme.typography.titleMedium, color = cs.onBackground) }
        items(state.workspaceEntries) { entry ->
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.isDirectory) ext.warning else cs.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.name, fontSize = 13.sp, color = cs.onSurface)
                        Text("${entry.source} · ${if (entry.isDirectory) "dir" else "${entry.sizeBytes}B"}", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    if (!entry.isDirectory) {
                        TextButton(onClick = { vm.ingestWorkspaceFile(entry) }) {
                            Text("Index RAG", fontSize = 11.sp, color = ext.success)
                        }
                    }
                }
            }
        }

        // Local RAG Knowledge Base & Hybrid Search
        item {
            Spacer(Modifier.height(4.dp))
            Text("Local RAG Knowledge Base (${state.ragDocs.size} docs)", style = MaterialTheme.typography.titleMedium, color = cs.tertiary)
            Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ragQuery,
                    onValueChange = { ragQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    placeholder = { Text("Test hybrid BM25 + vector search...", fontSize = 12.sp) }
                )
                Button(onClick = { vm.searchRag(ragQuery) }, shape = RoundedCornerShape(12.dp)) { Text("Search", fontSize = 12.sp) }
            }
        }

        items(state.ragSearchResults, key = { it.chunkId }) { hit ->
            Surface(color = cs.surface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().border(1.dp, cs.tertiary.copy(alpha = 0.45f), RoundedCornerShape(12.dp))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${hit.docTitle} · RRF=${"%.4f".format(hit.rrfScore)} · Cos=${"%.2f".format(hit.cosineScore)}", fontSize = 11.sp, color = cs.tertiary, fontWeight = FontWeight.Bold)
                    Text(hit.content, fontSize = 12.sp, color = cs.onSurface, maxLines = 4)
                }
            }
        }

        items(state.ragDocs, key = { it.docId }) { doc ->
            Surface(color = cs.surface, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(doc.title, fontSize = 13.sp, color = cs.onSurface)
                        Text("${doc.chunkCount} chunks · ${doc.sourceUri}", fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1)
                    }
                    IconButton(onClick = { vm.deleteRagDoc(doc.docId) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = ext.danger, modifier = Modifier.size(18.dp))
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newFileName, onValueChange = { newFileName = it }, label = { Text("Filename") })
                    OutlinedTextField(value = newFileBody, onValueChange = { newFileBody = it }, label = { Text("Content") }, minLines = 3)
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
