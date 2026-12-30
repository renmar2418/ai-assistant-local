package com.localagent.app.core.graph

import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.ThinkingEffort
import com.localagent.app.core.model.AgentGraphState
import com.localagent.app.core.model.ExecutionStyle
import com.localagent.app.core.model.ModelProviderType

enum class TurnComplexityTier {
    ROUTINE_DISCOVERY,
    STANDARD_EXECUTION,
    HIGH_STAKES_ESCALATION
}

data class RoutedTurnConfig(
    val config: LlmConfig,
    val tier: TurnComplexityTier,
    val reason: String,
    val cascadedToPlanner: Boolean = false
)

/**
 * Per-Turn Effort & Cascade Router (v1.4.16 — inspired by GitHub Copilot Fusion's
 * Single / Cascade turn-by-turn routing):
 * - Dials reasoning effort down (`LOW`) on mechanical read-only discovery steps to save tokens & latency.
 * - Escalates reasoning effort (`HIGH`) and optionally cascades to the configured Planner model on
 *   high-stakes turns (`REFLECT` failure recovery, Critic bounces, verification retries, or multi-file edits).
 * - Preserves `LOCAL_GGUF` loaded model weights (never swaps GGUF mid-turn to keep KV prefix warm).
 */
object TurnComplexityRouter {

    private val readOnlyDiscoveryTools = setOf(
        "file_list", "file_read", "file_search", "file_glob",
        "web_search", "web_fetch", "rag_search", "memory_search",
        "tool_search", "github_repo_info", "github_read_file",
        "github_list_issues", "github_list_prs", "git_status", "git_diff", "git_log"
    )

    private val highStakesKeywords = listOf(
        "refactor", "architect", "migrate", "security", "audit",
        "debug", "fix bug", "root cause", "race condition", "concurrency",
        "optimize", "multi-file", "rewrite"
    )

    fun route(
        state: AgentGraphState,
        baseConfig: LlmConfig,
        wasReflectionOrBounce: Boolean,
        orchestratorEnabled: Boolean = false,
        plannerConfigProvider: (() -> LlmConfig?)? = null
    ): RoutedTurnConfig {
        if (!state.policy.adaptiveEffortRoutingEnabled ||
            state.budgetWindDownTriggered ||
            baseConfig.providerType == ModelProviderType.MOCK
        ) {
            return RoutedTurnConfig(
                config = baseConfig,
                tier = TurnComplexityTier.STANDARD_EXECUTION,
                reason = "Adaptive effort routing disabled or mock/wind-down turn"
            )
        }

        val lastResults = state.lastToolResults
        val isLocalGguf = baseConfig.providerType == ModelProviderType.LOCAL_GGUF
        val userCeiling = baseConfig.thinkingEffort

        // 1) High-Stakes Escalation: recovery after failure, reflection, verification bounce, critic bounce, or deep plan/refactor
        val isHighStakes = wasReflectionOrBounce ||
            state.consecutiveFailures > 0 ||
            state.completionVerifyRetries > 0 ||
            state.criticReviewRounds > 0 ||
            state.policy.executionStyle == ExecutionStyle.PLANNING ||
            (state.stepCount == 0 && highStakesKeywords.any { state.userPrompt.lowercase().contains(it) })

        if (isHighStakes) {
            val escalatedEffort = when (userCeiling) {
                ThinkingEffort.EXTRA -> ThinkingEffort.EXTRA
                ThinkingEffort.HIGH -> ThinkingEffort.HIGH
                ThinkingEffort.AUTO, ThinkingEffort.MEDIUM, ThinkingEffort.LOW -> ThinkingEffort.HIGH
            }
            val plannerCandidate = if (orchestratorEnabled && !isLocalGguf &&
                (wasReflectionOrBounce || state.consecutiveFailures > 0 || state.criticReviewRounds > 0 || state.completionVerifyRetries > 0)
            ) {
                plannerConfigProvider?.invoke()?.takeIf {
                    it.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                        (it.modelName != baseConfig.modelName || it.baseUrl != baseConfig.baseUrl)
                }
            } else null

            val targetCfg = (plannerCandidate ?: baseConfig).copy(thinkingEffort = escalatedEffort)
            val reason = when {
                state.criticReviewRounds > 0 -> "Escalated after Critic review bounce"
                state.completionVerifyRetries > 0 -> "Escalated after pre-completion verification bounce"
                wasReflectionOrBounce || state.consecutiveFailures > 0 -> "Escalated for REFLECT / failure recovery"
                else -> "Escalated for high-stakes planning/refactoring turn"
            }
            return RoutedTurnConfig(
                config = targetCfg,
                tier = TurnComplexityTier.HIGH_STAKES_ESCALATION,
                reason = reason,
                cascadedToPlanner = plannerCandidate != null
            )
        }

        // 2) Routine Discovery: previous step executed ONLY read-only discovery tools with 100% success
        val isRoutineDiscovery = state.stepCount >= 1 &&
            lastResults.isNotEmpty() &&
            lastResults.all { it.success && it.toolName in readOnlyDiscoveryTools }

        if (isRoutineDiscovery) {
            val dialedEffort = when (userCeiling) {
                ThinkingEffort.AUTO, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH, ThinkingEffort.EXTRA -> ThinkingEffort.LOW
                ThinkingEffort.LOW -> ThinkingEffort.LOW
            }
            return RoutedTurnConfig(
                config = baseConfig.copy(thinkingEffort = dialedEffort),
                tier = TurnComplexityTier.ROUTINE_DISCOVERY,
                reason = "Routine read-only discovery turn -> dialed effort to Low"
            )
        }

        return RoutedTurnConfig(
            config = baseConfig,
            tier = TurnComplexityTier.STANDARD_EXECUTION,
            reason = "Standard execution turn"
        )
    }
}
