package com.localagent.app.core.graph

import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.model.*
import java.io.File

enum class VerifyRoute {
    CONTINUE_AGENT,
    REFLECT_AND_REPLAN,
    FINISH_FAILED
}

data class VerifyDecision(
    val route: VerifyRoute,
    val reason: String,
    val diagnosticHint: String? = null,
    val updatedPlan: ExecutionPlan? = null
)

data class CompletionVerifyDecision(
    val passed: Boolean,
    val issues: List<String> = emptyList(),
    val diagnosticHint: String? = null
)

/**
 * Step 6 & 7 + Harness v1.4.3: VerifyNode checks tool outputs, detects repeated failure/loop signatures,
 * generates actionable tool-specific recovery diagnostics, preserves agent-managed ExecutionPlan state,
 * and enforces a Pre-Completion Verification Gate before accepting `GraphRunStatus.COMPLETED`.
 */
object VerifyNode {
    private const val MAX_CONSECUTIVE_FAILURES = 3

    fun verify(state: AgentGraphState): VerifyDecision {
        val results = state.lastToolResults
        val anyFailed = results.any { !it.success }

        // Detect stuck tool loops (same exact call signature 3+ times)
        val repeatedLoop = state.toolCallSignatures.groupingBy { it }.eachCount().values.any { it >= 3 }
        if (repeatedLoop) {
            return VerifyDecision(
                route = VerifyRoute.REFLECT_AND_REPLAN,
                reason = "Detected repeating tool call loop; triggering reflection & replanning.",
                diagnosticHint = "You repeated the exact same tool call 3 times. Do NOT repeat the same call again — either switch to `web_search`, inspect the state with another tool, or call `ask_user`."
            )
        }

        // Empty-result search loop breaker (prevents burning steps retrying empty searches)
        val recentTools = state.messages.filter { it.role == ChatRole.TOOL }.takeLast(2)
        if (recentTools.size == 2 &&
            recentTools[0].toolName == recentTools[1].toolName &&
            recentTools.all { isEmptySearchOutput(it.content) }
        ) {
            val stuckTool = recentTools.last().toolName.orEmpty()
            val pivot = if (stuckTool.startsWith("github_")) {
                "Stop repeating `$stuckTool` — it returned no repositories twice. If the user is asking about a product, hardware, topic, or non-GitHub subject, immediately call `web_search` instead, or call `ask_user` to clarify."
            } else {
                "Stop repeating `$stuckTool` — it returned empty results twice. Try a different tool (`web_search` / `file_glob`) or call `ask_user` to clarify."
            }
            return VerifyDecision(
                route = VerifyRoute.REFLECT_AND_REPLAN,
                reason = "Consecutive empty results from '$stuckTool'; pivoting strategy.",
                diagnosticHint = pivot
            )
        }

        if (state.consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            return VerifyDecision(
                route = VerifyRoute.FINISH_FAILED,
                reason = "Reached $MAX_CONSECUTIVE_FAILURES consecutive tool failures."
            )
        }

        // Only auto-advance step status for upfront auto-generated PLAN-node plans.
        // Agent-managed plans created via `update_plan` keep explicit step statuses instead of
        // prematurely marking steps COMPLETED on every read/inspect tool call!
        val updatedPlan = state.plan?.let { plan ->
            if (plan.steps.isEmpty() || !plan.autoAdvance) {
                plan
            } else {
                val idx = state.currentStepIndex.coerceIn(0, plan.steps.lastIndex)
                val newSteps = plan.steps.mapIndexed { i, step ->
                    if (i == idx) {
                        step.copy(
                            status = if (anyFailed) PlanStepStatus.FAILED else PlanStepStatus.COMPLETED,
                            resultSummary = results.joinToString("; ") {
                                if (it.success) it.output.take(80) else "ERR: ${it.errorMessage?.take(60)}"
                            }
                        )
                    } else step
                }
                plan.copy(steps = newSteps)
            }
        }

        return if (anyFailed) {
            val failed = results.firstOrNull { !it.success }
            val errMsg = failed?.errorMessage ?: "Tool call failed"
            val hint = buildDiagnosticHint(failed?.toolName.orEmpty(), errMsg)
            VerifyDecision(
                route = VerifyRoute.REFLECT_AND_REPLAN,
                reason = errMsg,
                diagnosticHint = hint,
                updatedPlan = updatedPlan
            )
        } else {
            VerifyDecision(
                route = VerifyRoute.CONTINUE_AGENT,
                reason = "Tool execution verified successfully.",
                updatedPlan = updatedPlan
            )
        }
    }

    /**
     * Component 11: Pre-Completion Verification Gate.
     * Runs right before the agent finishes a turn to verify:
     * 1) All `.json` / `.xml` files modified in the current turn pass deterministic syntax validation
     *    (and any configured `.harness/hooks.json` `onStop` rules pass).
     * 2) Agent-managed plans (outside `/plan` approval gate) don't silently leave steps unfinished.
     */
    fun verifyBeforeCompletion(
        state: AgentGraphState,
        workspaceDir: File?,
        hookEngine: HookEngine?
    ): CompletionVerifyDecision {
        if (!state.policy.preCompletionVerifyEnabled ||
            state.policy.planGateActive ||
            state.budgetWindDownTriggered ||
            state.completionVerifyRetries >= 1
        ) {
            return CompletionVerifyDecision(passed = true)
        }

        val issues = mutableListOf<String>()
        val currentTurnUserId = state.messages.lastOrNull { it.role == ChatRole.USER }?.id.orEmpty()
        val turnEditedPaths = state.fileSnapshots
            .filter { it.turnUserMessageId == currentTurnUserId }
            .map { it.path }
            .distinct()

        // 1) HookEngine OnStop checks (or built-in syntax verification when workspaceDir is present)
        if (hookEngine != null) {
            hookEngine.evaluateOnStop(turnEditedPaths, state.plan).forEach { issue ->
                issues.add("[Hook ${issue.ruleId}] ${issue.message}")
            }
        } else if (workspaceDir != null && turnEditedPaths.isNotEmpty()) {
            for (rel in turnEditedPaths) {
                val f = File(workspaceDir, rel)
                val err = HookEngine.validateFileSyntax(f)
                if (err != null) issues.add("$rel: $err")
            }
        }

        // 2) Check unfinished agent-managed plan steps (created via `update_plan` during execution)
        val plan = state.plan
        if (plan != null && !plan.autoAdvance && !plan.awaitingApproval && state.stepCount > 0) {
            val remaining = plan.steps.filter {
                it.status == PlanStepStatus.PENDING || it.status == PlanStepStatus.IN_PROGRESS
            }
            if (remaining.isNotEmpty() && issues.none { it.contains("Plan still has") }) {
                val names = remaining.take(4).joinToString(", ") { "${it.id} (${it.title})" }
                issues.add("Active plan still has ${remaining.size} unfinished step(s): $names")
            }
        }

        if (issues.isEmpty()) return CompletionVerifyDecision(passed = true)

        val hint = buildString {
            appendLine("[Pre-Completion Verification Gate] Before finalizing your answer, resolve these verification issue(s):")
            issues.forEachIndexed { idx, item -> appendLine("${idx + 1}. $item") }
            append("Fix any syntax errors with `file_edit`/`file_write`, or finish/update remaining plan steps via `update_plan` (marking completed/skipped steps), then provide your concise final response.")
        }
        return CompletionVerifyDecision(passed = false, issues = issues, diagnosticHint = hint)
    }

    fun buildDiagnosticHint(toolName: String, errorMessage: String): String {
        val lower = errorMessage.lowercase()
        return when {
            toolName == "file_edit" && lower.contains("not found") ->
                "Target text did not match the file verbatim. Call `file_read(path, startLine, endLine)` first to inspect exact whitespace and line contents before retrying `file_edit`."
            toolName == "file_edit" && lower.contains("multiple") ->
                "Target matched multiple occurrences. Include 2-3 surrounding lines in `target` to make it unique, or pass `replaceAll: true` if intentional."
            (toolName == "file_read" || toolName == "file_edit" || toolName == "file_delete") && (lower.contains("not found") || lower.contains("no such")) ->
                "File path was not found. Call `file_list` or `file_glob` to verify the exact path before retrying."
            toolName == "code_exec" ->
                "Check the JavaScript syntax/logic error and remember the sandbox blocks Java/Node/OS imports (use ES6 + console.log + readWorkspaceFile)."
            toolName.startsWith("terminal") && lower.contains("timed out") ->
                "Command timed out. Use non-interactive flags, limit output size, or run a narrower command."
            lower.contains("missing required") || lower.contains("missing '") ->
                "A required argument was omitted. Check the tool signature and supply all required fields in valid JSON."
            lower.contains("blocked") || lower.contains("toggled off") ->
                "Permission/guardrail blocked this action. Inform the user clearly or use an allowed read-only alternative."
            else ->
                "Tool `$toolName` failed with: $errorMessage. Diagnose the error and choose a corrected call or explain the blocker concisely."
        }
    }

    fun isEmptySearchOutput(output: String): Boolean {
        val lower = output.lowercase()
        return lower.contains("no repositories found") ||
            lower.contains("no matches for") ||
            lower.contains("no files matched") ||
            lower.contains("no web results") ||
            lower.contains("0 results")
    }
}
