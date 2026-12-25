package com.localagent.app

import com.localagent.app.core.evals.EvalSuite
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmResponse
import com.localagent.app.core.llm.MockLlmClient
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AgentGraphEngineTest {

    @Test
    fun hitlPauseResumeAndWhoMayResumeEnforced() = runTest {
        val cpStore = InMemoryCheckpointStore()
        val traceStore = InMemoryTraceStore()
        val registry = ToolRegistry()
        val execCount = AtomicInteger(0)
        registry.register(
            object : AgentTool {
                override val definition = ToolDefinition("write_doc", "write", ToolCategory.FILES, ToolRiskLevel.WRITE_LOCAL)
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                    execCount.incrementAndGet()
                    return ToolResult(true, "Saved document")
                }
            }
        )

        val mock = MockLlmClient { req ->
            if (req.requireJson) LlmResponse("""{"goal":"write","steps":[{"id":"s1","title":"write doc","status":"PENDING"}],"revision":1}""")
            else if (req.messages.none { it.role == ChatRole.TOOL }) LlmResponse("", listOf(ToolCallRequest("tc1", "write_doc", """{"name":"a.txt"}""", "idem-1")))
            else LlmResponse("Finished writing.")
        }

        val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, cpStore, traceStore)
        val first = engine.startRun("t-hitl", "save doc", PermissionPolicy(mode = PermissionMode.SANDBOXED)).toList()
        val approval = first.filterIsInstance<GraphStreamEvent.ApprovalRequired>().single().approval
        assertEquals(0, execCount.get())

        // Unauthorized actor must be rejected!
        var rejected = false
        try {
            engine.resumeRun("t-hitl", ApprovalDecision(approval.approvalId, true, actorId = "attacker"), actorId = "attacker").toList()
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue("Expected SecurityException for unauthorized actor", rejected)

        // Authorized owner resumes cleanly
        val resumed = engine.resumeRun("t-hitl", ApprovalDecision(approval.approvalId, true, actorId = "local-owner"), actorId = "local-owner").toList()
        assertTrue(resumed.any { it is GraphStreamEvent.RunCompleted })
        assertEquals(1, execCount.get())

        // Replay check: idempotency key skips duplicate execution
        val finalState = engine.getLatestState("t-hitl")!!
        val replay = ControlsNode(registry).evaluate(
            finalState.copy(approvedToolCallIds = emptySet()),
            ToolCallRequest("tc2", "write_doc", """{"name":"a.txt"}""", "idem-1")
        )
        assertTrue(replay is ControlsDecision.SkipIdempotent)
    }

    @Test
    fun recursionLimitStopsRunawayLoop() = runTest {
        val registry = ToolRegistry()
        registry.register(
            object : AgentTool {
                override val definition = ToolDefinition("loop_tool", "loops", ToolCategory.FILES, ToolRiskLevel.READ_ONLY)
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext) = ToolResult(false, "", "boom")
            }
        )
        val mock = MockLlmClient { req ->
            if (req.requireJson) LlmResponse("""{"goal":"loop","steps":[{"id":"s1","title":"try","status":"PENDING"}],"revision":1}""")
            else LlmResponse("", listOf(ToolCallRequest("tc-${System.nanoTime()}", "loop_tool", "{}", "k-${System.nanoTime()}")))
        }
        val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, InMemoryCheckpointStore(), InMemoryTraceStore())
        val events = engine.startRun("t-loop", "loop forever", PermissionPolicy(mode = PermissionMode.UNRESTRICTED, maxSteps = 5, recursionLimit = 8)).toList()
        val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
        assertNotNull(failed)
        assertTrue(
            failed!!.state.status == GraphRunStatus.RECURSION_LIMIT_REACHED ||
                failed.state.status == GraphRunStatus.FAILED
        )
    }

    @Test
    fun thirtyRunReliabilityTestZeroDuplicates() = runTest {
        val (passed, total, dupes) = EvalSuite().run30RunReliabilityTest()
        assertEquals(30, total)
        assertEquals(30, passed)
        assertEquals(0, dupes)
    }

    @Test
    fun unifiedLoopPreservesKvCacheInAutoAndSupportsExplicitPlanningMode() = runTest {
        val mock = MockLlmClient()
        val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, ToolRegistry(), InMemoryCheckpointStore(), InMemoryTraceStore())

        val fastEvents = engine.startRun("t-greet", "hello", PermissionPolicy(executionStyle = ExecutionStyle.AUTO)).toList()
        val fastNodes = fastEvents.filterIsInstance<GraphStreamEvent.NodeEntered>().map { it.node }
        assertFalse("Simple greeting should skip upfront PLAN in AUTO mode", GraphNodeName.PLAN in fastNodes)
        assertTrue(fastEvents.any { it is GraphStreamEvent.RunCompleted })

        val autoToolEvents = engine.startRun("t-auto-tool", "list files in workspace", PermissionPolicy(executionStyle = ExecutionStyle.AUTO)).toList()
        val autoToolNodes = autoToolEvents.filterIsInstance<GraphStreamEvent.NodeEntered>().map { it.node }
        assertFalse("AUTO unified loop skips upfront PLAN LLM call to preserve llama.cpp KV cache", GraphNodeName.PLAN in autoToolNodes)
        assertTrue(autoToolEvents.any { it is GraphStreamEvent.RunCompleted })

        val planEvents = engine.startRun("t-plan", "create file report.md and search RAG", PermissionPolicy(executionStyle = ExecutionStyle.PLANNING)).toList()
        val planNodes = planEvents.filterIsInstance<GraphStreamEvent.NodeEntered>().map { it.node }
        assertTrue("Explicit PLANNING mode should run PLAN node", GraphNodeName.PLAN in planNodes)
    }
}
