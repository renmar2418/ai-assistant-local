package com.localagent.app.core.graph

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.guardrails.HookValidationIssue
import com.localagent.app.core.llm.TokenBudgetManager
import com.localagent.app.core.llm.ToolOutputDistiller
import com.localagent.app.core.llm.ToolSchemaParser
import com.localagent.app.core.model.*
import com.localagent.app.core.tools.LoadedSkillScope
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.util.UUID

data class ExecutedToolOutcome(
    val call: ToolCallRequest,
    val idempotencyKey: String,
    val rawUnframedOutput: String,
    val diagnosticHint: String?,
    val updatedPlan: ExecutionPlan?,
    val askedQuestion: PendingUserQuestion?,
    val loadedSkill: LoadedSkillScope? = null,
    val updatedFocus: String? = null,
    val unlockedTools: Set<String> = emptySet(),
    val result: ToolCallResult,
    val injectionWarning: String?,
    val postValidationIssues: List<HookValidationIssue>,
    val toolMessage: ChatMessage
)

/**
 * Extracted from AgentGraphEngine (Wave 2 v1.4.7 monolith decomposition):
 * Unified tool execution, Head/Tail output spilling, untrusted-data framing,
 * indirect prompt-injection scanning, post-tool hooks, and message formatting
 * shared cleanly across BOTH parallel read-only batches and single tool calls.
 */
class ToolExecutionBatcher(
    private val toolRegistry: ToolRegistry,
    private val hookEngine: HookEngine? = null
) {
    suspend fun executeSingle(
        call: ToolCallRequest,
        state: AgentGraphState,
        maxToolChars: Int,
        scratchDir: File?,
        runPostValidation: Boolean = true
    ): ExecutedToolOutcome {
        val tStart = System.currentTimeMillis()
        val tool = toolRegistry.get(call.name)
        val idemKey = call.idempotencyKey.ifBlank { ToolSchemaParser.computeIdempotencyKey(call.name, call.argumentsJson) }

        var rawUnframed = ""
        var inlinePlan: ExecutionPlan? = null
        var askedQuestion: PendingUserQuestion? = null
        var loadedSkill: LoadedSkillScope? = null
        var updatedFocus: String? = null
        var unlockedTools: Set<String> = emptySet()
        var diagnosticHint: String? = null

        val result = if (tool == null) {
            ToolCallResult(call.id, call.name, false, "", "Tool not found: ${call.name}", idempotencyKey = idemKey)
        } else {
            val res = runCatching {
                tool.execute(call.argumentsJson, ToolExecutionContext(state.threadId, state.policy))
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                com.localagent.app.core.tools.ToolResult(false, "", err.message ?: "Tool exception")
            }
            inlinePlan = res.updatedPlan
            askedQuestion = res.askedQuestion
            loadedSkill = res.loadedSkill
            updatedFocus = res.updatedFocus
            unlockedTools = res.unlockedTools
            diagnosticHint = res.diagnosticHint
            val redactedOut = hookEngine?.redactToolOutput(call.name, res.output) ?: res.output
            rawUnframed = redactedOut

            val truncatedOut = if (res.success) {
                ToolOutputDistiller.distillWithSpill(
                    toolName = call.name,
                    output = redactedOut,
                    toolCallId = call.id,
                    maxChars = maxToolChars,
                    scratchDir = scratchDir
                )
            } else redactedOut

            val formattedOut = if (res.success && res.untrustedContent) {
                GuardrailsEngine.frameUntrustedContent(call.name, truncatedOut)
            } else truncatedOut

            ToolCallResult(
                toolCallId = call.id,
                toolName = call.name,
                success = res.success,
                output = formattedOut,
                errorMessage = res.errorMessage,
                untrustedContent = res.untrustedContent,
                containsPrivateData = res.containsPrivateData,
                latencyMs = System.currentTimeMillis() - tStart,
                idempotencyKey = idemKey,
                diffPreview = res.diffPreview
            )
        }

        // Scan RAW UNFRAMED output before framing tags so we never false-positive on our own tags
        var injectionWarning: String? = null
        if (result.untrustedContent && result.success && rawUnframed.isNotBlank()) {
            val inj = GuardrailsEngine.detectPromptInjection(rawUnframed)
            if (inj.detected) {
                injectionWarning = "Indirect prompt injection detected inside '${call.name}' output (${inj.matchedPatterns.joinToString()})"
                GuardrailsEngine.recordSecurityEvent("INDIRECT_INJECTION", call.name, injectionWarning)
            }
        }

        hookEngine?.recordPostToolUse(
            call,
            result.success,
            if (result.success) result.output else result.errorMessage.orEmpty()
        )
        val postValidationIssues = if (runPostValidation && result.success) {
            hookEngine?.evaluatePostToolValidation(call).orEmpty()
        } else emptyList()

        val body = if (result.success) {
            if (postValidationIssues.isEmpty()) result.output
            else buildString {
                appendLine(result.output)
                appendLine("[PostTool Hook Validation Warning]:")
                postValidationIssues.forEach { appendLine("- [${it.ruleId}] ${it.message}") }
                append("Please fix the syntax issue above before finishing.")
            }
        } else {
            val hint = diagnosticHint ?: VerifyNode.buildDiagnosticHint(call.name, result.errorMessage.orEmpty())
            "ERROR: ${result.errorMessage}\n[Recovery Hint]: $hint"
        }

        val toolMsg = ChatMessage(
            id = "msg-${UUID.randomUUID().toString().take(8)}",
            role = ChatRole.TOOL,
            content = body,
            toolCallId = call.id,
            toolName = call.name,
            untrusted = result.untrustedContent,
            durationMs = result.latencyMs,
            toolSuccess = result.success,
            diffPreview = result.diffPreview,
            planSnapshot = inlinePlan
        )

        return ExecutedToolOutcome(
            call = call,
            idempotencyKey = idemKey,
            rawUnframedOutput = rawUnframed,
            diagnosticHint = diagnosticHint,
            updatedPlan = inlinePlan,
            askedQuestion = askedQuestion,
            loadedSkill = loadedSkill,
            updatedFocus = updatedFocus,
            unlockedTools = unlockedTools,
            result = result,
            injectionWarning = injectionWarning,
            postValidationIssues = postValidationIssues,
            toolMessage = toolMsg
        )
    }

    suspend fun executeParallelBatch(
        batch: List<ToolCallRequest>,
        state: AgentGraphState,
        maxToolChars: Int,
        scratchDir: File?
    ): List<ExecutedToolOutcome> = coroutineScope {
        batch.map { call ->
            async {
                executeSingle(
                    call = call,
                    state = state,
                    maxToolChars = maxToolChars,
                    scratchDir = scratchDir,
                    runPostValidation = false
                )
            }
        }.awaitAll()
    }
}
