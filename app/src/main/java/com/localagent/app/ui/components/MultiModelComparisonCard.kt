package com.localagent.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Tabbed Multi-Model Comparison Card rendered when 2+ `@model` chips execute in parallel:
 * - Pill tabs per model with provider badge, latency, and status dot
 * - Optional Thought accordion + full highlightable Markdown body
 * - 1-tap `Keep This Answer` button pinning the preferred model's output as canonical chat history
 */
@Composable
fun MultiModelComparisonCard(
    message: ChatMessage,
    onSelectVariant: (Int) -> Unit,
    onCopy: (String) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val variants = message.modelVariants
    if (variants.isEmpty()) return

    var activeIdx by remember(message.id, message.selectedVariantIndex) {
        mutableIntStateOf(message.selectedVariantIndex.coerceIn(0, variants.lastIndex))
    }
    var thoughtExpanded by remember(message.id, activeIdx) { mutableStateOf(false) }
    val current = variants[activeIdx]
    val isCanonical = activeIdx == message.selectedVariantIndex

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Filled.CompareArrows, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                Text(
                    "Multi-Model Comparison (${variants.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.primary,
                    modifier = Modifier.weight(1f)
                )
                if (isCanonical) {
                    Text("Kept", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = ext.success)
                }
            }

            // Horizontal Model Selector Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                variants.forEachIndexed { idx, v ->
                    val selected = idx == activeIdx
                    val dotColor = if (v.isError) ext.danger else ext.success
                    val dur = if (v.durationMs > 0L) " · ${"%.1f".format(v.durationMs / 1000.0)}s" else ""
                    Surface(
                        color = if (selected) cs.primaryContainer else cs.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .border(
                                if (selected) 1.dp else 0.6.dp,
                                if (selected) cs.primary else ext.hairline,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable { activeIdx = idx }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                            Column {
                                Text(
                                    v.modelLabel,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${v.providerBadge}$dur",
                                    fontSize = 9.5.sp,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            // Optional Thought Accordion for selected variant
            if (current.thinking.isNotBlank()) {
                Surface(
                    color = cs.surfaceVariant.copy(alpha = 0.4f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { thoughtExpanded = !thoughtExpanded }
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Psychology, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "Thought · ${current.perfSummary.ifBlank { "${current.durationMs}ms" }}",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (thoughtExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        AnimatedVisibility(visible = thoughtExpanded) {
                            SelectionContainer {
                                Text(
                                    current.thinking,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Selected Model Markdown Body
            if (current.isError) {
                Text(current.content, fontSize = 12.5.sp, color = ext.danger)
            } else {
                MarkdownRenderer(
                    markdown = current.content,
                    onCopy = onCopy,
                    onOpenUrl = onOpenUrl
                )
            }

            // Footer Actions: Keep This Answer + Copy + Perf
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isCanonical && !current.isError) {
                    FilledTonalButton(
                        onClick = { onSelectVariant(activeIdx) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Keep This Answer", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                TextButton(
                    onClick = { onCopy(current.content) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy", fontSize = 11.sp)
                }
                Spacer(Modifier.weight(1f))
                if (current.perfSummary.isNotBlank()) {
                    Text(current.perfSummary, fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}
