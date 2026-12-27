package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.theme.LocalAgentColors

data class CodeArtifactPreview(
    val title: String,
    val language: String,
    val content: String,
    val isDiff: Boolean = false
)

/**
 * Full-Screen Code & Diff Reader Sheet (v1.4.5 Studio Add-On):
 * Gives mobile developers a distraction-free 2-axis scrollable canvas with line numbers,
 * semantic diff coloring, 1-tap Copy, and 1-tap Save-to-Workspace.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeArtifactReaderSheet(
    artifact: CodeArtifactPreview,
    onCopy: (String) -> Unit,
    onSaveToWorkspace: ((filename: String, content: String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSaveDialog by remember { mutableStateOf(false) }
    var filenameInput by remember(artifact) {
        val extGuess = when (artifact.language.lowercase()) {
            "kotlin", "kt" -> "kt"
            "python", "py" -> "py"
            "javascript", "js" -> "js"
            "typescript", "ts" -> "ts"
            "json" -> "json"
            "xml" -> "xml"
            "bash", "sh", "shell" -> "sh"
            "diff" -> "patch"
            "markdown", "md" -> "md"
            else -> "txt"
        }
        val base = artifact.title.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_').ifBlank { "snippet" }
        mutableStateOf(if (base.contains('.')) base else "$base.$extGuess")
    }
    val lines = remember(artifact.content) { artifact.content.lines() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = artifact.title.ifBlank { artifact.language.ifBlank { "Code Reader" } },
                subtitle = "${artifact.language.ifBlank { if (artifact.isDiff) "diff" else "text" }} · ${lines.size} lines",
                icon = Icons.Default.Code,
                onDismiss = onDismiss
            )

            // Action strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCopy(artifact.content)
                    },
                    shape = RoundedCornerShape(StudioRadii.sm),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy All", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (onSaveToWorkspace != null) {
                    OutlinedButton(
                        onClick = { showSaveDialog = true },
                        shape = RoundedCornerShape(StudioRadii.sm),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save File", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Spacious virtualized 2-axis scrollable code canvas with non-selectable line numbers
            val horizScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .background(ext.codeBg, RoundedCornerShape(StudioRadii.md))
                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
            ) {
                SelectionContainer {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 10.dp)
                    ) {
                        itemsIndexed(lines, key = { idx, _ -> idx }) { idx, line ->
                            val (bg, fg) = if (artifact.isDiff) {
                                when {
                                    line.startsWith("+++") || line.startsWith("---") -> Color.Transparent to cs.onSurfaceVariant
                                    line.startsWith("@@") -> cs.primary.copy(alpha = 0.14f) to cs.primary
                                    line.startsWith("+") -> ext.success.copy(alpha = 0.16f) to ext.success
                                    line.startsWith("-") -> ext.danger.copy(alpha = 0.16f) to ext.danger
                                    else -> Color.Transparent to cs.onSurface.copy(alpha = 0.88f)
                                }
                            } else {
                                Color.Transparent to cs.onSurface.copy(alpha = 0.92f)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(bg)
                                    .horizontalScroll(horizScroll)
                                    .padding(horizontal = 10.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                DisableSelection {
                                    Text(
                                        text = "${idx + 1}".padStart(3, ' '),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        lineHeight = 18.sp,
                                        color = cs.onSurfaceVariant.copy(alpha = 0.68f),
                                        modifier = Modifier.padding(end = 12.dp)
                                    )
                                }
                                Text(
                                    text = line.ifEmpty { " " },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    color = fg
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showSaveDialog && onSaveToWorkspace != null) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save to Workspace") },
            text = {
                OutlinedTextField(
                    value = filenameInput,
                    onValueChange = { filenameInput = it },
                    label = { Text("Relative file path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val clean = filenameInput.trim()
                    if (clean.isNotEmpty()) {
                        onSaveToWorkspace(clean, artifact.content)
                        showSaveDialog = false
                        onDismiss()
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") }
            }
        )
    }
}
