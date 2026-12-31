package com.pocket.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocket.app.core.llm.CloudProviderCatalog
import com.pocket.app.ui.MainUiState
import com.pocket.app.ui.MainViewModel
import com.pocket.app.ui.designsystem.StudioBadge
import com.pocket.app.ui.designsystem.StudioSpacing
import com.pocket.app.ui.screens.models.providersHubTabContent
import com.pocket.app.ui.theme.LocalAgentColors

@Composable
fun ModelsScreen(state: MainUiState, vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var pendingDeleteProfile by remember { mutableStateOf<Pair<String, String>?>(null) }
    val providerCounts = remember(state.cloudProfiles) {
        CloudProviderCatalog.countConnectedProviders(state.cloudProfiles)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = StudioSpacing.lg, vertical = StudioSpacing.md),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Models & Providers", style = MaterialTheme.typography.titleLarge, color = cs.onBackground, modifier = Modifier.weight(1f))
                StudioBadge(
                    label = providerCounts.badgeLabel(),
                    color = ext.success,
                    leadingDot = true
                )
            }
            Text(
                "Connect Cloud APIs or self-hosted LAN servers (Ollama, LM Studio, vLLM) · Active: ${state.llmConfig.providerType.label}",
                fontSize = 12.sp,
                color = cs.onSurfaceVariant
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            providersHubTabContent(
                state = state,
                vm = vm,
                onRequestDeleteProfile = { id, label -> pendingDeleteProfile = id to label }
            )
        }
    }

    pendingDeleteProfile?.let { (delId, delLabel) ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            title = { Text("Remove API Key?") },
            text = { Text("Remove saved API key profile \"$delLabel\" from Keystore?", fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteCloudProfile(delId)
                        pendingDeleteProfile = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.danger, contentColor = cs.onError)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) { Text("Cancel") }
            }
        )
    }
}
