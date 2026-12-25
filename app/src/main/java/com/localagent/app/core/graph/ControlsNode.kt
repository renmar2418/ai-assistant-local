package com.localagent.app.core.graph

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.ToolSchemaParser
import com.localagent.app.core.model.*
import com.localagent.app.core.tools.TerminalSessionManager
import com.localagent.app.core.tools.ToolDefinition
import com.localagent.app.core.tools.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

sealed class ControlsDecision {
    data object Allow : ControlsDecision()
    data class SkipIdempotent(val key: String) : ControlsDecision()
    data class Deny(val reason: String) : ControlsDecision()
    data class RequireApproval(val approval: PendingApproval) : ControlsDecision()
}

/**
 * Step 6: ControlsNode enforces Chatbox PermissionMode (Sandboxed / Balanced / Unrestricted),
 * per-tool toggles, Idempotency Keys, Lethal Trifecta composition checks, and optional Dual-LLM verification.
 */
class ControlsNode(
    private val toolRegistry: ToolRegistry
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun evaluate(
        state: AgentGraphState,
        toolCall: ToolCallRequest,
        llmClient: LlmClient? = null,
        llmConfig: LlmConfig? = null
    ): ControlsDecision {
        val tool = toolRegistry.get(toolCall.name)
            ?: return ControlsDecision.Deny("Tool '${toolCall.name}' is not registered.")
        val def = tool.definition
        val policy = state.policy

        // 1) Per-tool toggle check (from the chatbox pill strip!)
        if (!policy.toggles.isEnabled(def.category)) {
            return ControlsDecision.Deny("Tool category '${def.category.label}' is toggled OFF in chatbox permissions.")
        }

        // 2) Idempotency key deduplication on checkpoint resume
        val idemKey = toolCall.idempotencyKey.ifBlank {
            ToolSchemaParser.computeIdempotencyKey(toolCall.name, toolCall.argumentsJson)
        }
        if (idemKey in state.completedIdempotencyKeys) {
            return ControlsDecision.SkipIdempotent(idemKey)
        }

        // 3) Explicitly approved by user via HITL resume
        if (toolCall.id in state.approvedToolCallIds) {
            return ControlsDecision.Allow
        }

        // 4) Optional Dual-LLM quarantined verification
        if (policy.dualLlmGuardEnabled && llmClient != null && llmConfig != null && policy.mode != PermissionMode.UNRESTRICTED) {
            val (allowed, reason) = GuardrailsEngine.dualLlmVerify(llmClient, llmConfig, state.userPrompt, toolCall, def)
            if (!allowed) {
                return ControlsDecision.RequireApproval(
                    PendingApproval(
                        approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                        threadId = state.threadId,
                        toolCall = toolCall.copy(idempotencyKey = idemKey),
                        category = def.category,
                        riskLevel = def.riskLevel,
                        reason = "Dual-LLM Guard flagged: $reason",
                        whoMayResume = policy.ownerActorId
                    )
                )
            }
        }

        // 5) Lethal Trifecta (Untrusted + Private + Side-effect sink)
        val trifecta = GuardrailsEngine.checkLethalTrifecta(state, def)
        if (trifecta.flagged && policy.mode != PermissionMode.UNRESTRICTED) {
            return ControlsDecision.RequireApproval(
                PendingApproval(
                    approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                    threadId = state.threadId,
                    toolCall = toolCall.copy(idempotencyKey = idemKey),
                    category = def.category,
                    riskLevel = def.riskLevel,
                    reason = trifecta.reason,
                    lethalTrifectaFlagged = true,
                    whoMayResume = policy.ownerActorId
                )
            )
        }

        // 6) Mode-specific least-privilege gate
        val needsApprovalReason: String? = when (policy.mode) {
            PermissionMode.UNRESTRICTED -> null
            PermissionMode.BALANCED -> evaluateBalanced(def, toolCall.argumentsJson)
            PermissionMode.SANDBOXED -> evaluateSandboxed(def)
        }

        return if (needsApprovalReason != null) {
            ControlsDecision.RequireApproval(
                PendingApproval(
                    approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                    threadId = state.threadId,
                    toolCall = toolCall.copy(idempotencyKey = idemKey),
                    category = def.category,
                    riskLevel = def.riskLevel,
                    reason = needsApprovalReason,
                    lethalTrifectaFlagged = trifecta.flagged,
                    whoMayResume = policy.ownerActorId
                )
            )
        } else {
            ControlsDecision.Allow
        }
    }

    private fun evaluateSandboxed(def: ToolDefinition): String? = when (def.riskLevel) {
        ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ -> null
        ToolRiskLevel.WRITE_LOCAL -> "Sandboxed mode requires approval to write local data via '${def.name}'."
        ToolRiskLevel.EXECUTE_COMMAND -> "Sandboxed mode requires approval to run terminal command via '${def.name}'."
        ToolRiskLevel.NETWORK_WRITE -> "Sandboxed mode requires approval for outbound/interactive web action '${def.name}'."
        ToolRiskLevel.DESTRUCTIVE -> "Sandboxed mode requires approval for destructive operation '${def.name}'."
    }

    private fun evaluateBalanced(def: ToolDefinition, argsJson: String): String? = when (def.riskLevel) {
        ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ, ToolRiskLevel.WRITE_LOCAL -> null
        ToolRiskLevel.EXECUTE_COMMAND -> {
            val cmd = runCatching {
                json.parseToJsonElement(argsJson).jsonObject["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }.getOrDefault("")
            if (TerminalSessionManager.isSafeUtilityCommand(cmd)) null
            else "Balanced mode requires approval for shell command: '$cmd'."
        }
        ToolRiskLevel.NETWORK_WRITE -> "Balanced mode requires approval for interactive web/remote write '${def.name}'."
        ToolRiskLevel.DESTRUCTIVE -> "Balanced mode requires approval for destructive action '${def.name}'."
    }
}
