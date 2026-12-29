package com.localagent.app.ui.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioCard
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSectionHeader
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Wave 2 Add-On Pack 2: Live Token, Speed & Cost Telemetry Sheet.
 * Opened by tapping the top-bar context `%` pill in Chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioTelemetrySheet(
    state: MainUiState,
    lastPerfSummary: String,
    onCompactHistory: () -> Unit,
    onPruneStaleTools: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val bd = state.tokenBreakdown
    val totalEst = bd.totalTokens.coerceAtLeast(1)
    val maxCtx = state.contextMaxTokens.coerceAtLeast(1024)
    val pct = ((state.contextUsedTokens * 100) / maxCtx).coerceIn(0, 100)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Context & Speed Telemetry",
                subtitle = "${state.contextUsedTokens} / $maxCtx tokens ($pct%)",
                icon = Icons.Default.Insights,
                onDismiss = onDismiss
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = StudioSpacing.lg),
                contentPadding = PaddingValues(vertical = StudioSpacing.md),
                verticalArrangement = Arrangement.spacedBy(StudioSpacing.md)
            ) {
                // Active Model Runtime Identity Card (Configured vs Last Turn Responder, Host, Capabilities)
                item {
                    val configuredRuntime = com.localagent.app.core.llm.ModelRuntimeInfo.fromConfig(state.llmConfig)
                    val lastMsgRuntime = state.messages.lastOrNull { it.runtimeInfo != null }?.runtimeInfo
                    val lastMatchesConfigured = lastMsgRuntime != null &&
                        lastMsgRuntime.providerId == configuredRuntime.providerId &&
                        lastMsgRuntime.configuredModel.equals(configuredRuntime.configuredModel, ignoreCase = true)
                    val displayRuntime = if (lastMatchesConfigured) lastMsgRuntime!! else configuredRuntime

                    StudioCard {
                        StudioSectionHeader(
                            title = "Active Model Runtime",
                            trailing = {
                                StudioBadge(
                                    label = if (displayRuntime.isLocal) "Local" else "Cloud",
                                    color = if (displayRuntime.isLocal) ext.success else cs.primary,
                                    leadingDot = true
                                )
                            }
                        )
                        RuntimeInfoRow("Provider", displayRuntime.providerDisplayName.ifBlank { "Unavailable" })
                        RuntimeInfoRow("Configured Model", displayRuntime.configuredModel.ifBlank { "Unavailable" })
                        RuntimeInfoRow(
                            "API-Reported Model",
                            displayRuntime.reportedModel ?: "Not reported yet"
                        )
                        if (lastMsgRuntime != null && !lastMatchesConfigured) {
                            RuntimeInfoRow(
                                "Last Turn Responder",
                                "${lastMsgRuntime.providerDisplayName} · ${lastMsgRuntime.effectiveModelId()}" +
                                    if (lastMsgRuntime.failoverActive) " (failover)" else ""
                            )
                        }
                        if (displayRuntime.endpointHost.isNotBlank()) {
                            RuntimeInfoRow("Endpoint Host", displayRuntime.endpointHost)
                        }
                        val caps = buildList {
                            if (displayRuntime.supportsToolCalling) add("Tools")
                            when (displayRuntime.supportsVision) {
                                true -> add("Vision")
                                false -> add("Text-only")
                                null -> add("Vision unverified")
                            }
                            if (displayRuntime.contextLength > 0) add("${displayRuntime.contextLength} ctx")
                            if (displayRuntime.failoverActive) add("Failover active")
                        }.joinToString(" · ")
                        RuntimeInfoRow("Capabilities", caps)
                    }
                }

                // Context Window Breakdown Card
                item {
                    StudioCard {
                        StudioSectionHeader(
                            title = "Context Window Breakdown",
                            trailing = {
                                StudioBadge(
                                    label = "$pct% used",
                                    color = when {
                                        pct >= 85 -> ext.danger
                                        pct >= 65 -> ext.warning
                                        else -> ext.success
                                    }
                                )
                            }
                        )
                        LinearProgressIndicator(
                            progress = { (state.contextUsedTokens.toFloat() / maxCtx.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(StudioRadii.pill)),
                            color = when {
                                pct >= 85 -> ext.danger
                                pct >= 65 -> ext.warning
                                else -> cs.primary
                            },
                            trackColor = cs.surfaceVariant
                        )

                        // Stacked segment bar (System / RAG / Tools / History)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(StudioRadii.pill))
                                .background(cs.surfaceVariant),
                            horizontalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            if (bd.systemTokens > 0) {
                                Box(Modifier.fillMaxHeight().weight(bd.systemTokens.toFloat() / totalEst).background(cs.primary))
                            }
                            if (bd.ragTokens > 0) {
                                Box(Modifier.fillMaxHeight().weight(bd.ragTokens.toFloat() / totalEst).background(cs.tertiary))
                            }
                            if (bd.toolsTokens > 0) {
                                Box(Modifier.fillMaxHeight().weight(bd.toolsTokens.toFloat() / totalEst).background(ext.warning))
                            }
                            if (bd.historyTokens > 0) {
                                Box(Modifier.fillMaxHeight().weight(bd.historyTokens.toFloat() / totalEst).background(ext.success))
                            }
                        }

                        BreakdownLegendRow("System + Persona", bd.systemTokens, cs.primary)
                        BreakdownLegendRow("RAG Knowledge", bd.ragTokens, cs.tertiary)
                        BreakdownLegendRow("Tool Schemas + Outputs", bd.toolsTokens, ext.warning)
                        BreakdownLegendRow("Conversation History", bd.historyTokens, ext.success)

                        HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    onCompactHistory()
                                    onDismiss()
                                },
                                enabled = !state.isRunning && state.messages.isNotEmpty(),
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Compact Chat", fontSize = 11.5.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    onPruneStaleTools()
                                    onDismiss()
                                },
                                enabled = !state.isRunning && state.messages.isNotEmpty(),
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Prune Tools", fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                // Session Cost & Prompt Cache Card (/cost & /usage)
                item {
                    val costSummary = com.localagent.app.core.evals.HarnessDoctor.computeSessionCost(
                        messages = state.messages,
                        config = state.llmConfig
                    )
                    StudioCard {
                        StudioSectionHeader(
                            title = "Session Cost & Prompt Cache (/cost)",
                            trailing = {
                                StudioBadge(
                                    label = if (costSummary.isLocalFree) "$0.00 Free"
                                    else String.format(java.util.Locale.US, "$%.4f", costSummary.estimatedCostUsd),
                                    color = ext.success
                                )
                            }
                        )
                        RuntimeInfoRow("Session Turns", "${costSummary.turnCount}")
                        RuntimeInfoRow("Input / Output", "${costSummary.inputTokens} in / ${costSummary.outputTokens} out")
                        RuntimeInfoRow(
                            "Prompt Cache",
                            "${costSummary.cachedReadTokens} read · ${costSummary.cacheWriteTokens} write (${String.format(java.util.Locale.US, "%.1f", costSummary.cacheHitPercent)}%)"
                        )
                        if (!costSummary.isLocalFree && costSummary.cacheSavingsUsd > 0.0) {
                            RuntimeInfoRow(
                                "Cache Savings",
                                String.format(java.util.Locale.US, "$%.4f saved", costSummary.cacheSavingsUsd)
                            )
                        }
                    }
                }

                // Performance & Speed Telemetry Card
                item {
                    val llmSpans = state.traces.filter { it.name == "agent_llm" }.take(5)
                    StudioCard {
                        StudioSectionHeader(title = "Inference Speed Telemetry")
                        Text(
                            lastPerfSummary.ifBlank { "Run a prompt to capture live tok/s & prefill latency." },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary
                        )
                        llmSpans.forEach { sp ->
                            val tps = sp.attributes["tokens_per_sec"].orEmpty()
                            val pt = sp.attributes["prompt_tokens"].orEmpty()
                            val ct = sp.attributes["completion_tokens"].orEmpty()
                            val provider = sp.attributes["provider"].orEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    provider.ifBlank { "llm" },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = cs.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "${pt}in/${ct}out · ${if (tps.isNotBlank()) "$tps tok/s · " else ""}${sp.endMs - sp.startMs}ms",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                    color = cs.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Per-Key Cloud API Health & Cooldowns
                if (state.providerHealth.isNotEmpty()) {
                    item {
                        StudioCard {
                            StudioSectionHeader(title = "Provider Keys & Cooldowns")
                            state.providerHealth.entries.take(8).forEach { (key, stats) ->
                                val cooling = stats.cooldownRemainingSec()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        key,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = cs.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        if (cooling > 0L) "Cooldown ${cooling}s" else "${stats.totalRequests} req · ${stats.avgLatencyMs}ms",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (cooling > 0L) ext.warning else ext.success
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

@Composable
private fun RuntimeInfoRow(label: String, value: String) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, fontSize = 11.5.sp, color = cs.onSurfaceVariant, modifier = Modifier.weight(0.44f))
        Text(
            value,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            color = cs.onSurface,
            modifier = Modifier.weight(0.56f)
        )
    }
}

@Composable
private fun BreakdownLegendRow(label: String, tokens: Int, dotColor: Color) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(dotColor)
        )
        Text(label, fontSize = 12.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
        Text("~$tokens tok", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, color = cs.onSurfaceVariant)
    }
}
