package com.localagent.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.i18n.LocalAppStrings
import com.localagent.app.core.marketplace.MarketplaceItem
import com.localagent.app.core.marketplace.MarketplaceItemKind
import com.localagent.app.core.marketplace.PluginMarketplaceRepository
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Smart Android Plugin & Customizations Marketplace Screen:
 * Mirrors Antigravity's shelf-based Marketplace (`Built for Android` first, followed by
 * `Developer & Web MCPs` and `Skills & Workflows`) plus Custom Marketplace URL importing.
 */
@Composable
fun MarketplaceScreen(
    state: MainUiState,
    vm: MainViewModel
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val strings = LocalAppStrings.current

    var query by remember { mutableStateOf("") }
    var showAddCatalogDialog by remember { mutableStateOf(false) }
    var catalogUrl by remember { mutableStateOf("https://") }
    var catalogError by remember { mutableStateOf<String?>(null) }

    val dismissCatalogDialog = {
        if (!state.isImportingCatalog) {
            showAddCatalogDialog = false
            catalogUrl = "https://"
            catalogError = null
        }
    }

    val trimmedCatalogUrl = catalogUrl.trim()
    val isCatalogUrlValid = trimmedCatalogUrl.startsWith("https://") && trimmedCatalogUrl.length > 10
    val submitCatalogImport = {
        if (isCatalogUrlValid && !state.isImportingCatalog) {
            catalogError = null
            vm.importCustomMarketplaceUrl(trimmedCatalogUrl) { res ->
                res.onSuccess {
                    showAddCatalogDialog = false
                    catalogUrl = "https://"
                    catalogError = null
                }.onFailure { err ->
                    catalogError = err.message?.takeIf { it.isNotBlank() } ?: "Failed to import custom marketplace."
                }
            }
        }
    }

    val allItems = state.marketplaceItems
    val installedIds = state.installedMarketplaceIds

    val filtered = remember(allItems, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allItems else allItems.filter {
            it.name.lowercase().contains(q) ||
                it.description.lowercase().contains(q) ||
                it.shelf.lowercase().contains(q) ||
                it.badge.lowercase().contains(q)
        }
    }

    val groupedShelves = remember(filtered) {
        val preferredOrder = listOf(
            PluginMarketplaceRepository.SHELF_ANDROID,
            PluginMarketplaceRepository.SHELF_MCP,
            PluginMarketplaceRepository.SHELF_SKILLS
        )
        val byShelf = filtered.groupBy { it.shelf }
        val ordered = preferredOrder.mapNotNull { shelf -> byShelf[shelf]?.let { shelf to it } }
        val extras = byShelf.filterKeys { it !in preferredOrder }.toList()
        ordered + extras
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(strings.marketplaceTitle, style = MaterialTheme.typography.titleLarge, color = cs.onBackground)
                        Text(
                            "Install Android bridges, Streamable HTTP MCP presets, and slash-command skills.",
                            fontSize = 12.sp,
                            color = cs.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            catalogUrl = "https://"
                            catalogError = null
                            showAddCatalogDialog = true
                        },
                        modifier = Modifier.testTag("marketplace_source_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Source", fontSize = 12.sp)
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(StudioRadii.md),
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    placeholder = { Text("Search plugins, MCP servers, and skills...", fontSize = 12.5.sp) }
                )
            }
        }

        groupedShelves.forEach { (shelfName, shelfItems) ->
            item(key = "shelf_$shelfName") {
                val displayShelf = if (shelfName == PluginMarketplaceRepository.SHELF_ANDROID) {
                    strings.builtForAndroid
                } else shelfName
                StudioSectionHeader(
                    title = displayShelf,
                    trailing = {
                        StudioBadge(label = "${shelfItems.size}", color = cs.primary)
                    }
                )
            }
            items(shelfItems, key = { it.id }) { item ->
                val isInstalled = item.id in installedIds
                val isBusy = item.id in state.busyMarketplaceIds
                val needsReview = item.id in state.pausedPluginIds
                MarketplaceItemCard(
                    item = item,
                    isInstalled = isInstalled,
                    isBusy = isBusy,
                    needsReview = needsReview,
                    installLabel = strings.install,
                    installedLabel = strings.installed,
                    removeLabel = strings.uninstall,
                    onInstall = { vm.installMarketplaceItem(item) },
                    onUninstall = { vm.uninstallMarketplaceItem(item) },
                    onApproveReview = { vm.approvePluginAfterReview(item.id) }
                )
            }
        }
    }

    if (showAddCatalogDialog) {
        @OptIn(ExperimentalComposeUiApi::class)
        AlertDialog(
            onDismissRequest = dismissCatalogDialog,
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("Add Custom Marketplace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Import a JSON plugin/MCP catalog over HTTPS.",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = catalogUrl,
                        onValueChange = {
                            catalogUrl = it
                            if (catalogError != null) catalogError = null
                        },
                        label = { Text("Catalog JSON URL (https://...)") },
                        singleLine = true,
                        enabled = !state.isImportingCatalog,
                        isError = catalogError != null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitCatalogImport() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("marketplace_source_url_input")
                    )
                    if (state.isImportingCatalog) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                "Importing catalog...",
                                fontSize = 12.sp,
                                color = cs.onSurfaceVariant
                            )
                        }
                    }
                    catalogError?.let { errText ->
                        Text(
                            errText,
                            color = cs.error,
                            fontSize = 11.5.sp,
                            modifier = Modifier.testTag("marketplace_source_error")
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = isCatalogUrlValid && !state.isImportingCatalog,
                    onClick = submitCatalogImport,
                    modifier = Modifier.testTag("marketplace_source_import_button")
                ) {
                    if (state.isImportingCatalog) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = cs.onPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !state.isImportingCatalog,
                    onClick = dismissCatalogDialog
                ) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MarketplaceItemCard(
    item: MarketplaceItem,
    isInstalled: Boolean,
    isBusy: Boolean = false,
    needsReview: Boolean = false,
    installLabel: String,
    installedLabel: String,
    removeLabel: String,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    onApproveReview: () -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors

    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                color = cs.primary.copy(alpha = 0.12f),
                shape = RoundedCornerShape(StudioRadii.md),
                modifier = Modifier
                    .size(40.dp)
                    .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.28f), RoundedCornerShape(StudioRadii.md))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        when (item.kind) {
                            MarketplaceItemKind.BUILT_IN_ANDROID -> Icons.Default.PhoneAndroid
                            MarketplaceItemKind.MCP_SERVER -> Icons.Default.Hub
                            MarketplaceItemKind.SKILL -> Icons.Default.AutoFixHigh
                        },
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        item.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    StudioBadge(
                        label = if (needsReview) "Needs review" else item.badge,
                        color = if (needsReview) ext.warning else if (isInstalled) ext.success else cs.tertiary
                    )
                }
                Text(
                    item.description,
                    fontSize = 12.sp,
                    color = cs.onSurfaceVariant,
                    lineHeight = 16.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "v${item.version}" + if (item.skillCommand.isNotBlank()) " · /${item.skillCommand}" else "",
                        fontSize = 10.5.sp,
                        color = cs.onSurfaceVariant
                    )
                    when {
                        needsReview -> {
                            Button(
                                enabled = !isBusy,
                                onClick = onApproveReview,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text("Review & Enable", fontSize = 11.5.sp)
                            }
                        }
                        item.kind == MarketplaceItemKind.BUILT_IN_ANDROID -> {
                            StudioBadge(label = installedLabel, color = ext.success, leadingDot = true)
                        }
                        isInstalled -> {
                            OutlinedButton(
                                enabled = !isBusy,
                                onClick = onUninstall,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(removeLabel, fontSize = 11.5.sp, color = if (isBusy) cs.onSurfaceVariant else ext.danger)
                            }
                        }
                        else -> {
                            Button(
                                enabled = !isBusy,
                                onClick = onInstall,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.dp,
                                        color = cs.onPrimary
                                    )
                                } else {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(installLabel, fontSize = 11.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
