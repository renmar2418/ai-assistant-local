package com.localagent.app.ui.screens.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.ExecutionStyle
import com.localagent.app.core.model.MediaAttachment
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.QuotedMessageRef
import com.localagent.app.ui.components.ComposerChipsBar
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Editorial Minimalist Studio Composer Dock (Wave 2 v1.4.7):
 * - Single-inset clean bottom dock (fixes double IME/nav-bar padding)
 * - Balanced 360dp phone layout so Model pill never gets crushed
 * - Inline Quoted-Reply banner (swipe-left on any message to quote)
 * - Long-press Send button for quick Auto / Fast / Plan execution-style picker
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StudioComposerDock(
    inputText: String,
    onInputChange: (String) -> Unit,
    composerSkills: List<HarnessSkill>,
    composerModels: List<SelectableModelTarget>,
    composerPins: List<ComposerContextPin>,
    composerAttachments: List<MediaAttachment> = emptyList(),
    quotedMessage: QuotedMessageRef? = null,
    onClearQuote: () -> Unit = {},
    onRemoveSkill: (HarnessSkill) -> Unit,
    onRemoveModel: (SelectableModelTarget) -> Unit,
    onRemovePin: (ComposerContextPin) -> Unit,
    onRemoveAttachment: (MediaAttachment) -> Unit = {},
    showSlashPalette: Boolean,
    showMentionPalette: Boolean,
    onToggleSlashPalette: () -> Unit,
    onToggleMentionPalette: () -> Unit,
    permissionMode: PermissionMode,
    executionStyle: ExecutionStyle = ExecutionStyle.AUTO,
    onSelectExecutionStyle: (ExecutionStyle) -> Unit = {},
    modeAccent: Color,
    activeModelShort: String,
    isRunning: Boolean,
    onOpenPlusSheet: () -> Unit,
    onOpenModeSheet: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onVoiceDictate: () -> Unit,
    onStop: () -> Unit,
    onSend: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val canSend = inputText.isNotBlank() || composerSkills.isNotEmpty() || composerAttachments.isNotEmpty()
    var showStylePicker by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StudioSpacing.md, vertical = StudioSpacing.sm)
    ) {
        Surface(
            color = ext.composerBg,
            shape = RoundedCornerShape(StudioRadii.composer),
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = if (ext.isOled) 0.dp else 4.dp,
                    shape = RoundedCornerShape(StudioRadii.composer),
                    ambientColor = Color.Black.copy(alpha = 0.14f),
                    spotColor = Color.Black.copy(alpha = 0.14f)
                )
                .border(
                    if (canSend) StudioBorders.subtle else StudioBorders.hairline,
                    if (canSend) cs.primary.copy(alpha = 0.35f) else ext.hairline,
                    RoundedCornerShape(StudioRadii.composer)
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = StudioSpacing.sm, end = StudioSpacing.sm, top = StudioSpacing.xs, bottom = StudioSpacing.sm)
            ) {
                // Quoted-reply banner (Wave 2 Power-Mobile Gestures)
                if (quotedMessage != null) {
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(StudioRadii.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.FormatQuote, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Replying to ${quotedMessage.roleLabel}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = cs.primary)
                                Text(quotedMessage.preview, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = onClearQuote, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Clear quote", tint = cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                ComposerChipsBar(
                    skills = composerSkills,
                    models = composerModels,
                    contextPins = composerPins,
                    attachments = composerAttachments,
                    onRemoveSkill = onRemoveSkill,
                    onRemoveModel = onRemoveModel,
                    onRemovePin = onRemovePin,
                    onRemoveAttachment = onRemoveAttachment
                )

                TextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            "Ask anything or type /grill-me...",
                            fontSize = 15.sp,
                            color = cs.onSurfaceVariant.copy(alpha = 0.72f)
                        )
                    },
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 15.sp,
                        color = cs.onSurface
                    ),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = cs.primary
                    )
                )

                // Rebalanced bottom action row (gives Model pill spacious flexible width on 360dp phones)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // [+] Command Dock & Tools trigger
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(38.dp)
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenPlusSheet()
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Add, contentDescription = "Tools and attachments", tint = cs.onSurface, modifier = Modifier.size(19.dp))
                        }
                    }

                    // [/] Skills trigger
                    Surface(
                        color = if (showSlashPalette) cs.primaryContainer else cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(36.dp)
                            .clickable { onToggleSlashPalette() }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "/",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = if (showSlashPalette) cs.primary else cs.onSurface
                            )
                        }
                    }

                    // [@] Models & Context Pin trigger
                    Surface(
                        color = if (showMentionPalette) cs.primaryContainer else cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(36.dp)
                            .clickable { onToggleMentionPalette() }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "@",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp,
                                color = if (showMentionPalette) cs.primary else cs.onSurface
                            )
                        }
                    }

                    // Compact [Mode] Permission pill
                    val shortModeLabel = when (permissionMode) {
                        PermissionMode.SANDBOXED -> "Safe"
                        PermissionMode.BALANCED -> "Bal"
                        PermissionMode.UNRESTRICTED -> "Full"
                    }
                    Surface(
                        color = modeAccent.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .height(36.dp)
                            .border(StudioBorders.hairline, modeAccent.copy(alpha = 0.4f), RoundedCornerShape(StudioRadii.pill))
                            .clickable { onOpenModeSheet() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                when (permissionMode) {
                                    PermissionMode.SANDBOXED -> Icons.Default.Shield
                                    PermissionMode.BALANCED -> Icons.Default.Tune
                                    PermissionMode.UNRESTRICTED -> Icons.Default.Bolt
                                },
                                contentDescription = permissionMode.label,
                                tint = modeAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                shortModeLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = modeAccent,
                                maxLines = 1
                            )
                        }
                    }

                    // Spacious [Model] Roster pill (takes remaining width without getting crushed)
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
                            .clickable { onOpenModelSheet() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(12.dp))
                            Text(
                                activeModelShort,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Voice dictation mic
                    if (!isRunning) {
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(38.dp)
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onVoiceDictate()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Mic, contentDescription = "Voice dictation", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // Tactile Send (long-press for Auto/Fast/Plan picker!) or Stop button
                    Box {
                        if (isRunning) {
                            FilledIconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStop()
                                },
                                modifier = Modifier.size(40.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.danger)
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(if (canSend) cs.primary else cs.surfaceVariant)
                                    .combinedClickable(
                                        onClick = {
                                            if (canSend) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSend()
                                            }
                                        },
                                        onLongClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            showStylePicker = true
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.ArrowUpward,
                                    contentDescription = "Send (long-press for style)",
                                    tint = if (canSend) cs.onPrimary else cs.onSurfaceVariant,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showStylePicker,
                            onDismissRequest = { showStylePicker = false }
                        ) {
                            ExecutionStyle.entries.forEach { style ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "${style.label}${if (style == executionStyle) " ✓" else ""}",
                                            fontSize = 13.sp,
                                            fontWeight = if (style == executionStyle) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        showStylePicker = false
                                        onSelectExecutionStyle(style)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
