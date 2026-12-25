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
    val updatedPlan: ExecutionPlan? = null
)

/**
 * Step 6 & 7: VerifyNode checks tool outputs, detects repeated failure/loop signatures,
 * updates ExecutionPlan step status, and decides whether to continue, reflect/replan, or halt.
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
                reason = "Detected repeating tool call loop; triggering reflection & replanning."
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
            VerifyDecision(
                route = VerifyRoute.REFLECT_AND_REPLAN,
                reason = results.firstOrNull { !it.success }?.errorMessage ?: "Tool call failed",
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
}
