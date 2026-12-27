package com.localagent.app.ui.screens.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.components.ComposerChipsBar
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Editorial Minimalist Studio Composer Dock (v1.4.5):
 * Floating studio card with inline removable chips, `/` & `@` triggers, thumb-zone Command Dock (`+`),
 * 1-tap Voice Dictation mic, Mode/Model pills, and tactile Send/Stop circular button.
 */
@Composable
fun StudioComposerDock(
    inputText: String,
    onInputChange: (String) -> Unit,
    composerSkills: List<HarnessSkill>,
    composerModels: List<SelectableModelTarget>,
    composerPins: List<ComposerContextPin>,
    onRemoveSkill: (HarnessSkill) -> Unit,
    onRemoveModel: (SelectableModelTarget) -> Unit,
    onRemovePin: (ComposerContextPin) -> Unit,
    showSlashPalette: Boolean,
    showMentionPalette: Boolean,
    onToggleSlashPalette: () -> Unit,
    onToggleMentionPalette: () -> Unit,
    permissionMode: PermissionMode,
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
    val canSend = inputText.isNotBlank() || composerSkills.isNotEmpty()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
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
                    .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
            ) {
                ComposerChipsBar(
                    skills = composerSkills,
                    models = composerModels,
                    contextPins = composerPins,
                    onRemoveSkill = onRemoveSkill,
                    onRemoveModel = onRemoveModel,
                    onRemovePin = onRemovePin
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // [+] Command Dock & Tools trigger
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = CircleShape,
                        modifier = Modifier
                            .size(36.dp)
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenPlusSheet()
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "Tools and attachments",
                                tint = cs.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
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

                    // [Mode] Permission pill
                    Surface(
                        color = modeAccent.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .height(34.dp)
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
                                contentDescription = null,
                                tint = modeAccent,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                permissionMode.label,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = modeAccent,
                                maxLines = 1
                            )
                        }
                    }

                    // [Model] Roster pill
                    Surface(
                        color = cs.surfaceVariant.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(StudioRadii.pill),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .height(34.dp)
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
                            .clickable { onOpenModelSheet() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cs.primary, modifier = Modifier.size(12.dp))
                            Text(
                                activeModelShort,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // Voice dictation mic (always 1 tap away when idle)
                    if (!isRunning) {
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.85f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(36.dp)
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onVoiceDictate()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Mic,
                                    contentDescription = "Voice dictation",
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }

                    // Tactile Send / Stop button
                    if (isRunning) {
                        FilledIconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStop()
                            },
                            modifier = Modifier.size(38.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = ext.danger)
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        FilledIconButton(
                            onClick = {
                                if (canSend) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSend()
                                }
                            },
                            modifier = Modifier.size(38.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (canSend) cs.primary else cs.surfaceVariant,
                                contentColor = if (canSend) cs.onPrimary else cs.onSurfaceVariant
                            )
                        ) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Send", modifier = Modifier.size(19.dp))
                        }
                    }
                }
            }
        }
    }
}
