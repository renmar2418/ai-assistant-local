package com.localagent.app.ui.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.ContextPinType
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.core.skills.StudioPersona
import com.localagent.app.ui.components.InChatOverlayTool
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.theme.LocalAdaptiveLayout
import com.localagent.app.ui.theme.LocalAgentColors

private data class StarterIntent(
    val title: String,
    val subtitle: String,
    val prompt: String,
    val icon: ImageVector
)

/**
 * Editorial Minimalist Studio Empty Start Screen (v1.4.5):
 * Centered calm hero, live workspace tool dock, 2x2 starter intent cards, and quick /skill / @model strip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatEmptyState(
    activeModelLabel: String,
    modeLabel: String,
    availableSkills: List<HarnessSkill> = emptyList(),
    selectableModels: List<SelectableModelTarget> = emptyList(),
    availablePersonas: List<StudioPersona> = emptyList(),
    activePersonaId: String = "default",
    onSelectPersona: (String) -> Unit = {},
    onPromptPick: (String) -> Unit,
    onInsertSkill: (HarnessSkill) -> Unit = {},
    onInsertModel: (SelectableModelTarget) -> Unit = {},
    onInsertPin: (ComposerContextPin) -> Unit = {},
    onOpenToolOverlay: (InChatOverlayTool) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val adaptive = LocalAdaptiveLayout

    val starters = remember {
        listOf(
            StarterIntent("Deep Research", "Multi-source web & prices", "/research ", Icons.Default.TravelExplore),
            StarterIntent("Plan & Build", "Approval-gated steps", "/grill-me /plan ", Icons.Default.Checklist),
            StarterIntent("Run Code", "Sandboxed on-device JS", "Use code_exec to calculate ", Icons.Default.Code),
            StarterIntent("Inspect Files", "Summarize workspace", "List workspace files and summarize welcome.md", Icons.Default.FolderOpen)
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 28.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Editorial warm brand mark
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(ext.sparkleStart, ext.sparkleEnd))),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "What shall we work on?",
                style = MaterialTheme.typography.headlineSmall,
                color = cs.onBackground,
                textAlign = TextAlign.Center
            )
            Text(
                "$activeModelLabel · $modeLabel · Stack /skills or pin @models",
                fontSize = 12.sp,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Clean wrap-safe 3-pill live Studio Tool Strip
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StudioQuickToolPill(
                icon = Icons.Default.Public,
                label = "Browser",
                modifier = Modifier.testTag("chat_browser_pill")
            ) { onOpenToolOverlay(InChatOverlayTool.BROWSER) }
            StudioQuickToolPill(Icons.Default.Terminal, "CLI") { onOpenToolOverlay(InChatOverlayTool.TERMINAL) }
            StudioQuickToolPill(Icons.Default.Folder, "Files") { onOpenToolOverlay(InChatOverlayTool.FILES) }
        }

        // Studio Personas Strip (Wave 2 Add-On Pack 3)
        if (availablePersonas.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availablePersonas.forEach { persona ->
                    val selected = persona.id.equals(activePersonaId, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectPersona(persona.id) },
                        label = { Text(persona.name, fontSize = 11.5.sp) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        } else null
                    )
                }
            }
        }

        // 2x2 Editorial Starter Intent Cards
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            starters.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { item ->
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(StudioRadii.card),
                            modifier = Modifier
                                .weight(1f)
                                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.card))
                                .clickable { onPromptPick(item.prompt) }
                        ) {
                            Column(
                                modifier = Modifier.padding(if (adaptive.isNarrow) 10.dp else 12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(item.icon, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                                Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        // Quick-Insert /skills, @pins & @models strip
        val quickSkills = remember(availableSkills) {
            availableSkills.filter { it.command in listOf("grill-me", "plan", "research", "review", "customize") }
        }
        if (quickSkills.isNotEmpty() || selectableModels.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StudioSectionHeader("Quick Insert")
                if (quickSkills.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        quickSkills.forEach { sk ->
                            Surface(
                                color = cs.surface,
                                shape = RoundedCornerShape(StudioRadii.sm),
                                modifier = Modifier
                                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                    .clickable { onInsertSkill(sk) }
                            ) {
                                Text(
                                    "/${sk.command}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.primary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(StudioRadii.sm),
                            modifier = Modifier
                                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                .clickable { onInsertPin(ComposerContextPin("browser", ContextPinType.BROWSER, "@browser", "browser")) }
                        ) {
                            Text(
                                "@browser",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(StudioRadii.sm),
                            modifier = Modifier
                                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                .clickable { onInsertPin(ComposerContextPin("terminal", ContextPinType.TERMINAL, "@terminal", "terminal")) }
                        ) {
                            Text(
                                "@terminal",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                if (selectableModels.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        selectableModels.take(6).forEach { target ->
                            Surface(
                                color = cs.surface,
                                shape = RoundedCornerShape(StudioRadii.sm),
                                modifier = Modifier
                                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                    .clickable { onInsertModel(target) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ext.success, modifier = Modifier.size(12.dp))
                                    Text("@${target.shortLabel.take(18)}", fontSize = 11.sp, color = cs.onSurface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioQuickToolPill(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(StudioRadii.pill),
        modifier = modifier
            .heightIn(min = 34.dp)
            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.pill))
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, tint = cs.primary, modifier = Modifier.size(14.dp))
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = cs.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
