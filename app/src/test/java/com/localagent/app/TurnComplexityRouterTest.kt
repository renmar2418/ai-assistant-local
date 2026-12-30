package com.localagent.app

import com.localagent.app.core.graph.TurnComplexityRouter
import com.localagent.app.core.graph.TurnComplexityTier
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.ThinkingEffort
import com.localagent.app.core.model.*
import org.junit.Assert.*
import org.junit.Test

class TurnComplexityRouterTest {

    private val cloudExecutor = LlmConfig(
        providerType = ModelProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.example.com/v1",
        modelName = "gemini-2.5-flash",
        thinkingEffort = ThinkingEffort.HIGH
    )

    private val cloudPlanner = LlmConfig(
        providerType = ModelProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.example.com/v1",
        modelName = "claude-opus-4-6",
        thinkingEffort = ThinkingEffort.HIGH
    )

    @Test
    fun routineReadOnlyTurnDialsEffortDownToLow() {
        val state = AgentGraphState(
            threadId = "t-routine",
            traceId = "tr-1",
            userPrompt = "Inspect readme.md",
            stepCount = 1,
            lastToolResults = listOf(
                ToolCallResult("c1", "file_read", success = true, output = "hello")
            ),
            policy = PermissionPolicy(adaptiveEffortRoutingEnabled = true)
        )

        val routed = TurnComplexityRouter.route(state, cloudExecutor, wasReflectionOrBounce = false)
        assertEquals(TurnComplexityTier.ROUTINE_DISCOVERY, routed.tier)
        assertEquals(ThinkingEffort.LOW, routed.config.thinkingEffort)
        assertFalse(routed.cascadedToPlanner)
    }

    @Test
    fun reflectionBounceEscalatesEffortAndCascadesToPlannerWhenOrchestratorOn() {
        val state = AgentGraphState(
            threadId = "t-bounce",
            traceId = "tr-2",
            userPrompt = "Fix compilation issue",
            stepCount = 2,
            consecutiveFailures = 1,
            policy = PermissionPolicy(adaptiveEffortRoutingEnabled = true)
        )

        val routed = TurnComplexityRouter.route(
            state = state,
            baseConfig = cloudExecutor.copy(thinkingEffort = ThinkingEffort.LOW),
            wasReflectionOrBounce = true,
            orchestratorEnabled = true,
            plannerConfigProvider = { cloudPlanner }
        )

        assertEquals(TurnComplexityTier.HIGH_STAKES_ESCALATION, routed.tier)
        assertEquals(ThinkingEffort.HIGH, routed.config.thinkingEffort)
        assertTrue(routed.cascadedToPlanner)
        assertEquals("claude-opus-4-6", routed.config.modelName)
    }

    @Test
    fun localGgufNeverCascadesToDifferentModelWeightsMidTurn() {
        val ggufCfg = LlmConfig(
            providerType = ModelProviderType.LOCAL_GGUF,
            modelName = "qwen3-4b.gguf",
            thinkingEffort = ThinkingEffort.AUTO
        )
        val state = AgentGraphState(
            threadId = "t-gguf",
            traceId = "tr-3",
            userPrompt = "Refactor parser",
            stepCount = 1,
            criticReviewRounds = 1,
            policy = PermissionPolicy(adaptiveEffortRoutingEnabled = true)
        )

        val routed = TurnComplexityRouter.route(
            state = state,
            baseConfig = ggufCfg,
            wasReflectionOrBounce = true,
            orchestratorEnabled = true,
            plannerConfigProvider = { cloudPlanner }
        )

        assertEquals(TurnComplexityTier.HIGH_STAKES_ESCALATION, routed.tier)
        assertFalse(routed.cascadedToPlanner)
        assertEquals(ModelProviderType.LOCAL_GGUF, routed.config.providerType)
        assertEquals("qwen3-4b.gguf", routed.config.modelName)
        assertEquals(ThinkingEffort.HIGH, routed.config.thinkingEffort)
    }

    @Test
    fun disabledPolicyKeepsOriginalConfigUnchanged() {
        val state = AgentGraphState(
            threadId = "t-disabled",
            traceId = "tr-4",
            userPrompt = "List files",
            stepCount = 1,
            lastToolResults = listOf(ToolCallResult("c1", "file_list", success = true, output = "a.kt")),
            policy = PermissionPolicy(adaptiveEffortRoutingEnabled = false)
        )
        val routed = TurnComplexityRouter.route(state, cloudExecutor, wasReflectionOrBounce = false)
        assertEquals(TurnComplexityTier.STANDARD_EXECUTION, routed.tier)
        assertEquals(cloudExecutor, routed.config)
    }
}
