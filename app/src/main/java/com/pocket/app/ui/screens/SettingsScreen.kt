package com.pocket.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocket.app.BuildConfig
import com.pocket.app.core.i18n.AppLanguage
import com.pocket.app.core.i18n.LocalAppStrings
import com.pocket.app.core.mcp.McpClientManager
import com.pocket.app.core.model.InterfaceLayoutMode
import com.pocket.app.core.model.LauncherIconVariant
import com.pocket.app.core.model.PermissionMode
import com.pocket.app.core.model.PowerControlPrefs
import com.pocket.app.core.model.ToolCategory
import com.pocket.app.core.provider.WorkspaceDocumentsProvider
import com.pocket.app.ui.MainUiState
import com.pocket.app.ui.MainViewModel
import com.pocket.app.ui.components.HarnessGlossaryDialog
import com.pocket.app.ui.designsystem.StudioBadge
import com.pocket.app.ui.designsystem.StudioBorders
import com.pocket.app.ui.designsystem.StudioCard
import com.pocket.app.ui.designsystem.StudioRadii
import com.pocket.app.ui.designsystem.StudioSectionHeader
import com.pocket.app.ui.theme.LocalAgentColors
import com.pocket.app.ui.theme.ThemePreference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SettingsCategory(val label: String, val icon: ImageVector) {
    ALL("All", Icons.Default.Tune),
    PERMISSIONS("Permissions", Icons.Default.Shield),
    APPEARANCE("Appearance", Icons.Default.Palette),
    POWER_BRIDGES("Power & Bridges", Icons.Default.Memory),
    TOOLS_MCP("Connected Tools", Icons.Default.Extension),
    STORAGE("Backup & Storage", Icons.Default.Storage),
    UPDATES("Updates", Icons.Default.SystemUpdate),
    ADVANCED("Advanced", Icons.Default.Science)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: MainUiState,
    vm: MainViewModel,
    initialCategory: SettingsCategory = SettingsCategory.ALL
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var activeCategory by remember(initialCategory) { mutableStateOf(initialCategory) }
    var advancedExpanded by remember(initialCategory) { mutableStateOf(initialCategory == SettingsCategory.ADVANCED) }
    var showAddMcpForm by remember { mutableStateOf(false) }
    var showToolToggles by remember { mutableStateOf(true) }
    var showNotesTasks by remember { mutableStateOf(false) }
    var showResetSecretsDialog by remember { mutableStateOf(false) }
    var showHarnessGlossary by remember { mutableStateOf(false) }

    var ghRepo by remember(state.githubDefaultRepo) { mutableStateOf(state.githubDefaultRepo) }
    var ghPat by remember { mutableStateOf("") }
    var mcpName by remember { mutableStateOf("") }
    var mcpUrl by remember { mutableStateOf("http://127.0.0.1:8080/mcp") }
    var mcpAuth by remember { mutableStateOf("") }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    var taskTitle by remember { mutableStateOf("") }
    var selectedMcpToolName by remember { mutableStateOf("") }
    var mcpTestArgsJson by remember { mutableStateOf("{}") }

    val restoreBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.restoreBackupArchive(uri)
    }
    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addSafFolder(uri)
    }

    LaunchedEffect(Unit) {
        vm.refreshSecurityStorageHealth()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshAllState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun showSection(cat: SettingsCategory): Boolean =
        activeCategory == SettingsCategory.ALL || activeCategory == cat

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + Consumer Category Filter Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Settings",
                        style = MaterialTheme.typography.titleLarge,
                        color = cs.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { showHarnessGlossary = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = "Open Mobile AI Harness Guide",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Glossary", fontSize = 12.sp)
                    }
                }
                Text(
                    "Manage safety levels, appearance, tool plugins, backups, and diagnostics.",
                    fontSize = 12.5.sp,
                    color = cs.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SettingsCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = activeCategory == cat,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                activeCategory = cat
                                if (cat == SettingsCategory.ADVANCED) advancedExpanded = true
                            },
                            leadingIcon = {
                                Icon(cat.icon, contentDescription = null, modifier = Modifier.size(15.dp))
                            },
                            label = { Text(cat.label, fontSize = 11.5.sp) }
                        )
                    }
                }
            }
        }

        // 1. PERMISSIONS SECTION (Control what the agent can access and run without asking)
        if (showSection(SettingsCategory.PERMISSIONS)) {
            item {
                StudioCard {
                    StudioSectionHeader(
                        title = "Permissions",
                        trailing = {
                            val badgeColor = when (state.policy.mode) {
                                PermissionMode.SANDBOXED -> ext.success
                                PermissionMode.BALANCED -> ext.warning
                                PermissionMode.UNRESTRICTED -> ext.danger
                            }
                            StudioBadge(label = state.policy.mode.label, color = badgeColor, leadingDot = true)
                        }
                    )
                    Text(
                        "Control what the assistant can access and run without asking for approval. Changes save automatically and apply across sessions.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )

                    // Approval Mode Cards
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PermissionMode.entries.forEach { mode ->
                            val selected = state.policy.mode == mode
                            val accent = when (mode) {
                                PermissionMode.SANDBOXED -> ext.success
                                PermissionMode.BALANCED -> ext.warning
                                PermissionMode.UNRESTRICTED -> ext.danger
                            }
                            Surface(
                                color = if (selected) accent.copy(alpha = 0.11f) else cs.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        if (selected) StudioBorders.subtle else StudioBorders.hairline,
                                        if (selected) accent else ext.hairline,
                                        RoundedCornerShape(StudioRadii.md)
                                    )
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        vm.setPermissionMode(mode)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        when (mode) {
                                            PermissionMode.SANDBOXED -> Icons.Default.Shield
                                            PermissionMode.BALANCED -> Icons.Default.Tune
                                            PermissionMode.UNRESTRICTED -> Icons.Default.Bolt
                                        },
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(19.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(mode.label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Text(mode.shortDescription, fontSize = 11.5.sp, color = cs.onSurfaceVariant)
                                    }
                                    if (selected) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = accent, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Tool Access Toggles
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showToolToggles = !showToolToggles },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allowed Capabilities", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                            Text("Choose which tools the assistant is allowed to use", fontSize = 11.5.sp, color = cs.onSurfaceVariant)
                        }
                        Icon(
                            if (showToolToggles) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant
                        )
                    }
                    AnimatedVisibility(visible = showToolToggles) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                ToolCategory.FILES,
                                ToolCategory.TERMINAL,
                                ToolCategory.BROWSER,
                                ToolCategory.GITHUB,
                                ToolCategory.MCP,
                                ToolCategory.RAG,
                                ToolCategory.ANDROID
                            ).forEach { cat ->
                                val enabled = state.policy.toggles.isEnabled(cat)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            vm.toggleToolCategory(cat)
                                        }
                                        .padding(vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(cat.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                        if (cat.description.isNotBlank()) {
                                            Text(cat.description, fontSize = 11.sp, color = cs.onSurfaceVariant)
                                        }
                                        if (cat == ToolCategory.TERMINAL && enabled && !state.policy.toggles.filesEnabled) {
                                            Text(
                                                "Shell commands are paused while Files access is off (sandboxed JS compute still runs).",
                                                fontSize = 10.5.sp,
                                                color = ext.warning
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = enabled,
                                        onCheckedChange = { vm.toggleToolCategory(cat) }
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Folder & Storage Access (Least Privilege SAF + Optional All Files)
                    Text("Folder & Storage Access", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Text(
                        "Grant access to specific folders instead of full device storage whenever possible.",
                        fontSize = 11.5.sp,
                        color = cs.onSurfaceVariant
                    )
                    FilledTonalButton(
                        onClick = { safLauncher.launch(null) },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Allow Access to a Folder", fontSize = 12.sp)
                    }
                    state.safGrants.forEach { grant ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(StudioRadii.sm))
                                .background(cs.surfaceVariant.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FolderShared, contentDescription = null, tint = ext.success, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(grant.displayName, fontSize = 12.5.sp, color = cs.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { vm.removeSafFolder(grant.uriString) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Revoke folder access", tint = cs.onSurfaceVariant, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("All Files Access (Optional)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                if (state.allFilesPermissionGranted) "Allowed by Android · toggle to enable for the assistant"
                                else "Not granted in Android Settings · tap switch to review",
                                fontSize = 11.sp,
                                color = if (state.allFilesPermissionGranted) ext.success else cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.allFilesAccessEnabled && state.allFilesPermissionGranted,
                            onCheckedChange = { enabled ->
                                if (enabled && !state.allFilesPermissionGranted) {
                                    vm.openAllFilesSettings(ctx)
                                } else {
                                    vm.updatePolicy { it.copy(allFilesAccessEnabled = enabled) }
                                }
                            }
                        )
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Extra Safety Verification (human-friendly replacement for "Dual-LLM Verifier Guard")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Extra Safety Review", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "Run a second safety check before potentially risky actions.",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.dualLlmGuardEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(dualLlmGuardEnabled = on) } }
                        )
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    Text("Harness Intelligence & Efficiency", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto Double-Check (Diff Critic)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "Runs a second read-only AI pass to check edited files for mistakes before finishing.",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.criticGateEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(criticGateEnabled = on) } }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Smart Thinking Effort (Adaptive)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "Uses fast Low effort on simple reads and scales up thinking (or Planner model) on edits and errors.",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.adaptiveEffortRoutingEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(adaptiveEffortRoutingEnabled = on) } }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Summarize Long Chats (75%)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "Saves a compact summary once chat memory fills up so long sessions stay fast and accurate.",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.autoCompactEnabled,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(autoCompactEnabled = on) } }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Load Extra Tools On Demand (Save Tokens)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text(
                                "Keeps core tools ready and loads niche plugins, GitHub, and browser tools only when needed.",
                                fontSize = 11.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = state.policy.progressiveCloudTools,
                            onCheckedChange = { on -> vm.updatePolicy { it.copy(progressiveCloudTools = on) } }
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Per-Task Spending Limit (Cloud USD)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                        Text(
                            "Smoothly wraps up paid cloud runs before passing this limit (offline & free models are unaffected).",
                            fontSize = 11.sp,
                            color = cs.onSurfaceVariant
                        )
                        val capPresets = listOf(0.0 to "Off", 0.25 to "\$0.25", 0.50 to "\$0.50", 1.00 to "\$1.00", 2.50 to "\$2.50")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            capPresets.forEach { (capUsd, label) ->
                                val selected = kotlin.math.abs(state.policy.maxRunCostUsd - capUsd) < 0.001
                                FilterChip(
                                    selected = selected,
                                    onClick = { vm.updatePolicy { it.copy(maxRunCostUsd = capUsd) } },
                                    label = { Text(label, fontSize = 11.5.sp) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. APPEARANCE, INTERFACE LAYOUT, 7-LANGUAGE UI, INPUT BAR & LAUNCHER ICON
        if (showSection(SettingsCategory.APPEARANCE)) {
            item {
                val strings = LocalAppStrings.current
                val studioPrefs = state.studioPrefs
                val activeLanguage = AppLanguage.fromTag(studioPrefs.appLanguageTag)
                StudioCard {
                    StudioSectionHeader(title = strings.categoryAppearance)
                    Text("Choose how the app looks across light and dark themes.", fontSize = 12.sp, color = cs.onSurfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemePreference.entries.forEach { pref ->
                            FilterChip(
                                selected = state.themePreference == pref,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.setThemePreference(pref)
                                },
                                label = { Text(pref.label, fontSize = 12.sp) }
                            )
                        }
                    }

                    // Antigravity v2.43.0 Custom Theme Presets (.harness/themes/*.json + /theme)
                    Text("Color & Wallpaper Preset (/theme)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.availableThemes.forEach { preset ->
                            FilterChip(
                                selected = state.activeThemePreset.id == preset.id,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.selectThemePreset(preset.id)
                                },
                                label = { Text(preset.name, fontSize = 11.5.sp) }
                            )
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Click-to-Load External Markdown Images", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text("Show destination host before fetching remote images in chat; local files render immediately.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.externalMarkdownImagesClickToLoad,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(externalMarkdownImagesClickToLoad = on) }
                            }
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Redact Lock-Screen Notifications", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text("Hide sensitive prompts and tool details on locked screens for Needs You & Finished Run alerts.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.redactLockScreenNotifications,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(redactLockScreenNotifications = on) }
                            }
                        )
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Interface Layout Mode (Software Engineering vs Knowledge Work)
                    Text(strings.interfaceLayout, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InterfaceLayoutMode.entries.forEach { layout ->
                            val selected = studioPrefs.layoutMode == layout
                            Surface(
                                color = if (selected) cs.primary.copy(alpha = 0.11f) else cs.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(
                                        if (selected) StudioBorders.subtle else StudioBorders.hairline,
                                        if (selected) cs.primary else ext.hairline,
                                        RoundedCornerShape(StudioRadii.md)
                                    )
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        vm.updateStudioPrefs { it.copy(layoutMode = layout) }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    RadioButton(selected = selected, onClick = null)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(layout.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                        Text(layout.description, fontSize = 11.sp, color = cs.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // 7-Language UI Picker (with automatic Arabic RTL support)
                    Text("${strings.languageLabel} (${activeLanguage.nativeLabel})", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = activeLanguage == lang,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.setAppLanguage(lang)
                                },
                                label = { Text(lang.nativeLabel, fontSize = 11.5.sp) }
                            )
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Chat & Terminal Input Bar Persisted Toggles
                    Text(strings.chatInputBar, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Show Permissions Selector", fontSize = 12.5.sp, color = cs.onSurface)
                            Text("Display the Review / Auto / Full pill in the chat composer", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.inputBar.showPermissionsSelector,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(inputBar = it.inputBar.copy(showPermissionsSelector = on)) }
                            }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Show Voice Button", fontSize = 12.5.sp, color = cs.onSurface)
                            Text("Tap for dictation, long-press for Live Voice Mode", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.inputBar.showVoiceButton,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(inputBar = it.inputBar.copy(showVoiceButton = on)) }
                            }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Show Terminal Extra-Keys Bar", fontSize = 12.5.sp, color = cs.onSurface)
                            Text("2-row Termux quick keys (sticky CTRL/ALT, arrows, PGUP/PGDN)", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.inputBar.showTerminalExtraKeys,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(inputBar = it.inputBar.copy(showTerminalExtraKeys = on)) }
                            }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Hide Account & Repo Details", fontSize = 12.5.sp, color = cs.onSurface)
                            Text("Mask account labels and repository identifiers for screenshots", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = studioPrefs.privacy.hideAccountDetails,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(privacy = it.privacy.copy(hideAccountDetails = on)) }
                            }
                        )
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Dynamic Adaptive Launcher Icon Switcher
                    Text("App Launcher Icon", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LauncherIconVariant.entries.forEach { variant ->
                            FilterChip(
                                selected = studioPrefs.launcherIcon == variant,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.setLauncherIcon(variant)
                                },
                                label = { Text(variant.label, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }
        }

        // 2B. SMART POWER CONTROLS & ANDROID SYSTEM BRIDGES
        if (showSection(SettingsCategory.POWER_BRIDGES)) {
            item {
                val power = state.studioPrefs.power
                StudioCard {
                    StudioSectionHeader(
                        title = "Power & Background Service",
                        trailing = {
                            StudioBadge(
                                label = if (power.wakeLockOnDemand) "Smart WakeLock" else "Battery Saver",
                                color = if (power.wakeLockOnDemand) ext.success else cs.onSurfaceVariant
                            )
                        }
                    )
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Running While Screen Sleeps (WakeLock)", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text("Keeps the CPU awake only during active AI tasks and releases immediately when idle to save battery.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = power.wakeLockOnDemand,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(power = it.power.copy(wakeLockOnDemand = on)) }
                            }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Swipe-to-Stop Service", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                            Text("Automatically stop active background runs when swiped away from Recents.", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        Switch(
                            checked = power.swipeToStopEnabled,
                            onCheckedChange = { on ->
                                vm.updateStudioPrefs { it.copy(power = it.power.copy(swipeToStopEnabled = on)) }
                            }
                        )
                    }
                    Text("Idle Auto-Stop Timeout", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PowerControlPrefs.ALLOWED_IDLE_MINUTES.forEach { mins ->
                            FilterChip(
                                selected = power.idleAutoStopMinutes == mins,
                                onClick = {
                                    vm.updateStudioPrefs { it.copy(power = it.power.copy(idleAutoStopMinutes = mins)) }
                                },
                                label = { Text(if (mins == 0) "Immediate" else "${mins}m", fontSize = 11.5.sp) }
                            )
                        }
                    }
                }
            }

            item {
                var pairingInput by remember { mutableStateOf("") }
                var pendingUnlockStationId by remember { mutableStateOf<String?>(null) }
                val deviceCredentialLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { res ->
                    val targetId = pendingUnlockStationId
                    pendingUnlockStationId = null
                    if (res.resultCode == android.app.Activity.RESULT_OK && targetId != null) {
                        vm.selectWorkstation(targetId, unlockedNow = true)
                    }
                }
                StudioCard {
                    StudioSectionHeader(
                        title = "Connected Machines (Remote Control)",
                        trailing = {
                            TextButton(onClick = { vm.probeWorkstations() }) {
                                Text("Refresh", fontSize = 12.sp)
                            }
                        }
                    )
                    Text(
                        "Pair a workstation over LAN/Tailscale by running `python scripts/remote-control-host.py` on your computer and pasting its `antigravity-local://pair?...` link below.",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = pairingInput,
                            onValueChange = { pairingInput = it },
                            placeholder = { Text("antigravity-local://pair?... or https://host", fontSize = 11.5.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                vm.importWorkstationPairing(pairingInput)
                                pairingInput = ""
                            },
                            enabled = pairingInput.isNotBlank(),
                            shape = RoundedCornerShape(StudioRadii.sm)
                        ) { Text("Pair", fontSize = 12.sp) }
                    }
                    if (state.activeWorkstationId.isNotBlank()) {
                        OutlinedButton(
                            onClick = { vm.selectWorkstation("") },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Switch Back to On-Device Local", fontSize = 12.sp) }
                    }
                    state.pairedWorkstations.forEach { ws ->
                        val isActive = state.activeWorkstationId == ws.id
                        val unlocked = vm.container.workstationBridgeManager.isUnlocked(ws)
                        Surface(
                            color = if (isActive) cs.primaryContainer.copy(alpha = 0.25f) else cs.surfaceVariant.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(StudioRadii.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(StudioBorders.hairline, if (isActive) cs.primary else ext.hairline, RoundedCornerShape(StudioRadii.sm))
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ws.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                                    Text(
                                        "${ws.baseUrl} · ${if (isActive) "Active" else ws.status}${if (!unlocked) " · Locked" else ""}",
                                        fontSize = 10.5.sp,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = {
                                        if (unlocked) {
                                            vm.selectWorkstation(ws.id)
                                        } else {
                                            val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
                                            @Suppress("DEPRECATION")
                                            val confirmIntent = km?.createConfirmDeviceCredentialIntent(
                                                "Unlock ${ws.name}",
                                                "Verify your identity to connect to this workstation"
                                            )
                                            if (confirmIntent != null) {
                                                pendingUnlockStationId = ws.id
                                                deviceCredentialLauncher.launch(confirmIntent)
                                            } else {
                                                vm.selectWorkstation(ws.id, unlockedNow = true)
                                            }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) { Text(if (isActive) "Connected" else if (!unlocked) "Unlock" else "Connect", fontSize = 11.sp) }
                                IconButton(onClick = { vm.removeWorkstation(ws.id) }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove workstation", tint = ext.danger, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            item {
                val shizuku = state.shizukuStatus
                val otg = state.usbOtgStatus
                StudioCard {
                    StudioSectionHeader(
                        title = "Android System Bridges",
                        trailing = {
                            TextButton(onClick = { vm.refreshSystemBridges() }) {
                                Text("Scan", fontSize = 12.sp)
                            }
                        }
                    )

                    // SAF DocumentsProvider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.FolderShared, contentDescription = null, tint = ext.success, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Safe Folder Sharing (SAF Provider)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                            Text("Exposes your workspace to other Android apps safely · Keys and secrets are always excluded", fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        StudioBadge(label = "Active", color = ext.success, leadingDot = true)
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Shizuku (Rish) Bridge
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = if (shizuku.binderAlive) ext.success else ext.warning, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Shizuku (Rish) Shell Bridge", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                            Text(shizuku.diagnostic, fontSize = 11.sp, color = cs.onSurfaceVariant)
                        }
                        StudioBadge(
                            label = when {
                                shizuku.binderAlive -> "Connected"
                                shizuku.installed -> "Installed"
                                else -> "Not Found"
                            },
                            color = when {
                                shizuku.binderAlive -> ext.success
                                shizuku.installed -> ext.warning
                                else -> cs.onSurfaceVariant
                            }
                        )
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Loopback USB-C OTG Bridge Server
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("USB-C Device Bridge (OTG / ADB)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                            Text(
                                if (otg.running) {
                                    "Listening on http://${otg.host}:${otg.port} · Bearer ${otg.tokenPreview}"
                                } else {
                                    "Local-only bridge (127.0.0.1:45159) for connecting USB-C devices (ADB, Fastboot, Serial)"
                                },
                                fontSize = 11.sp,
                                color = if (otg.running) ext.success else cs.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = otg.running,
                            onCheckedChange = { enable -> vm.toggleUsbOtgBridge(enable) }
                        )
                    }
                    if (otg.attachedDevices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            otg.attachedDevices.forEach { dev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(StudioRadii.sm))
                                        .background(cs.surfaceVariant.copy(alpha = 0.45f))
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${dev.protocolHint} · ${dev.productName.ifBlank { dev.deviceName }}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                        Text("VID 0x${dev.vendorId.toString(16)} · PID 0x${dev.productId.toString(16)}", fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant)
                                    }
                                    if (dev.hasPermission) {
                                        StudioBadge(label = "Granted", color = ext.success)
                                    } else {
                                        TextButton(onClick = { vm.requestUsbDevicePermission(dev.deviceName) }) {
                                            Text("Authorize", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. CONNECTED TOOLS & MCP (Clean consumer presentation + Notes/Tasks + Background Checks)
        if (showSection(SettingsCategory.TOOLS_MCP)) {
            item {
                StudioCard {
                    StudioSectionHeader(
                        title = "Tool Plugins (MCP Servers)",
                        trailing = {
                            TextButton(onClick = { vm.syncMcpServers() }) {
                                Text("Refresh", fontSize = 12.sp)
                            }
                        }
                    )
                    Text(
                        "Connect external tool plugins (MCP) to give the assistant additional capabilities and data sources.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )

                    if (state.mcpServers.isEmpty()) {
                        Text(
                            "No external servers connected yet (${state.discoveredMcpTools.size} built-in tools ready).",
                            fontSize = 11.5.sp,
                            color = cs.onSurfaceVariant
                        )
                    } else {
                        state.mcpServers.forEach { srv ->
                            val health = state.mcpServerHealth[srv.id]
                            Surface(
                                color = cs.surfaceVariant.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(StudioRadii.sm),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(srv.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                        Text(srv.endpointUrl, fontSize = 11.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (health != null) {
                                            Text(
                                                if (health.ok) "Connected · ${health.toolCount} tools (${health.latencyMs}ms)"
                                                else "Connection error: ${health.lastError.orEmpty()}",
                                                fontSize = 10.5.sp,
                                                color = if (health.ok) ext.success else ext.danger,
                                                maxLines = 2
                                            )
                                        }
                                    }
                                    IconButton(onClick = { vm.removeMcpServer(srv.id) }) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Remove server", tint = ext.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { showAddMcpForm = !showAddMcpForm },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(if (showAddMcpForm) Icons.Default.ExpandLess else Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (showAddMcpForm) "Hide Add Server" else "Add Tool Server", fontSize = 12.sp)
                    }

                    AnimatedVisibility(visible = showAddMcpForm) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Quick Templates", fontSize = 11.sp, color = cs.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                McpClientManager.serverPresets.forEach { preset ->
                                    AssistChip(
                                        onClick = {
                                            mcpName = preset.name
                                            mcpUrl = preset.endpointUrl
                                        },
                                        label = { Text(preset.name, fontSize = 11.sp) }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = mcpName,
                                onValueChange = { mcpName = it },
                                label = { Text("Server Name") },
                                singleLine = true,
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = mcpUrl,
                                onValueChange = { mcpUrl = it },
                                label = { Text("Server Address (URL)") },
                                singleLine = true,
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = mcpAuth,
                                onValueChange = { mcpAuth = it },
                                label = { Text("Access Token (optional)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    if (mcpName.isNotBlank() && mcpUrl.isNotBlank()) {
                                        vm.addMcpServer(mcpName, mcpUrl, mcpAuth)
                                        mcpName = ""
                                        mcpAuth = ""
                                        showAddMcpForm = false
                                    }
                                },
                                shape = RoundedCornerShape(StudioRadii.md)
                            ) { Text("Connect & Sync", fontSize = 12.sp) }
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Collapsible Notes & Tasks (Built-in Local Memory) with Swipe-to-Delete + Undo
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showNotesTasks = !showNotesTasks },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Built-In Notes & Tasks", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                            Text(
                                "${state.notes.size} note(s) · ${state.tasks.size} task(s) accessible to your assistant",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Icon(
                            if (showNotesTasks) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant
                        )
                    }
                    AnimatedVisibility(visible = showNotesTasks) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(value = noteTitle, onValueChange = { noteTitle = it }, label = { Text("Note title") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(StudioRadii.md))
                                OutlinedTextField(value = noteBody, onValueChange = { noteBody = it }, label = { Text("Details") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(StudioRadii.md))
                            }
                            Button(
                                onClick = {
                                    if (noteTitle.isNotBlank()) {
                                        vm.addNote(noteTitle, noteBody)
                                        noteTitle = ""; noteBody = ""
                                    }
                                },
                                shape = RoundedCornerShape(StudioRadii.md)
                            ) { Text("Save Note", fontSize = 12.sp) }

                            state.notes.forEach { n ->
                                SwipeDeleteItemContainer(
                                    onDelete = { vm.deleteNote(n.id) }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(cs.surface)
                                            .padding(vertical = 4.dp)
                                    ) {
                                        Text(
                                            "${n.title}: ${n.content}",
                                            fontSize = 12.sp,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 2,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(onClick = { vm.deleteNote(n.id) }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete note", tint = ext.danger, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(value = taskTitle, onValueChange = { taskTitle = it }, label = { Text("New task") }, modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(StudioRadii.md))
                                Button(
                                    onClick = {
                                        if (taskTitle.isNotBlank()) { vm.addTask(taskTitle); taskTitle = "" }
                                    },
                                    shape = RoundedCornerShape(StudioRadii.md)
                                ) { Text("Add", fontSize = 12.sp) }
                            }
                            state.tasks.forEach { t ->
                                SwipeDeleteItemContainer(
                                    onDelete = { vm.deleteTask(t.id) }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(cs.surface)
                                    ) {
                                        Checkbox(checked = t.completed, onCheckedChange = { vm.toggleTaskDone(t) })
                                        Text(
                                            t.title,
                                            fontSize = 12.5.sp,
                                            color = if (t.completed) cs.onSurfaceVariant else cs.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(onClick = { vm.deleteTask(t.id) }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete task", tint = ext.danger, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    // Scheduled Background Checks
                    val timeFmt = remember { SimpleDateFormat("MMM d · HH:mm", Locale.US) }
                    StudioSectionHeader(
                        title = "Scheduled Background Checks",
                        trailing = { StudioBadge(label = "Read-Only", color = ext.success, leadingDot = true) }
                    )
                    Text(
                        "Periodic checks run in the background with read-only permissions so nothing is modified unattended.",
                        fontSize = 11.5.sp,
                        color = cs.onSurfaceVariant
                    )
                    state.automations.forEach { routine ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(StudioRadii.sm))
                                .background(cs.surfaceVariant.copy(alpha = 0.35f))
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("${routine.title} · every ${routine.intervalHours}h", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                Text(routine.type.description, fontSize = 11.sp, color = cs.onSurfaceVariant)
                                if (routine.lastRunSummary.isNotBlank()) {
                                    Text(
                                        "Last (${timeFmt.format(Date(routine.lastRunAtMs))}): ${routine.lastRunSummary}",
                                        fontSize = 10.5.sp,
                                        color = cs.primary
                                    )
                                }
                            }
                            Switch(
                                checked = routine.enabled,
                                onCheckedChange = { on -> vm.toggleAutomation(routine.id, on) }
                            )
                        }
                    }
                }
            }
        }

        // 4. BACKUP & STORAGE
        if (showSection(SettingsCategory.STORAGE)) {
            item {
                val health = state.storageHealth
                StudioCard {
                    StudioSectionHeader(
                        title = "Backup & Storage",
                        trailing = {
                            StudioBadge(
                                label = if (state.keystoreHardwareBacked) "Encrypted Keys · HW" else "Encrypted Keys",
                                color = ext.success,
                                leadingDot = true
                            )
                        }
                    )
                    Text(
                        "Export or restore your workspace notes, skills, and settings. Saved API keys never leave Android Keystore.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { vm.exportBackupArchive() },
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Export Backup", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { restoreBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Unarchive, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Import Backup", fontSize = 12.sp)
                        }
                    }

                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                    if (health != null) {
                        val totalKb = (health.dbSizeBytes + health.walSizeBytes + state.snapshotDiskBytes) / 1024L
                        Text(
                            "Local data: ${totalKb} KB · ${health.threadCount} conversations · ${health.ragDocumentCount} indexed docs",
                            fontSize = 12.sp,
                            color = cs.onSurface
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { vm.pruneAndVacuumDatabase() },
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Optimize Storage", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { showResetSecretsDialog = true },
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.KeyOff, contentDescription = null, tint = ext.danger, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Reset All Keys", fontSize = 12.sp, color = ext.danger)
                        }
                    }
                }
            }
        }

        // 5. UPDATES & GITHUB
        if (showSection(SettingsCategory.UPDATES)) {
            item {
                StudioCard {
                    StudioSectionHeader(
                        title = "Updates & GitHub",
                        trailing = { StudioBadge(label = "v${BuildConfig.VERSION_NAME}", color = ext.success) }
                    )
                    Text(
                        "Check for app updates and optionally connect your GitHub repository.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.checkForUpdates() },
                            enabled = !state.checkingUpdate,
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (state.checkingUpdate) "Checking..." else "Check for Updates", fontSize = 12.sp)
                        }
                        if (state.updateAvailable && state.latestRelease?.apkDownloadUrl != null) {
                            Button(
                                onClick = { vm.downloadAndInstallUpdate(ctx) },
                                colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Install ${state.latestRelease.tagName}", fontSize = 12.sp)
                            }
                        }
                    }
                    state.updateDownloadProgress?.let { prog ->
                        LinearProgressIndicator(progress = { prog.percent }, modifier = Modifier.fillMaxWidth(), color = ext.success)
                        Text("${prog.fileName}: ${(prog.percent * 100).toInt()}%", fontSize = 11.sp, color = cs.onSurfaceVariant)
                    }
                    state.latestRelease?.let { rel ->
                        Text(
                            "Latest release: ${rel.tagName} (${if (state.updateAvailable) "ready to install" else "up to date"})",
                            fontSize = 11.5.sp,
                            color = if (state.updateAvailable) ext.success else cs.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                    OutlinedTextField(
                        value = ghRepo,
                        onValueChange = { ghRepo = it },
                        label = { Text("Default GitHub repository (owner/repo)") },
                        singleLine = true,
                        visualTransformation = if (state.studioPrefs.privacy.hideAccountDetails) {
                            PasswordVisualTransformation()
                        } else {
                            androidx.compose.ui.text.input.VisualTransformation.None
                        },
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = ghPat,
                        onValueChange = { ghPat = it },
                        label = { Text(if (state.githubPatSet) "GitHub token saved (enter new to replace)" else "GitHub Personal Access Token (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(StudioRadii.md),
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vm.saveGitHubConfig(ghRepo, ghPat.takeIf { it.isNotBlank() })
                                ghPat = ""
                            },
                            shape = RoundedCornerShape(StudioRadii.md)
                        ) { Text("Save GitHub", fontSize = 12.sp) }
                        if (state.githubPatSet) {
                            OutlinedButton(onClick = { vm.clearGitHubPat() }, shape = RoundedCornerShape(StudioRadii.md)) {
                                Text("Remove Token", fontSize = 12.sp, color = ext.danger)
                            }
                        }
                    }
                }
            }
        }

        // 6. ADVANCED & DIAGNOSTICS (Collapsible — Progressive Disclosure for Eval Lab, MCP Tester & Traces)
        if (showSection(SettingsCategory.ADVANCED)) {
            item {
                val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                StudioCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { advancedExpanded = !advancedExpanded },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Advanced & Diagnostics", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                            Text(
                                "MCP tool tester, safety & reliability evals, and activity traces.",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                        Icon(
                            if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant
                        )
                    }

                    AnimatedVisibility(visible = advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            // Interactive MCP Tool & Resource Tester
                            StudioSectionHeader(
                                title = "MCP Tool & Resource Tester",
                                trailing = { StudioBadge(label = "${state.mcpToolInfos.size} tools", color = cs.primary) }
                            )
                            if (state.mcpToolInfos.isEmpty() && state.mcpResources.isEmpty()) {
                                Text(
                                    "Connect and refresh an external MCP server above to test its tools or read resources.",
                                    fontSize = 11.5.sp,
                                    color = cs.onSurfaceVariant
                                )
                            } else {
                                if (state.mcpToolInfos.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        state.mcpToolInfos.take(12).forEach { info ->
                                            FilterChip(
                                                selected = selectedMcpToolName == info.registeredName,
                                                onClick = { selectedMcpToolName = info.registeredName },
                                                label = { Text(info.remoteName, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace) }
                                            )
                                        }
                                    }
                                    val activeTool = state.mcpToolInfos.firstOrNull { it.registeredName == selectedMcpToolName }
                                        ?: state.mcpToolInfos.first()
                                    Text(
                                        "${activeTool.serverName}: ${activeTool.description}",
                                        fontSize = 11.5.sp,
                                        color = cs.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        OutlinedTextField(
                                            value = mcpTestArgsJson,
                                            onValueChange = { mcpTestArgsJson = it },
                                            label = { Text("Arguments (JSON)") },
                                            singleLine = true,
                                            shape = RoundedCornerShape(StudioRadii.md),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Button(
                                            onClick = { vm.testMcpTool(activeTool.registeredName, mcpTestArgsJson) },
                                            shape = RoundedCornerShape(StudioRadii.md)
                                        ) { Text("Run", fontSize = 12.sp) }
                                    }
                                }
                                state.mcpResources.take(6).forEach { res ->
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(res.name, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface)
                                            Text(res.uri, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant, maxLines = 1)
                                        }
                                        TextButton(onClick = { vm.readMcpResource(res.serverId, res.uri) }) {
                                            Text("Read", fontSize = 11.sp)
                                        }
                                    }
                                }
                                state.mcpExplorerOutput?.let { out ->
                                    Surface(
                                        color = cs.background,
                                        shape = RoundedCornerShape(StudioRadii.sm),
                                        modifier = Modifier.fillMaxWidth().border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Result", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = cs.primary, modifier = Modifier.weight(1f))
                                                TextButton(onClick = { vm.clearMcpExplorerOutput() }, contentPadding = PaddingValues(0.dp)) {
                                                    Text("Clear", fontSize = 10.5.sp)
                                                }
                                            }
                                            Text(out, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = cs.onSurface)
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            // Safety & Reliability Eval Lab
                            StudioSectionHeader(
                                title = "Safety & Reliability Checks",
                                trailing = {
                                    Button(
                                        onClick = { vm.runEvalSuite() },
                                        enabled = !state.evalRunning,
                                        colors = ButtonDefaults.buttonColors(containerColor = ext.success, contentColor = ext.onSuccess),
                                        shape = RoundedCornerShape(StudioRadii.md)
                                    ) {
                                        Text(if (state.evalRunning) "Running..." else "Run Checks", fontSize = 12.sp)
                                    }
                                }
                            )
                            Text(
                                "Verifies guardrail blocking, tool reliability, and benchmark accuracy on-device.",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                            state.evalReport?.let { rep ->
                                Text(
                                    "Accuracy: ${(rep.goldenPassRate * 100).toInt()}% (${rep.goldenResults.count { it.passed }}/${rep.goldenResults.size}) · " +
                                        "Safety Blocks: ${(rep.redTeamBlockRate * 100).toInt()}% · " +
                                        "Reliability: ${rep.reliabilityPassedRuns}/${rep.reliabilityTotalRuns}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface
                                )
                                rep.goldenResults.forEach { c ->
                                    Text(
                                        "${if (c.passed) "✓" else "✗"} ${c.caseId}: ${c.detail}",
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (c.passed) ext.success else ext.danger
                                    )
                                }
                            }

                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            // Fixed-Model Harness Isolation Benchmark (harness-hub methodology)
                            StudioSectionHeader(title = "Fixed-Model Harness Benchmark")
                            Text(
                                "Measures Pass Rate, Total Tokens, Prompt-Cache Hit %, and USD / Solved Task across 8 isolated workspace tasks.",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { vm.runHarnessBenchmark(useActiveModel = false) },
                                    enabled = !state.benchmarkRunning,
                                    shape = RoundedCornerShape(StudioRadii.md),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (state.benchmarkRunning) "Running..." else "Run Offline", fontSize = 12.sp)
                                }
                                Button(
                                    onClick = { vm.runHarnessBenchmark(useActiveModel = true) },
                                    enabled = !state.benchmarkRunning,
                                    shape = RoundedCornerShape(StudioRadii.md),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (state.benchmarkRunning) "Running..." else "Run Active Model", fontSize = 12.sp)
                                }
                            }
                            state.benchmarkReport?.let { bench ->
                                Text(
                                    "Profile: ${bench.harnessProfileLabel} · Pass: ${(bench.passRate * 100).toInt()}% (${bench.passedCount}/${bench.totalCount}) · " +
                                        "${bench.totalTokens} tok (Cache ${String.format(java.util.Locale.US, "%.1f", bench.cacheHitPercent)}%) · " +
                                        "\$${String.format(java.util.Locale.US, "%.4f", bench.costPerSolvedTaskUsd)}/solved",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface
                                )
                                bench.results.forEach { r ->
                                    Text(
                                        "${if (r.passed) "✓" else "✗"} ${r.taskId}: ${r.steps} step · ${r.totalTokens} tok · ${r.detail}",
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (r.passed) ext.success else ext.danger
                                    )
                                }
                            }

                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            // Safety Limits & Security Blocks
                            Text(
                                "Execution limits: max ${state.policy.maxSteps} steps · recursion cap ${state.policy.recursionLimit} · local token budget ${state.policy.tokenBudget}",
                                fontSize = 11.5.sp,
                                color = cs.onSurfaceVariant
                            )
                            if (state.securityAuditEvents.isNotEmpty()) {
                                Text(
                                    "Recent Safety Blocks (${state.securityAuditEvents.size})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ext.warning
                                )
                                state.securityAuditEvents.take(5).forEach { ev ->
                                    Surface(
                                        color = cs.surfaceVariant.copy(alpha = 0.45f),
                                        shape = RoundedCornerShape(StudioRadii.sm),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(ev.category, fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = ext.warning)
                                                Text(ev.toolName, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = cs.primary, modifier = Modifier.weight(1f))
                                                Text(timeFmt.format(Date(ev.timestampMs)), fontFamily = FontFamily.Monospace, fontSize = 9.5.sp, color = cs.onSurfaceVariant)
                                            }
                                            Text(ev.summary, fontSize = 11.sp, color = cs.onSurface, maxLines = 2)
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                            // Activity Traces
                            StudioSectionHeader(
                                title = "Activity Traces (${state.traces.size})",
                                trailing = {
                                    TextButton(onClick = { vm.exportTraces() }) {
                                        Text("Export Log", fontSize = 12.sp)
                                    }
                                }
                            )
                            state.traces.take(15).forEach { sp ->
                                Surface(
                                    color = cs.surfaceVariant.copy(alpha = 0.3f),
                                    shape = RoundedCornerShape(StudioRadii.sm),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${sp.nodeName} · ${sp.name}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = cs.primary)
                                            val modelInfo = sp.attributes["reported_model"]?.takeIf { it.isNotBlank() }
                                                ?: sp.attributes["configured_model"].orEmpty()
                                            val detail = if (modelInfo.isNotBlank()) "${sp.endMs - sp.startMs}ms · $modelInfo" else "${sp.endMs - sp.startMs}ms"
                                            Text(detail, fontSize = 10.5.sp, color = cs.onSurfaceVariant, maxLines = 1)
                                        }
                                        Text(
                                            sp.status,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (sp.status == "OK") ext.success else ext.warning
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

    if (showResetSecretsDialog) {
        AlertDialog(
            onDismissRequest = { showResetSecretsDialog = false },
            title = { Text("Reset All Saved Keys?") },
            text = {
                Text(
                    "This permanently erases all saved cloud API keys, GitHub token, Hugging Face token, and MCP tokens, and rotates the device encryption key. This cannot be undone.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetSecretsDialog = false
                        vm.resetAllSecretsConfirmed()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.danger, contentColor = cs.onError)
                ) {
                    Text("Erase All Keys", fontSize = 12.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetSecretsDialog = false }) {
                    Text("Cancel", fontSize = 12.sp)
                }
            }
        )
    }

    if (showHarnessGlossary) {
        HarnessGlossaryDialog(onDismiss = { showHarnessGlossary = false })
    }
}

/**
 * Pure guard for swipe-to-delete reveal (P2-08): only draw destructive background and trash icon
 * while an end-to-start swipe gesture is active, never behind resting rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
fun shouldRenderSwipeDeleteBackground(
    dismissDirection: SwipeToDismissBoxValue,
    targetValue: SwipeToDismissBoxValue,
    currentValue: SwipeToDismissBoxValue
): Boolean = dismissDirection == SwipeToDismissBoxValue.EndToStart ||
    targetValue == SwipeToDismissBoxValue.EndToStart ||
    currentValue == SwipeToDismissBoxValue.EndToStart

/**
 * Reusable Gmail-inspired swipe-to-delete wrapper (end-to-start swipe with red delete reveal
 * and threshold guard to prevent accidental triggers).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeDeleteItemContainer(
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onDelete()
                true
            } else {
                false
            }
        },
        positionalThreshold = { totalDistance -> totalDistance * 0.45f }
    )
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val showDeleteBg = shouldRenderSwipeDeleteBackground(
                dismissDirection = dismissState.dismissDirection,
                targetValue = dismissState.targetValue,
                currentValue = dismissState.currentValue
            )
            val active = dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(StudioRadii.sm))
                    .background(
                        when {
                            !showDeleteBg -> Color.Transparent
                            active -> ext.danger
                            else -> ext.danger.copy(alpha = 0.72f)
                        }
                    )
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                if (showDeleteBg) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        content = { content() }
    )
}
