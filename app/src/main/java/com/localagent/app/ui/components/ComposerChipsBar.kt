package com.localagent.app.ui.components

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.ContextPinType
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.MediaAttachment
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.RagDocumentRecord
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.core.tools.UnifiedFileEntry
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Removable Antigravity / Cursor-style chip bar rendered inside the top of the floating composer card:
 * displays stacked `/skills` (`/grill-me` + `/plan`), `@models`, and `@context` pins (`@file`, `@browser`, `@terminal`, `@url`).
 */
@Composable
fun ComposerChipsBar(
    skills: List<HarnessSkill>,
    models: List<SelectableModelTarget>,
    contextPins: List<ComposerContextPin>,
    attachments: List<MediaAttachment> = emptyList(),
    onRemoveSkill: (HarnessSkill) -> Unit,
    onRemoveModel: (SelectableModelTarget) -> Unit,
    onRemovePin: (ComposerContextPin) -> Unit,
    onRemoveAttachment: (MediaAttachment) -> Unit = {}
) {
    if (skills.isEmpty() && models.isEmpty() && contextPins.isEmpty() && attachments.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    // Warn gently if 2+ @model chips share the exact same cloud profile (may trigger free-tier HTTP 429)
    val sharesSingleCloudKey = remember(models) {
        val cloudProfiles = models.filter { it.providerType == ModelProviderType.OPENAI_COMPATIBLE && it.profileId.isNotBlank() }
        cloudProfiles.size >= 2 && cloudProfiles.map { it.profileId }.distinct().size < cloudProfiles.size
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            skills.forEach { sk ->
                RemovableChipPill(
                    label = "/${sk.command}",
                    icon = Icons.Default.Bolt,
                    tint = cs.primary,
                    bg = cs.primaryContainer.copy(alpha = 0.6f),
                    onRemove = { onRemoveSkill(sk) }
                )
            }
            models.forEach { m ->
                RemovableChipPill(
                    label = "@${m.shortLabel}",
                    icon = Icons.Default.AutoAwesome,
                    tint = ext.success,
                    bg = ext.success.copy(alpha = 0.14f),
                    onRemove = { onRemoveModel(m) }
                )
            }
            contextPins.forEach { pin ->
                val icon = when (pin.type) {
                    ContextPinType.FILE -> Icons.Default.Description
                    ContextPinType.FOLDER -> Icons.Default.Folder
                    ContextPinType.BROWSER -> Icons.Default.Public
                    ContextPinType.TERMINAL -> Icons.Default.Terminal
                    ContextPinType.URL -> Icons.Default.Link
                    ContextPinType.RAG_DOC -> Icons.Default.Book
                    ContextPinType.MEMORY -> Icons.Default.Psychology
                    ContextPinType.CONVERSATION -> Icons.Default.Forum
                    ContextPinType.RULE -> Icons.Default.Gavel
                    ContextPinType.MCP -> Icons.Default.Extension
                }
                RemovableChipPill(
                    label = pin.label,
                    icon = icon,
                    tint = cs.tertiary,
                    bg = cs.tertiaryContainer.copy(alpha = 0.55f),
                    onRemove = { onRemovePin(pin) }
                )
            }
            attachments.forEach { att ->
                RemovableChipPill(
                    label = att.displayName.take(22).ifBlank { "Image" },
                    icon = Icons.Default.Image,
                    tint = cs.secondary,
                    bg = cs.secondaryContainer.copy(alpha = 0.6f),
                    onRemove = { onRemoveAttachment(att) }
                )
            }
        }
        if (sharesSingleCloudKey) {
            Text(
                "Tip: 2+ models share 1 API key — pair different provider keys to avoid 429 rate limits.",
                fontSize = 10.5.sp,
                color = ext.warning,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

@Composable
private fun RemovableChipPill(
    label: String,
    icon: ImageVector,
    tint: Color,
    bg: Color,
    onRemove: () -> Unit
) {
    Surface(
        color = bg,
        shape = RoundedCornerShape(StudioRadii.md),
        modifier = Modifier
            .height(32.dp)
            .border(StudioBorders.hairline, tint.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
    ) {
        Row(
            modifier = Modifier.padding(start = StudioSpacing.sm, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.xs)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            Text(
                label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clickable { onRemove() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Remove $label",
                    tint = tint.copy(alpha = 0.85f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

/**
 * Unified `@` Autocomplete Palette above the composer (Cursor / Cline / Antigravity style):
 * lets users pin `@model`, `@file`, `@folder`, `@browser`, `@terminal`, `@url`, `@rag`, and `@memory`.
 */
@Composable
fun MentionAutocompletePalette(
    query: String,
    models: List<SelectableModelTarget>,
    files: List<UnifiedFileEntry>,
    ragDocs: List<RagDocumentRecord>,
    onPickModel: (SelectableModelTarget) -> Unit,
    onPickContextPin: (ComposerContextPin) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var filterTab by remember { mutableIntStateOf(0) } // 0=All, 1=Models, 2=Files, 3=Live
    var urlInput by remember { mutableStateOf("") }
    var showUrlBox by remember { mutableStateOf(false) }

    val q = query.trim().lowercase()
    val filteredModels = remember(models, q) {
        if (q.isEmpty()) models.take(8)
        else models.filter {
            it.shortLabel.lowercase().contains(q) ||
                it.mentionHandle.lowercase().contains(q) ||
                it.providerBadge.lowercase().contains(q) ||
                it.modelName.lowercase().contains(q)
        }.take(8)
    }
    val filteredFiles = remember(files, q) {
        if (q.isEmpty()) files.take(6)
        else files.filter { it.name.lowercase().contains(q) || it.path.lowercase().contains(q) }.take(6)
    }
    val filteredRag = remember(ragDocs, q) {
        if (q.isEmpty()) ragDocs.take(4)
        else ragDocs.filter { it.title.lowercase().contains(q) }.take(4)
    }

    val liveItems = remember(q) {
        listOf(
            ComposerContextPin("browser", ContextPinType.BROWSER, "@browser", "browser") to "Pin current Live Browser webpage text",
            ComposerContextPin("terminal", ContextPinType.TERMINAL, "@terminal", "terminal") to "Pin recent built-in CLI output & errors",
            ComposerContextPin("memory", ContextPinType.MEMORY, "@memory", "memory") to "Pin AGENTS.md, CLAUDE.md & Auto-Memory",
            ComposerContextPin("rule-agents", ContextPinType.RULE, "@rule:AGENTS.md", "AGENTS.md") to "Pin workspace rule (AGENTS.md / CLAUDE.md / .rules)",
            ComposerContextPin("mcp-local", ContextPinType.MCP, "@mcp:local", "local") to "Pin connected MCP tools, resources & prompts",
            ComposerContextPin("folder-root", ContextPinType.FOLDER, "@folder:workspace", ".") to "Pin workspace directory listing"
        ).filter { (pin, desc) ->
            q.isEmpty() || pin.label.lowercase().contains(q) || desc.lowercase().contains(q)
        }
    }

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StudioSpacing.md, vertical = StudioSpacing.xs)
            .border(StudioBorders.subtle, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(StudioRadii.card))
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 310.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = StudioSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(StudioSpacing.xs)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "@ Mention Models & Context",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = cs.primary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "Close",
                    fontSize = 11.sp,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.clickable { onDismiss() }
                )
            }

            // Category filter pills (Hick's Law: 4 focused buckets)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("All", "Models (${filteredModels.size})", "Files (${filteredFiles.size})", "Live & URL").forEachIndexed { idx, label ->
                    FilterChip(
                        selected = filterTab == idx,
                        onClick = { filterTab = idx },
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }

            // Models section
            if ((filterTab == 0 || filterTab == 1) && filteredModels.isNotEmpty()) {
                Text(
                    "API & LOCAL MODELS (1 = override, 2+ = parallel compare)",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                filteredModels.take(if (filterTab == 1) 8 else 4).forEach { target ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPickModel(target) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ext.success, modifier = Modifier.size(15.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "@${target.shortLabel}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${target.providerBadge} · ${target.modelName}",
                                fontSize = 10.5.sp,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (target.isActive) {
                            Text("Active", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = ext.success)
                        }
                    }
                }
            }

            // Live context & @url section
            if (filterTab == 0 || filterTab == 3) {
                if (liveItems.isNotEmpty()) {
                    Text(
                        "LIVE CONTEXT PINS",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                    )
                    liveItems.take(if (filterTab == 3) 4 else 2).forEach { (pin, desc) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPickContextPin(pin) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                when (pin.type) {
                                    ContextPinType.BROWSER -> Icons.Default.Public
                                    ContextPinType.TERMINAL -> Icons.Default.Terminal
                                    ContextPinType.MEMORY -> Icons.Default.Psychology
                                    else -> Icons.Default.Folder
                                },
                                contentDescription = null,
                                tint = cs.tertiary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(pin.label, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
                            Text(desc, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }

                // Inline @url pin helper
                if (filterTab == 3 || q.startsWith("url") || q.startsWith("http")) {
                    if (!showUrlBox && !q.startsWith("http")) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showUrlBox = true }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Link, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(15.dp))
                            Text("@url", fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
                            Text("Fetch & pin any webpage URL (with Jina 418 fallback)", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = urlInput,
                                onValueChange = { urlInput = it },
                                placeholder = { Text("https://example.com/page", fontSize = 11.5.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    val clean = urlInput.trim()
                                    if (clean.isNotBlank()) {
                                        val label = "@url:${clean.removePrefix("https://").removePrefix("http://").take(22)}"
                                        onPickContextPin(ComposerContextPin("url-$clean", ContextPinType.URL, label, clean))
                                        urlInput = ""
                                        showUrlBox = false
                                    }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) { Text("Pin", fontSize = 11.5.sp) }
                        }
                    }
                }
            }

            // Files & RAG section
            if ((filterTab == 0 || filterTab == 2) && (filteredFiles.isNotEmpty() || filteredRag.isNotEmpty())) {
                Text(
                    "WORKSPACE FILES & RAG",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                )
                filteredFiles.take(if (filterTab == 2) 6 else 3).forEach { entry ->
                    val type = if (entry.isDirectory) ContextPinType.FOLDER else ContextPinType.FILE
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onPickContextPin(
                                    ComposerContextPin(
                                        id = "${type.name}-${entry.path}",
                                        type = type,
                                        label = "@${entry.name}",
                                        value = entry.path
                                    )
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            entry.name,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(entry.path, fontSize = 10.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                filteredRag.take(if (filterTab == 2) 4 else 2).forEach { doc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onPickContextPin(
                                    ComposerContextPin(
                                        id = "rag-${doc.docId}",
                                        type = ContextPinType.RAG_DOC,
                                        label = "@rag:${doc.title.take(18)}",
                                        value = doc.title
                                    )
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Book, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(15.dp))
                        Text("@rag:${doc.title}", fontSize = 12.sp, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("${doc.chunkCount} chunks", fontSize = 10.sp, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
