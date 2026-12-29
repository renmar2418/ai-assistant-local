package com.localagent.app.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.model.ExecutionPlan
import com.localagent.app.core.model.PendingApproval
import com.localagent.app.core.model.PendingUserQuestion
import com.localagent.app.core.model.PlanStepStatus
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.ui.components.CodeArtifactPreview
import com.localagent.app.ui.components.UnifiedDiffCard
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Editorial Action Cards (`PlanChecklistCard`, `PendingQuestionCard`, `SmartApprovalCard`)
 * refactored out of ChatScreen.kt with tactile haptics & Expandable Diff Reader support.
 */
@Composable
fun PlanChecklistCard(
    plan: ExecutionPlan,
    expanded: Boolean,
    isRunning: Boolean = false,
    onToggle: () -> Unit,
    onProceed: () -> Unit = {},
    onAdjust: () -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val done = plan.steps.count { it.status == PlanStepStatus.COMPLETED }

    Surface(
        color = if (plan.awaitingApproval) cs.primaryContainer.copy(alpha = 0.35f) else cs.surface,
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .border(
                if (plan.awaitingApproval) StudioBorders.subtle else StudioBorders.hairline,
                if (plan.awaitingApproval) cs.primary.copy(alpha = 0.55f) else ext.hairline,
                RoundedCornerShape(StudioRadii.card)
            )
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Checklist, contentDescription = null, tint = cs.primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (plan.awaitingApproval) "Plan Ready · ${plan.steps.size} steps (Review & Proceed)"
                    else "Steps · $done/${plan.steps.size} (rev ${plan.revision})",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    plan.steps.forEach { step ->
                        val iconColor = when (step.status) {
                            PlanStepStatus.COMPLETED -> ext.success
                            PlanStepStatus.FAILED -> ext.danger
                            PlanStepStatus.IN_PROGRESS -> cs.primary
                            else -> cs.onSurfaceVariant
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(iconColor))
                            Text(step.title, fontSize = 12.5.sp, color = cs.onSurface)
                        }
                    }
                    if (plan.awaitingApproval && !isRunning) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onProceed()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                                shape = RoundedCornerShape(StudioRadii.sm),
                                modifier = Modifier.weight(1.2f)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Proceed with Plan", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = onAdjust,
                                shape = RoundedCornerShape(StudioRadii.sm),
                                modifier = Modifier.weight(0.8f)
                            ) {
                                Text("Adjust", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LiveFocusStatusPill(
    focus: String,
    modifier: Modifier = Modifier
) {
    if (focus.isBlank()) return
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.primaryContainer.copy(alpha = 0.28f),
        shape = RoundedCornerShape(StudioRadii.pill),
        modifier = modifier
            .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.4f), RoundedCornerShape(StudioRadii.pill))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(ext.success)
            )
            Text(
                text = focus,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
fun PendingQuestionCard(
    question: PendingUserQuestion,
    onPickOption: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val items = remember(question.questionId) { question.effectiveItems() }
    var currentIndex by remember(question.questionId) { mutableIntStateOf(0) }
    val selectedByStep = remember(question.questionId) { mutableStateMapOf<Int, Set<String>>() }
    val customByStep = remember(question.questionId) { mutableStateMapOf<Int, String>() }
    var showCustomInput by remember(question.questionId, currentIndex) { mutableStateOf(false) }

    val activeItem = items.getOrElse(currentIndex) { items.first() }
    val isMulti = activeItem.isMultiSelect
    val isMultiStep = items.size > 1
    val currentSelected = selectedByStep[currentIndex].orEmpty()
    val currentCustom = customByStep[currentIndex].orEmpty()

    fun formatCombinedSubmission(): String {
        if (!isMultiStep) {
            val parts = (currentSelected.toList() + listOfNotNull(currentCustom.trim().takeIf { it.isNotEmpty() }))
            return parts.joinToString(", ")
        }
        return items.mapIndexed { idx, qItem ->
            val picks = selectedByStep[idx].orEmpty().toList()
            val extra = customByStep[idx].orEmpty().trim().takeIf { it.isNotEmpty() }
            val joined = (picks + listOfNotNull(extra)).joinToString(", ").ifBlank { "(skipped)" }
            "Q${idx + 1} (${qItem.question}): $joined"
        }.joinToString("\n")
    }

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .border(StudioBorders.subtle, cs.primary.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.card))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, tint = cs.primary, modifier = Modifier.size(17.dp))
                Text(
                    buildString {
                        append("Clarification Needed")
                        if (isMultiStep) append(" · ${currentIndex + 1}/${items.size}")
                        if (isMulti) append(" · Select all that apply")
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.primary
                )
            }
            SelectionContainer {
                Text(activeItem.question, fontSize = 14.5.sp, lineHeight = 21.sp, color = cs.onSurface, fontWeight = FontWeight.Medium)
            }
            if (activeItem.options.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    activeItem.options.forEachIndexed { idx, opt ->
                        val isRecommended = opt.startsWith("(Recommended)", ignoreCase = true)
                        val displayLabel = opt.removePrefix("(Recommended)").removePrefix("(recommended)").trim()
                        val isChecked = opt in currentSelected
                        Surface(
                            color = when {
                                isChecked -> cs.primaryContainer.copy(alpha = 0.45f)
                                isRecommended -> cs.primaryContainer.copy(alpha = 0.25f)
                                else -> cs.surfaceVariant.copy(alpha = 0.5f)
                            },
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp)
                                .border(
                                    if (isChecked || isRecommended) StudioBorders.subtle else StudioBorders.hairline,
                                    if (isChecked || isRecommended) cs.primary else ext.hairline,
                                    RoundedCornerShape(StudioRadii.md)
                                )
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (!isMulti && !isMultiStep) {
                                        onPickOption(opt)
                                    } else if (isMulti) {
                                        val next = if (isChecked) currentSelected - opt else currentSelected + opt
                                        selectedByStep[currentIndex] = next
                                    } else {
                                        selectedByStep[currentIndex] = setOf(opt)
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (isMulti) {
                                    Icon(
                                        imageVector = if (isChecked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                        contentDescription = null,
                                        tint = if (isChecked) cs.primary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(if (isChecked || isRecommended) cs.primary else cs.surface),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "${idx + 1}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isChecked || isRecommended) cs.onPrimary else cs.onSurfaceVariant
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    if (isRecommended) {
                                        Text("Recommended", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = ext.success)
                                    }
                                    Text(displayLabel, fontSize = 13.sp, lineHeight = 18.sp, color = cs.onSurface)
                                }
                                if (!isMulti && !isMultiStep) {
                                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            if (question.allowCustomAnswer) {
                if (!showCustomInput && currentCustom.isEmpty()) {
                    TextButton(
                        onClick = { showCustomInput = true },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Other / type custom answer...", fontSize = 12.sp)
                    }
                } else {
                    OutlinedTextField(
                        value = currentCustom,
                        onValueChange = { customByStep[currentIndex] = it },
                        placeholder = { Text("Type your custom answer...", fontSize = 12.5.sp) },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (isMulti || isMultiStep || currentCustom.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isMultiStep && currentIndex > 0) {
                        OutlinedButton(
                            onClick = { currentIndex -= 1 },
                            shape = RoundedCornerShape(StudioRadii.sm)
                        ) {
                            Text("Back", fontSize = 12.sp)
                        }
                    }
                    val canAdvance = currentSelected.isNotEmpty() || currentCustom.isNotBlank() || activeItem.options.isEmpty()
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isMultiStep && currentIndex < items.lastIndex) {
                                currentIndex += 1
                            } else {
                                val answer = formatCombinedSubmission().ifBlank { currentCustom.trim() }
                                if (answer.isNotBlank()) onPickOption(answer)
                            }
                        },
                        enabled = canAdvance,
                        shape = RoundedCornerShape(StudioRadii.sm),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            when {
                                isMultiStep && currentIndex < items.lastIndex -> "Next Question (${currentIndex + 2}/${items.size})"
                                isMulti && currentSelected.size > 1 -> "Submit ${currentSelected.size} Selected"
                                else -> "Submit Answer"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SmartApprovalCard(
    approval: PendingApproval,
    onCopy: (String) -> Unit,
    onExpandCode: ((CodeArtifactPreview) -> Unit)? = null,
    onApprove: (editedArgsJson: String?, allowForSession: Boolean) -> Unit,
    onReject: (reason: String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    var editExpanded by remember(approval.approvalId) { mutableStateOf(false) }
    var editedArgs by remember(approval.approvalId) { mutableStateOf(approval.toolCall.argumentsJson) }
    var rejectExpanded by remember(approval.approvalId) { mutableStateOf(false) }
    var rejectNote by remember(approval.approvalId) { mutableStateOf("") }

    Surface(
        color = ext.warning.copy(alpha = 0.09f),
        shape = RoundedCornerShape(StudioRadii.card),
        modifier = Modifier
            .fillMaxWidth()
            .border(StudioBorders.subtle, ext.warning.copy(alpha = 0.65f), RoundedCornerShape(StudioRadii.card))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = ext.warning, modifier = Modifier.size(18.dp))
                Text(
                    "Approval Required · ${approval.category.label}",
                    fontWeight = FontWeight.SemiBold,
                    color = ext.warning,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (editExpanded) "Hide Args" else "Edit Args",
                    fontSize = 11.sp,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { editExpanded = !editExpanded }
                )
            }
            if (approval.lethalTrifectaFlagged) {
                Text(
                    "Lethal Trifecta composition risk flagged",
                    color = ext.danger,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(approval.reason, color = cs.onSurface, fontSize = 12.5.sp)

            approval.diffPreview?.takeIf { it.isNotBlank() }?.let { diff ->
                UnifiedDiffCard(diffText = diff, title = "Proposed File Diff", onCopy = onCopy, onExpand = onExpandCode)
            }

            Surface(color = ext.codeBg, shape = RoundedCornerShape(StudioRadii.sm), modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        "${approval.toolCall.name}(${approval.toolCall.argumentsJson})",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = cs.primary,
                        modifier = Modifier.padding(9.dp)
                    )
                }
            }

            AnimatedVisibility(visible = editExpanded) {
                OutlinedTextField(
                    value = editedArgs,
                    onValueChange = { editedArgs = it },
                    label = { Text("Arguments JSON", fontSize = 11.sp) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5
                )
            }

            AnimatedVisibility(visible = rejectExpanded) {
                OutlinedTextField(
                    value = rejectNote,
                    onValueChange = { rejectNote = it },
                    label = { Text("Optional rejection feedback for agent", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }

            val modifiedArgs = editedArgs.takeIf { it.trim() != approval.toolCall.argumentsJson.trim() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onApprove(modifiedArgs, false)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Approve & Resume", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (rejectExpanded) onReject(rejectNote) else onReject("")
                    },
                    shape = RoundedCornerShape(StudioRadii.md),
                    modifier = Modifier.weight(0.8f)
                ) {
                    Text("Reject", color = ext.danger, fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (approval.riskLevel != ToolRiskLevel.DESTRUCTIVE && !approval.lethalTrifectaFlagged) {
                    TextButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onApprove(modifiedArgs, true)
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            "Allow '${approval.toolCall.name}' for this chat",
                            fontSize = 11.5.sp,
                            color = cs.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                TextButton(
                    onClick = { rejectExpanded = !rejectExpanded },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        if (rejectExpanded) "Hide note" else "Reject with note",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant
                    )
                }
            }
        }
    }
}
