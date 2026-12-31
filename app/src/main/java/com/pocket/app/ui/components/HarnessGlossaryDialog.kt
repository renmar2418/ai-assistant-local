package com.pocket.app.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocket.app.ui.designsystem.StudioBorders
import com.pocket.app.ui.designsystem.StudioRadii
import com.pocket.app.ui.theme.LocalAgentColors

data class HarnessGlossaryEntry(
    val plainTitle: String,
    val technicalTerm: String,
    val summary: String
)

object HarnessGlossary {
    const val MOBILE_HARNESS_OVERVIEW =
        "Pocket is a universal AI harness on mobile—it lets any cloud or LAN/self-hosted AI model chat, search your files, browse the web, run commands, and complete multi-step tasks autonomously, right from your phone."

    val entries: List<HarnessGlossaryEntry> = listOf(
        HarnessGlossaryEntry(
            plainTitle = "AI Harness",
            technicalTerm = "Agent Runtime & Guardrails",
            summary = "The control layer around an AI model that connects it to real tools (files, browser, terminal, memory) with safety checks so it can finish multi-step work."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Cloud & LAN AI Models",
            technicalTerm = "Cloud APIs / Ollama / LM Studio",
            summary = "Connect fast cloud API providers or your own desktop/LAN model server—keeping your phone light and fast without heavy on-device model weights."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Smart File Memory",
            technicalTerm = "Hybrid RAG (FTS + Vector)",
            summary = "Indexes your documents so the AI can search by both exact words and meaning for accurate, grounded answers."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Safety Levels",
            technicalTerm = "Request Review / Balanced / Full Access",
            summary = "Controls which actions run automatically and which ask for your tap-to-approve permission first."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Tool Plugins",
            technicalTerm = "MCP (Model Context Protocol)",
            summary = "Standard plugin connectors that add extra tools and data sources to your assistant."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Helper AIs & Safe Drafts",
            technicalTerm = "Subagents & Worktrees",
            summary = "Splits complex work across helper agents and tests edits in isolated draft copies so you can inspect diffs before merging."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Auto Double-Check",
            technicalTerm = "Read-Only Diff Critic Gate",
            summary = "Runs a second read-only AI review over edited files to catch mistakes before finishing a task."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Auto-Summarize Long Chats",
            technicalTerm = "Sticky Auto-Compaction",
            summary = "Automatically condenses older chat turns when memory fills up so long conversations stay fast and accurate."
        ),
        HarnessGlossaryEntry(
            plainTitle = "Safe Folder Access",
            technicalTerm = "Android SAF (OpenDocumentTree)",
            summary = "Lets you share only specific folders with the AI instead of opening up your whole device storage."
        )
    )
}

@Composable
fun HarnessGlossaryDialog(
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.AutoMirrored.Filled.HelpOutline,
                contentDescription = null,
                tint = cs.primary
            )
        },
        title = {
            Text(
                "Mobile AI Harness Guide",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    HarnessGlossary.MOBILE_HARNESS_OVERVIEW,
                    fontSize = 12.sp,
                    color = cs.onSurface
                )
                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                HarnessGlossary.entries.forEach { item ->
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(StudioRadii.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    item.plainTitle,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface
                                )
                                Text(
                                    "(${item.technicalTerm})",
                                    fontSize = 11.sp,
                                    color = cs.primary
                                )
                            }
                            Text(
                                item.summary,
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it")
            }
        }
    )
}
