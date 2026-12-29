package com.localagent.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
                    FilledTonalButton(onClick = { showAddCatalogDialog = true }) {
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
                val needsReview = item.id in state.pausedPluginIds
                MarketplaceItemCard(
                    item = item,
                    isInstalled = isInstalled,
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
        AlertDialog(
            onDismissRequest = { showAddCatalogDialog = false },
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
                        onValueChange = { catalogUrl = it },
                        label = { Text("Catalog JSON URL (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = catalogUrl.startsWith("https://") && catalogUrl.length > 10,
                    onClick = {
                        val url = catalogUrl.trim()
                        showAddCatalogDialog = false
                        vm.importCustomMarketplaceUrl(url)
                    }
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddCatalogDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MarketplaceItemCard(
    item: MarketplaceItem,
    isInstalled: Boolean,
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
                                onClick = onUninstall,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text(removeLabel, fontSize = 11.5.sp, color = ext.danger)
                            }
                        }
                        else -> {
                            Button(
                                onClick = onInstall,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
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
