package com.localagent.app.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.ui.components.*
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioPulsingDot
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors

fun overlayForToolName(toolName: String): InChatOverlayTool? = when {
    toolName == "write_artifact" || toolName == "read_artifact" || toolName == "delegate_subagent" || toolName == "schedule_task" -> InChatOverlayTool.AUXILIARY
    toolName.startsWith("terminal") || toolName.startsWith("termux") || toolName == "code_exec" -> InChatOverlayTool.TERMINAL
    toolName.startsWith("browser") || toolName.startsWith("web_") || toolName == "deep_research" -> InChatOverlayTool.BROWSER
    toolName.startsWith("file_") || toolName.startsWith("rag_") -> InChatOverlayTool.FILES
    else -> null
}

/**
 * Calm Editorial Activity Group Pill (v1.4.5):
 * Auto-collapses completed Thought + Tool steps into one serene hairline pill, surfacing diffs & plans cleanly.
 */
@Composable
fun TurnActivityGroupCard(
    group: TimelineEntry.ActivityGroup,
    onCopy: (String) -> Unit,
    onExpandCode: ((CodeArtifactPreview) -> Unit)? = null,
    onOpenOverlay: (InChatOverlayTool, String?) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var expanded by remember(group.key) { mutableStateOf(group.unresolvedError) }
    val uniqueTools = remember(group.steps) {
        group.steps.filter { it.role == ChatRole.TOOL }.mapNotNull { it.toolName }.distinct()
    }
    val overlayShortcuts = remember(uniqueTools) {
        uniqueTools.mapNotNull { overlayForToolName(it) }.distinct()
    }
    val recoveredSuffix = if (group.recoveredErrorCount > 0 && !group.unresolvedError) {
        " (${group.recoveredErrorCount} recovered)"
    } else ""
    val stepLabel = if (group.toolCount > 0) {
        "${group.toolCount} step${if (group.toolCount == 1) "" else "s"}$recoveredSuffix"
    } else {
        "${group.steps.size} thought${if (group.steps.size == 1) "" else "s"}"
    }
    val durLabel = if (group.totalDurationMs > 0L) "${"%.1f".format(group.totalDurationMs / 1000.0)}s · " else ""
    val perfLabel = if (group.lastPerfSummary.isNotBlank()) " · ${group.lastPerfSummary}" else ""

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = if (group.unresolvedError) ext.danger.copy(alpha = 0.08f) else cs.surface,
            shape = RoundedCornerShape(StudioRadii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    StudioBorders.hairline,
                    if (group.unresolvedError) ext.danger.copy(alpha = 0.45f) else ext.hairline,
                    RoundedCornerShape(StudioRadii.md)
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        if (group.unresolvedError) Icons.Default.ErrorOutline else Icons.Default.CheckCircleOutline,
                        contentDescription = null,
                        tint = if (group.unresolvedError) ext.danger else cs.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        "Worked $durLabel$stepLabel$perfLabel",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    overlayShortcuts.take(2).forEach { ov ->
                        Surface(
                            color = cs.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(8.dp))
                                .clickable { onOpenOverlay(ov, null) }
                        ) {
                            Text(
                                ov.label.substringBefore(' '),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }

                if (!expanded && uniqueTools.isNotEmpty()) {
                    Text(
                        uniqueTools.joinToString(" → "),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                AnimatedVisibility(visible = expanded) {
                    Column(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        group.steps.forEach { step ->
                            if (step.role == ChatRole.TOOL) {
                                InlineToolStepRow(step = step, onOpenOverlay = onOpenOverlay)
                            } else if (step.thinking.isNotBlank()) {
                                Surface(
                                    color = cs.surfaceVariant.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(StudioRadii.sm),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    SelectionContainer {
                                        Text(
                                            step.thinking,
                                            fontSize = 11.5.sp,
                                            lineHeight = 17.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        group.diffs.forEach { (toolName, diff) ->
            UnifiedDiffCard(diffText = diff, title = "Diff · $toolName", onCopy = onCopy, onExpand = onExpandCode)
        }
        group.latestPlan?.let { plan ->
            PlanChecklistCard(plan = plan, expanded = true, onToggle = {})
        }
    }
}

@Composable
fun InlineToolStepRow(
    step: ChatMessage,
    onOpenOverlay: (InChatOverlayTool, String?) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val toolName = step.toolName ?: "tool"
    val overlay = overlayForToolName(toolName)
    var showOut by remember(step.id) { mutableStateOf(!step.toolSuccess) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showOut = !showOut },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                toolName,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (step.toolSuccess) cs.primary else ext.danger,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (step.toolSuccess) "OK ${step.durationMs}ms" else "ERR",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (step.toolSuccess) ext.success else ext.danger
            )
            if (overlay != null) {
                Text(
                    "Open",
                    fontSize = 10.sp,
                    color = ext.linkAccent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { onOpenOverlay(overlay, null) }
                )
            }
        }
        AnimatedVisibility(visible = showOut && step.content.isNotBlank()) {
            Surface(color = ext.codeBg, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        step.content.take(1600),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun ThoughtAccordionCard(
    thinking: String,
    durationMs: Long,
    perfSummary: String,
    live: Boolean
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var expanded by remember(live) { mutableStateOf(live) }
    val timeLabel = when {
        live -> "Thinking…"
        durationMs > 0L -> "Thought for ${"%.1f".format(durationMs / 1000.0)}s"
        else -> "Thought"
    }
    val perfLabel = if (perfSummary.isNotBlank()) " · $perfSummary" else ""

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(StudioRadii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = thinking.isNotBlank()) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (live) {
                    StudioPulsingDot(color = cs.primary, size = 7.dp)
                } else {
                    Icon(Icons.Default.Psychology, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    "$timeLabel$perfLabel",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (thinking.isNotBlank()) {
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            AnimatedVisibility(visible = expanded && thinking.isNotBlank()) {
                SelectionContainer {
                    Text(
                        thinking,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

/**
 * Editorial Assistant Reply (v1.4.5):
 * Generous 15sp/23sp reading typography, clickable Sources, Full-Screen Code Expand,
 * 1-tap Read-Aloud TTS toggle, Copy, Retry, and Rewind with subtle haptics.
 */
@Composable
fun EditorialAssistantMessage(
    content: String,
    label: String,
    isStreaming: Boolean,
    isSpeaking: Boolean = false,
    isBookmarked: Boolean = false,
    clickToLoadExternalImages: Boolean = true,
    sources: List<SourceCitation> = emptyList(),
    onCopy: (String) -> Unit,
    onCopyCode: ((String) -> Unit)? = null,
    onOpenUrl: ((String) -> Unit)? = null,
    onExpandCode: ((CodeArtifactPreview) -> Unit)? = null,
    onToggleSpeak: (() -> Unit)? = null,
    onToggleBookmark: (() -> Unit)? = null,
    onQuote: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onRewind: (() -> Unit)? = null,
    onFork: (() -> Unit)? = null,
    onToggleAutomation: ((String, Boolean) -> Unit)? = null,
    onRunAutomationNow: ((String) -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000L)
            copied = false
        }
    }

    val swipeModifier = if (!isStreaming && onQuote != null) {
        Modifier.pointerInput(content) {
            var totalDrag = 0f
            detectHorizontalDragGestures(
                onDragEnd = {
                    if (totalDrag < -90f) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onQuote()
                    }
                    totalDrag = 0f
                },
                onDragCancel = { totalDrag = 0f },
                onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount }
            )
        }
    } else Modifier

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(swipeModifier),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (isStreaming) {
                StudioPulsingDot(color = cs.primary, size = 7.dp)
            } else {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(13.dp))
            }
            Text(
                label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant
            )
        }

        MarkdownRenderer(
            markdown = content,
            onCopy = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                (onCopyCode ?: onCopy)(it)
            },
            onCopyTable = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCopy(it)
            },
            onOpenUrl = onOpenUrl,
            onExpandCode = onExpandCode,
            clickToLoadExternalImages = clickToLoadExternalImages,
            onToggleAutomation = onToggleAutomation,
            onRunAutomationNow = onRunAutomationNow,
            textColor = if (isStreaming && content == "Thinking...") cs.onSurfaceVariant else cs.onBackground
        )

        if (!isStreaming && sources.isNotEmpty() && onOpenUrl != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Sources", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant)
                sources.forEach { src ->
                    Surface(
                        color = cs.surface,
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
                            .clickable { onOpenUrl(src.url) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = ext.linkAccent, modifier = Modifier.size(11.dp))
                            Text(src.domain, fontSize = 10.5.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        if (!isStreaming && content.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCopy(content)
                            copied = true
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy response",
                        tint = if (copied) ext.success else cs.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        if (copied) "Copied" else "Copy",
                        fontSize = 11.sp,
                        color = if (copied) ext.success else cs.onSurfaceVariant
                    )
                }

                if (onToggleSpeak != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleSpeak()
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            if (isSpeaking) Icons.Default.StopCircle else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (isSpeaking) "Stop reading" else "Read aloud",
                            tint = if (isSpeaking) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            if (isSpeaking) "Stop" else "Read",
                            fontSize = 11.sp,
                            color = if (isSpeaking) cs.primary else cs.onSurfaceVariant
                        )
                    }
                }

                if (onQuote != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onQuote()
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.FormatQuote, contentDescription = "Quote", tint = cs.onSurfaceVariant, modifier = Modifier.size(14.dp))
                        Text("Quote", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }

                if (onToggleBookmark != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleBookmark()
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark message",
                            tint = if (isBookmarked) ext.warning else cs.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            if (isBookmarked) "Saved" else "Star",
                            fontSize = 11.sp,
                            color = if (isBookmarked) ext.warning else cs.onSurfaceVariant
                        )
                    }
                }

                if (onRetry != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRetry() }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Retry", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        Text("Retry", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }

                if (onRewind != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRewind() }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Rewind", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        Text("Rewind", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }

                if (onFork != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onFork()
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.CallSplit, contentDescription = "Fork from here", tint = cs.onSurfaceVariant, modifier = Modifier.size(13.dp))
                        Text("Fork", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/**
 * Antigravity v2.43.0 Ephemeral `/btw` Side Question Card rendered above the chat composer
 * without polluting canonical conversation history or active plans.
 */
@Composable
fun EphemeralSideQuestionCard(
    sideQuestion: com.localagent.app.core.model.SideQuestionTurn,
    onPromoteToChat: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.72f),
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .border(StudioBorders.subtle, cs.tertiary.copy(alpha = 0.55f), RoundedCornerShape(StudioRadii.card))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.QuestionAnswer, contentDescription = null, tint = cs.tertiary, modifier = Modifier.size(15.dp))
                Text(
                    "Side Question (/btw) · Not added to history",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.tertiary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss /btw", modifier = Modifier.size(15.dp))
                }
            }
            Text(
                sideQuestion.question,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface
            )
            when {
                sideQuestion.isLoading -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Answering side question…", fontSize = 12.sp, color = cs.onSurfaceVariant)
                    }
                }
                !sideQuestion.error.isNullOrBlank() -> {
                    Text(sideQuestion.error, fontSize = 12.sp, color = ext.danger)
                }
                else -> {
                    SelectionContainer {
                        Text(
                            sideQuestion.answer,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = cs.onSurface
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { onCopy(sideQuestion.answer) }) {
                            Text("Copy", fontSize = 11.sp)
                        }
                        TextButton(onClick = onPromoteToChat) {
                            Text("Promote to Chat", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
                        }
                    }
                }
            }
        }
    }
}
