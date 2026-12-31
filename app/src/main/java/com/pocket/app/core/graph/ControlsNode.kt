package com.pocket.app.core.graph

import com.pocket.app.core.guardrails.GuardrailsEngine
import com.pocket.app.core.guardrails.HookEngine
import com.pocket.app.core.guardrails.PreHookVerdict
import com.pocket.app.core.llm.LlmClient
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.llm.ToolSchemaParser
import com.pocket.app.core.model.*
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.TerminalSessionManager
import com.pocket.app.core.tools.ToolDefinition
import com.pocket.app.core.tools.ToolRegistry
import com.pocket.app.core.tools.UnifiedDiffGenerator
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
 * Step 6 + Harness Upgrade: ControlsNode enforces Chatbox PermissionMode (Sandboxed / Balanced / Unrestricted),
 * per-tool toggles, session-scoped approvals ("Allow for this chat"), Idempotency Keys,
 * Lethal Trifecta composition checks, optional Dual-LLM verification, and pre-approval unified diff previews.
 */
class ControlsNode(
    private val toolRegistry: ToolRegistry,
    private val fileAccessManager: FileAccessManager? = null,
    private val hookEngine: HookEngine? = null,
    private val workspaceTrustedProvider: () -> Boolean = { true }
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

        // 1) Per-tool toggle check
        if (!policy.toggles.isEnabled(def.category)) {
            return ControlsDecision.Deny(
                "${def.category.label} access is turned off in Settings -> Permissions. Enable it to allow '${def.name}'."
            )
        }

        // 1-files) Fail-closed filesystem boundary: shell & workspace-git tools have direct filesystem
        // access, so disabling Files access in Settings -> Permissions also blocks them from bypassing it.
        if (!policy.toggles.filesEnabled && def.name in SHELL_AND_WORKSPACE_TOOLS) {
            return ControlsDecision.Deny(
                "Files access is turned off in Settings -> Permissions, so '${def.name}' is blocked because shell/git commands can access workspace files. Enable Files access to allow '${def.name}'."
            )
        }

        // 1a) Active skill tool allowlist enforcement (fail-closed backend defense-in-depth).
        // Only strictly read-only meta-navigation tools (update_plan, ask_user, use_skill) are exempt;
        // mutating harness tools (memory_save, memory_forget) and delegate_subagent MUST obey the allowlist.
        val allowlistActive = policy.toolAllowlistEnforced || policy.allowedToolNames.isNotEmpty()
        if (allowlistActive &&
            def.name !in READ_ONLY_META_TOOLS &&
            def.name !in policy.allowedToolNames
        ) {
            val scopeDesc = if (policy.allowedToolNames.isEmpty()) "none (conflicting skill restrictions)"
            else policy.allowedToolNames.sorted().joinToString(", ")
            return ControlsDecision.Deny(
                "Active skill restricts tool access to [$scopeDesc]; '${def.name}' is outside scope."
            )
        }

        // 1b) Deterministic Lifecycle Hooks (`.harness/hooks.json` PreToolUse — skipped in Restricted Mode)
        val workspaceTrusted = workspaceTrustedProvider()
        if (!workspaceTrusted && def.category == ToolCategory.MCP && !def.name.startsWith("mcp_local_")) {
            return ControlsDecision.Deny(
                "Workspace is in Restricted Mode (untrusted external folder). Trust the workspace to run external repository MCP tool '${def.name}'."
            )
        }
        if (workspaceTrusted && toolCall.id !in state.approvedToolCallIds) {
            when (val verdict = hookEngine?.evaluatePreToolUse(toolCall)) {
                is PreHookVerdict.Deny -> return ControlsDecision.Deny("Hook '${verdict.ruleId}': ${verdict.reason}")
                is PreHookVerdict.RequireApproval -> {
                    val hookDiff = computePreApprovalDiff(toolCall, state.policy)
                    return ControlsDecision.RequireApproval(
                        PendingApproval(
                            approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                            threadId = state.threadId,
                            toolCall = toolCall.copy(
                                idempotencyKey = toolCall.idempotencyKey.ifBlank {
                                    ToolSchemaParser.computeIdempotencyKey(toolCall.name, toolCall.argumentsJson)
                                }
                            ),
                            category = def.category,
                            riskLevel = def.riskLevel,
                            reason = "Hook '${verdict.ruleId}': ${verdict.reason}",
                            whoMayResume = policy.ownerActorId,
                            diffPreview = hookDiff
                        )
                    )
                }
                else -> Unit
            }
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

        val diffPreview = computePreApprovalDiff(toolCall, state.policy)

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
                        whoMayResume = policy.ownerActorId,
                        diffPreview = diffPreview
                    )
                )
            }
        }

        // 5) Lethal Trifecta (Untrusted + Private + Side-effect/Network sink) — gates unless Unrestricted or session-allowed
        val trifecta = GuardrailsEngine.checkLethalTrifecta(state, def)
        if (trifecta.flagged && policy.mode != PermissionMode.UNRESTRICTED) {
            GuardrailsEngine.recordSecurityEvent(
                category = "LETHAL_TRIFECTA",
                toolName = toolCall.name,
                summary = trifecta.reason
            )
            return ControlsDecision.RequireApproval(
                PendingApproval(
                    approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                    threadId = state.threadId,
                    toolCall = toolCall.copy(idempotencyKey = idemKey),
                    category = def.category,
                    riskLevel = def.riskLevel,
                    reason = trifecta.reason,
                    lethalTrifectaFlagged = true,
                    whoMayResume = policy.ownerActorId,
                    diffPreview = diffPreview
                )
            )
        }

        // 5b) Plan Mode & Read-Only Skill Gate: allow read-only exploration & planning, gate mutations
        val isMutating = def.riskLevel in setOf(
            ToolRiskLevel.WRITE_LOCAL,
            ToolRiskLevel.EXECUTE_COMMAND,
            ToolRiskLevel.NETWORK_WRITE,
            ToolRiskLevel.DESTRUCTIVE
        )
        if ((policy.planGateActive || policy.readOnlySkillActive) && isMutating) {
            val gateReason = if (policy.readOnlySkillActive && !policy.planGateActive) {
                "Active read-only skill requires explicit approval before running mutating tool '${def.name}'."
            } else {
                "Plan Mode (/plan) active — review the plan and tap 'Proceed with Plan' or approve this edit."
            }
            return ControlsDecision.RequireApproval(
                PendingApproval(
                    approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                    threadId = state.threadId,
                    toolCall = toolCall.copy(idempotencyKey = idemKey),
                    category = def.category,
                    riskLevel = def.riskLevel,
                    reason = gateReason,
                    lethalTrifectaFlagged = trifecta.flagged,
                    whoMayResume = policy.ownerActorId,
                    diffPreview = diffPreview
                )
            )
        }

        // 5c) Protected Harness Files Gate: in BALANCED & SANDBOXED modes, always require explicit HITL approval
        // before modifying hooks, AGENTS.md, skills, or custom agent configs (never bypassed by sessionAllowedTools).
        if (policy.mode != PermissionMode.UNRESTRICTED &&
            def.riskLevel in setOf(ToolRiskLevel.WRITE_LOCAL, ToolRiskLevel.DESTRUCTIVE)
        ) {
            val protectedTarget = detectProtectedHarnessTarget(toolCall, policy)
            if (protectedTarget != null) {
                val reason = "Protected harness file '$protectedTarget' requires explicit approval before modifying via '${def.name}'."
                GuardrailsEngine.recordSecurityEvent(
                    category = "PROTECTED_HARNESS_FILE",
                    toolName = toolCall.name,
                    summary = reason
                )
                return ControlsDecision.RequireApproval(
                    PendingApproval(
                        approvalId = "apr-${UUID.randomUUID().toString().take(8)}",
                        threadId = state.threadId,
                        toolCall = toolCall.copy(idempotencyKey = idemKey),
                        category = def.category,
                        riskLevel = def.riskLevel,
                        reason = reason,
                        lethalTrifectaFlagged = trifecta.flagged,
                        whoMayResume = policy.ownerActorId,
                        diffPreview = diffPreview
                    )
                )
            }
        }

        // 6) Session-level allow ("Allow <tool> for this chat") — applies to non-destructive tools
        if (toolCall.name in state.sessionAllowedTools && def.riskLevel != ToolRiskLevel.DESTRUCTIVE) {
            return ControlsDecision.Allow
        }

        // 6b) Antigravity v2.43.0 Read-Only MCP Auto-Approval: auto-approve MCP tools explicitly annotated
        // `readOnlyHint=true` & `destructiveHint!=true` in Balanced/Auto mode (never bypasses Lethal Trifecta).
        if (def.category == ToolCategory.MCP &&
            def.readOnlyVerified &&
            def.riskLevel != ToolRiskLevel.DESTRUCTIVE &&
            policy.mode != PermissionMode.SANDBOXED
        ) {
            return ControlsDecision.Allow
        }

        // 7) Mode-specific least-privilege gate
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
                    whoMayResume = policy.ownerActorId,
                    diffPreview = diffPreview
                )
            )
        } else {
            ControlsDecision.Allow
        }
    }

    private fun computePreApprovalDiff(toolCall: ToolCallRequest, policy: PermissionPolicy): String? {
        val fm = fileAccessManager ?: return null
        if (toolCall.name != "file_edit" && toolCall.name != "file_write") return null
        val obj = runCatching { json.parseToJsonElement(toolCall.argumentsJson).jsonObject }.getOrNull() ?: return null
        val path = obj["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val file = fm.resolveLocalFile(path, policy.allFilesAccessEnabled).getOrNull() ?: return null
        val existing = if (file.exists() && file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""
        return when (toolCall.name) {
            "file_write" -> {
                val next = obj["content"]?.jsonPrimitive?.contentOrNull ?: ""
                UnifiedDiffGenerator.diff(path, existing, next)
            }
            "file_edit" -> {
                val target = obj["target"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val replacement = obj["replacement"]?.jsonPrimitive?.contentOrNull ?: ""
                if (target.isNotEmpty() && existing.contains(target)) {
                    val replaceAll = obj["replaceAll"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true
                    val next = if (replaceAll) existing.replace(target, replacement) else existing.replaceFirst(target, replacement)
                    UnifiedDiffGenerator.diff(path, existing, next)
                } else null
            }
            else -> null
        }
    }

    private fun evaluateSandboxed(def: ToolDefinition): String? = when (def.riskLevel) {
        ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ -> null
        ToolRiskLevel.WRITE_LOCAL -> "Request Review mode asks before modifying local files or data using '${def.name}'."
        ToolRiskLevel.EXECUTE_COMMAND -> "Request Review mode asks before running commands with '${def.name}'."
        ToolRiskLevel.NETWORK_WRITE -> "Request Review mode asks before sending data or interacting with external sites via '${def.name}'."
        ToolRiskLevel.DESTRUCTIVE -> "Request Review mode asks before performing a destructive action with '${def.name}'."
    }

    private fun detectProtectedHarnessTarget(toolCall: ToolCallRequest, policy: PermissionPolicy): String? {
        val obj = runCatching { json.parseToJsonElement(toolCall.argumentsJson).jsonObject }.getOrNull()
            ?: return null

        val rawCandidates = mutableListOf<String>()
        if (toolCall.name == "memory_save") {
            val target = obj["target"]?.jsonPrimitive?.contentOrNull?.trim()
            if (target.equals("agents", ignoreCase = true)) {
                rawCandidates.add("AGENTS.md")
            }
        }
        listOf("path", "filePath", "file", "targetPath").forEach { key ->
            obj[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { rawCandidates.add(it) }
        }
        if (rawCandidates.isEmpty()) return null

        for (raw in rawCandidates) {
            val normalizedRaw = normalizePath(raw)
            if (isProtectedHarnessPath(normalizedRaw)) {
                return normalizedRaw
            }
            val resolvedRel = fileAccessManager
                ?.resolveLocalFile(raw, policy.allFilesAccessEnabled)
                ?.getOrNull()
                ?.let { normalizePath(fileAccessManager.relativizeIfWorkspace(it)) }
            if (resolvedRel != null && isProtectedHarnessPath(resolvedRel)) {
                return resolvedRel
            }
        }
        return null
    }

    private fun evaluateBalanced(def: ToolDefinition, argsJson: String): String? = when (def.riskLevel) {
        ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ, ToolRiskLevel.WRITE_LOCAL -> null
        ToolRiskLevel.EXECUTE_COMMAND -> {
            if (def.name == "code_exec") {
                null // Strictly sandboxed pure-compute JS runtime
            } else {
                val cmd = runCatching {
                    json.parseToJsonElement(argsJson).jsonObject["command"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }.getOrDefault("")
                if (TerminalSessionManager.isSafeUtilityCommand(cmd)) null
                else "Balanced mode asks before running shell command '$cmd' because it may modify system or workspace state."
            }
        }
        ToolRiskLevel.NETWORK_WRITE -> "Balanced mode asks before sending external requests or interacting with websites via '${def.name}'."
        ToolRiskLevel.DESTRUCTIVE -> "Balanced mode asks before performing a destructive action with '${def.name}'."
    }

    companion object {
        val READ_ONLY_META_TOOLS: Set<String> = setOf("update_plan", "ask_user", "use_skill")
        val SHELL_AND_WORKSPACE_TOOLS: Set<String> = setOf(
            "terminal_exec",
            "termux_exec",
            "terminal_cwd",
            "git_status",
            "git_diff",
            "git_log"
        )

        internal fun normalizePath(raw: String): String {
            val unified = raw.trim().replace('\\', '/')
            val segments = ArrayDeque<String>()
            for (part in unified.split('/')) {
                when (part) {
                    "", "." -> continue
                    ".." -> if (segments.isNotEmpty()) segments.removeLast()
                    else -> segments.addLast(part)
                }
            }
            return segments.joinToString("/")
        }

        fun isProtectedHarnessPath(path: String): Boolean {
            val p = normalizePath(path).lowercase()
            if (p.isEmpty()) return false
            if (p == ".harness/hooks.json" || p.endsWith("/.harness/hooks.json")) return true
            if (p == ".pocket/config/hooks.json" || p.endsWith("/.pocket/config/hooks.json")) return true
            if (p == ".pocket/config/mcp_config.json" || p.endsWith("/.pocket/config/mcp_config.json")) return true
            if (p == ".pocket/config/workspace_trust.json" || p.endsWith("/.pocket/config/workspace_trust.json")) return true
            if (p == ".pocket/config/skills" || p.startsWith(".pocket/config/skills/") || p.contains("/.pocket/config/skills/")) return true
            if (p == ".pocket/config/plugins" || p.startsWith(".pocket/config/plugins/") || p.contains("/.pocket/config/plugins/")) return true
            if (p == ".pocket/config/agents" || p.startsWith(".pocket/config/agents/") || p.contains("/.pocket/config/agents/")) return true
            if (p == "agents.md" || p.endsWith("/agents.md")) return true
            if (p == ".harness/skills" || p.startsWith(".harness/skills/") || p.contains("/.harness/skills/")) return true
            if (p == ".harness/agents" || p.startsWith(".harness/agents/") || p.contains("/.harness/agents/")) return true
            if (p == ".claude" || p.startsWith(".claude/") || p.contains("/.claude/")) return true
            if (p == ".agents" || p.startsWith(".agents/") || p.contains("/.agents/")) return true
            return false
        }
    }
}
