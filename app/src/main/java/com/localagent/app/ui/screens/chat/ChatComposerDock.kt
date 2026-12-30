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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.i18n.LocalAppStrings
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.ExecutionStyle
import com.localagent.app.core.model.MediaAttachment
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.QuotedMessageRef
import com.localagent.app.ui.components.ComposerChipsBar
import com.localagent.app.ui.designsystem.StudioAdaptiveLayout
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAdaptiveLayout
import com.localagent.app.ui.theme.LocalAgentColors

data class ComposerToolbarLayout(
    val adaptive: StudioAdaptiveLayout,
    val showPermissionLabel: Boolean
)

/**
 * Pure pane-width-aware layout helper for [StudioComposerDock].
 * Ensures narrow split panes (e.g. 280dp) adopt compact margins, button sizes, and icon-only
 * permission chip so the Send (→) button never clips horizontally.
 */
fun computeComposerToolbarLayout(paneWidthDp: Int): ComposerToolbarLayout {
    val adaptive = StudioAdaptiveLayout.fromScreenWidthDp(paneWidthDp)
    return ComposerToolbarLayout(
        adaptive = adaptive,
        showPermissionLabel = adaptive.screenWidthDp >= 328
    )
}

/**
 * Antigravity-Inspired Studio Composer Dock (v1.4.10):
 * - Responsive DPI scaling across narrow (<360dp), standard, and expanded (>=600dp) screens
 * - Clean single-inset layout above gesture navigation & IME keyboard
 * - Antigravity toolbar layout: [+] [✦ Model ▾]  <spacer>  [🛡 Mode ▾] [🎤] [→]
 * - Long-press Send (→) button for quick Auto / Fast / Plan execution-style picker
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
    activeProjectName: String? = null,
    onClearQuote: () -> Unit = {},
    onRemoveSkill: (HarnessSkill) -> Unit,
    onRemoveModel: (SelectableModelTarget) -> Unit,
    onRemovePin: (ComposerContextPin) -> Unit,
    onRemoveAttachment: (MediaAttachment) -> Unit = {},
    permissionMode: PermissionMode,
    executionStyle: ExecutionStyle = ExecutionStyle.AUTO,
    onSelectExecutionStyle: (ExecutionStyle) -> Unit = {},
    modeAccent: Color,
    activeModelShort: String,
    isRunning: Boolean,
    showPermissionsSelector: Boolean = true,
    showVoiceButton: Boolean = true,
    onOpenPlusSheet: () -> Unit,
    onOpenModeSheet: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onVoiceDictate: () -> Unit,
    onOpenLiveVoice: () -> Unit = {},
    onStop: () -> Unit,
    onSend: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val inheritedAdaptive = LocalAdaptiveLayout
    val haptics = LocalHapticFeedback.current
    val canSend = inputText.isNotBlank() || composerSkills.isNotEmpty() || composerAttachments.isNotEmpty()
    var showStylePicker by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val measuredWidthDp = maxWidth.value.toInt().coerceAtLeast(1)
        val effectiveWidthDp = minOf(inheritedAdaptive.screenWidthDp, measuredWidthDp)
        val toolbarLayout = remember(effectiveWidthDp) {
            computeComposerToolbarLayout(effectiveWidthDp)
        }
        val adaptive = toolbarLayout.adaptive

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = adaptive.composerOuterHorizontal,
                    end = adaptive.composerOuterHorizontal,
                    top = StudioSpacing.xs,
                    bottom = StudioSpacing.md
                ),
            contentAlignment = Alignment.Center
        ) {
        Surface(
            color = ext.composerBg,
            shape = RoundedCornerShape(StudioRadii.composer),
            modifier = Modifier
                .widthIn(max = adaptive.maxContentWidth)
                .fillMaxWidth()
                .shadow(
                    elevation = if (ext.isOled) 0.dp else 4.dp,
                    shape = RoundedCornerShape(StudioRadii.composer),
                    ambientColor = Color.Black.copy(alpha = 0.14f),
                    spotColor = Color.Black.copy(alpha = 0.14f)
                )
                .border(
                    if (canSend) StudioBorders.subtle else StudioBorders.hairline,
                    if (canSend) cs.primary.copy(alpha = 0.38f) else ext.hairline,
                    RoundedCornerShape(StudioRadii.composer)
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = StudioSpacing.sm,
                        end = StudioSpacing.sm,
                        top = StudioSpacing.xs,
                        bottom = StudioSpacing.sm
                    )
            ) {
                // Active project scope header (matches Antigravity's "In <Project>" composer context)
                if (!activeProjectName.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.Default.Folder,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            "In $activeProjectName",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Quoted-reply banner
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_composer_input"),
                    placeholder = {
                        val strings = LocalAppStrings.current
                        val placeholderText = if (!activeProjectName.isNullOrBlank()) {
                            strings.askAnythingInProject.replace("%s", activeProjectName)
                        } else {
                            strings.askAnything
                        }
                        Text(
                            placeholderText,
                            fontSize = if (adaptive.isNarrow) 14.sp else 15.sp,
                            color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = if (adaptive.isNarrow) 14.sp else 15.sp,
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

                // Antigravity toolbar row: [+] [✦ Model ▾]  <flexible space>  [🛡 Permission ▾] [🎤] [→]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (adaptive.isNarrow) 4.dp else 6.dp)
                ) {
                    // [+] Unified Action & Attachment Menu
                    Box(
                        modifier = Modifier
                            .size(adaptive.composerButtonSize)
                            .clip(CircleShape)
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenPlusSheet()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Add attachments and actions",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(if (adaptive.isNarrow) 18.dp else 20.dp)
                        )
                    }

                    // Clean Antigravity [✦ Model ▾] selector (shrinks gracefully on high-DPI without stretching)
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(adaptive.composerPillHeight)
                            .clip(RoundedCornerShape(StudioRadii.pill))
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenModelSheet()
                            }
                            .padding(horizontal = if (adaptive.isNarrow) 6.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            activeModelShort,
                            fontSize = if (adaptive.isNarrow) 11.sp else 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    // Compact [🛡 Permission ▾] selector matching Antigravity (toggleable in Settings)
                    if (showPermissionsSelector) {
                        val shortModeLabel = when (permissionMode) {
                            PermissionMode.SANDBOXED -> "Review"
                            PermissionMode.BALANCED -> "Auto"
                            PermissionMode.UNRESTRICTED -> "Full"
                        }
                        Row(
                            modifier = Modifier
                                .height(adaptive.composerPillHeight)
                                .clip(RoundedCornerShape(StudioRadii.pill))
                                .background(modeAccent.copy(alpha = 0.10f))
                                .border(StudioBorders.hairline, modeAccent.copy(alpha = 0.32f), RoundedCornerShape(StudioRadii.pill))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenModeSheet()
                                }
                                .padding(horizontal = if (adaptive.isNarrow) 6.dp else 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                when (permissionMode) {
                                    PermissionMode.SANDBOXED -> Icons.Default.Lock
                                    PermissionMode.BALANCED -> Icons.Default.Shield
                                    PermissionMode.UNRESTRICTED -> Icons.Default.GppMaybe
                                },
                                contentDescription = permissionMode.label,
                                tint = modeAccent,
                                modifier = Modifier.size(13.dp)
                            )
                            if (toolbarLayout.showPermissionLabel) {
                                Text(
                                    shortModeLabel,
                                    fontSize = if (adaptive.isNarrow) 10.5.sp else 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = modeAccent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                tint = modeAccent.copy(alpha = 0.85f),
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    // Voice button: tap for quick dictation, long-press for Full-Duplex Live Voice Mode (toggleable in Settings)
                    if (!isRunning && showVoiceButton) {
                        Box(
                            modifier = Modifier
                                .size(adaptive.composerButtonSize)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onVoiceDictate()
                                    },
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onOpenLiveVoice()
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.MicNone,
                                contentDescription = "Voice dictation (long-press for Live Voice Mode)",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(if (adaptive.isNarrow) 17.dp else 19.dp)
                            )
                        }
                    }

                    // Antigravity circular right-arrow (→) Send button (or Stop button when running)
                    Box {
                        if (isRunning) {
                            FilledIconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onStop()
                                },
                                modifier = Modifier
                                    .size(adaptive.composerSendSize)
                                    .testTag("chat_stop_button"),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.danger)
                            ) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "Stop",
                                    tint = Color.White,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        } else {
                            val sendContainer = if (canSend) cs.primary else cs.surfaceVariant.copy(alpha = 0.85f)
                            val sendTint = if (canSend) cs.onPrimary else cs.onSurfaceVariant.copy(alpha = 0.55f)
                            Box(
                                modifier = Modifier
                                    .size(adaptive.composerSendSize)
                                    .testTag("chat_send_button")
                                    .clip(CircleShape)
                                    .background(sendContainer)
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
                                    Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = "Send (long-press for execution style)",
                                    tint = sendTint,
                                    modifier = Modifier.size(if (adaptive.isNarrow) 17.dp else 18.dp)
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
}
