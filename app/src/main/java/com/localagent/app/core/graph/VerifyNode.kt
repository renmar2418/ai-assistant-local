package com.localagent.app.core.graph

import com.localagent.app.core.model.*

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

/**
 * Step 6 & 7 + Harness Upgrade: VerifyNode checks tool outputs, detects repeated failure/loop signatures,
 * generates actionable tool-specific recovery diagnostics, and updates ExecutionPlan step status.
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
                diagnosticHint = "You repeated the exact same tool call 3 times. Do NOT repeat the same call again — either inspect the state with a read/list tool, try a different approach, or explain the blocker to the user."
            )
        }

        if (state.consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            return VerifyDecision(
                route = VerifyRoute.FINISH_FAILED,
                reason = "Reached $MAX_CONSECUTIVE_FAILURES consecutive tool failures."
            )
        }

        val updatedPlan = state.plan?.let { plan ->
            if (plan.steps.isEmpty()) plan
            else {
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

    fun buildDiagnosticHint(toolName: String, errorMessage: String): String {
        val lower = errorMessage.lowercase()
        return when {
            toolName == "file_edit" && lower.contains("not found") ->
                "Target text did not match the file verbatim. Call `file_read(path, startLine, endLine)` first to inspect exact whitespace and line contents before retrying `file_edit`."
            toolName == "file_edit" && lower.contains("multiple") ->
                "Target matched multiple occurrences. Include 2-3 surrounding lines in `target` to make it unique, or pass `replaceAll: true` if intentional."
            (toolName == "file_read" || toolName == "file_edit" || toolName == "file_delete") && (lower.contains("not found") || lower.contains("no such")) ->
                "File path was not found. Call `file_list` or `file_glob` to verify the exact path before retrying."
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
}
