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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.theme.*

@Composable
fun FilesRagScreen(state: MainUiState, vm: MainViewModel) {
    val ctx = LocalContext.current
    var ragQuery by remember { mutableStateOf("") }
    var showCreateFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("notes.md") }
    var newFileBody by remember { mutableStateOf("") }

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addSafFolder(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BgDeep),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Files & Local RAG", style = MaterialTheme.typography.titleLarge)
            Text("Least-privilege SAF folder grants by default, plus optional All Files Access.", fontSize = 12.sp, color = TextSecondary)
        }

        // Permissions Card
        item {
            Card(colors = CardDefaults.cardColors(containerColor = BgCard), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Storage Permissions", style = MaterialTheme.typography.titleMedium, color = AccentCyan)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { safLauncher.launch(null) },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, tint = Color(0xFF04131A), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Grant SAF Folder", color = Color(0xFF04131A), fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { showCreateFile = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New File", color = AccentEmerald, fontSize = 12.sp)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("All Files Access (Optional)", fontSize = 13.sp, color = TextPrimary, fontWeight = FontWeight.Medium)
                            Text(
                                if (state.allFilesPermissionGranted) "OS permission granted" else "Not granted — tap button to allow in Settings",
                                fontSize = 11.sp,
                                color = if (state.allFilesPermissionGranted) AccentEmerald else AccentAmber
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
            item { Text("Authorized SAF Folders", style = MaterialTheme.typography.titleMedium) }
            items(state.safGrants, key = { it.uriString }) { grant ->
                Surface(
                    color = BgCard,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.FolderShared, contentDescription = null, tint = AccentEmerald)
                        Spacer(Modifier.width(8.dp))
                        Text(grant.displayName, modifier = Modifier.weight(1f), fontSize = 13.sp, color = TextPrimary)
                        IconButton(onClick = { vm.removeSafFolder(grant.uriString) }) {
                            Icon(Icons.Default.Close, contentDescription = "Revoke", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Workspace Files
        item { Text("Workspace Files (${state.workspaceEntries.size})", style = MaterialTheme.typography.titleMedium) }
        items(state.workspaceEntries) { entry ->
            Surface(
                color = BgCard,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.isDirectory) AccentAmber else AccentCyan
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.name, fontSize = 13.sp, color = TextPrimary)
                        Text("${entry.source} · ${if (entry.isDirectory) "dir" else "${entry.sizeBytes}B"}", fontSize = 11.sp, color = TextSecondary)
                    }
                    if (!entry.isDirectory) {
                        TextButton(onClick = { vm.ingestWorkspaceFile(entry) }) {
                            Text("Index RAG", fontSize = 11.sp, color = AccentEmerald)
                        }
                    }
                }
            }
        }

        // Local RAG Knowledge Base & Hybrid Search
        item {
            Spacer(Modifier.height(4.dp))
            Text("Local RAG Knowledge Base (${state.ragDocs.size} docs)", style = MaterialTheme.typography.titleMedium, color = AccentIndigo)
            Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ragQuery,
                    onValueChange = { ragQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Test hybrid BM25 + vector search...", fontSize = 12.sp) }
                )
                Button(onClick = { vm.searchRag(ragQuery) }) { Text("Search", fontSize = 12.sp) }
            }
        }

        items(state.ragSearchResults, key = { it.chunkId }) { hit ->
            Surface(color = BgSurface, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().border(1.dp, AccentIndigo.copy(alpha = 0.5f), RoundedCornerShape(10.dp))) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${hit.docTitle} · RRF=${"%.4f".format(hit.rrfScore)} · Cos=${"%.2f".format(hit.cosineScore)}", fontSize = 11.sp, color = AccentIndigo, fontWeight = FontWeight.Bold)
                    Text(hit.content, fontSize = 12.sp, color = TextPrimary, maxLines = 4)
                }
            }
        }

        items(state.ragDocs, key = { it.docId }) { doc ->
            Surface(color = BgCard, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = AccentIndigo, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(doc.title, fontSize = 13.sp, color = TextPrimary)
                        Text("${doc.chunkCount} chunks · ${doc.sourceUri}", fontSize = 11.sp, color = TextSecondary, maxLines = 1)
                    }
                    IconButton(onClick = { vm.deleteRagDoc(doc.docId) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = AccentRed, modifier = Modifier.size(18.dp))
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
