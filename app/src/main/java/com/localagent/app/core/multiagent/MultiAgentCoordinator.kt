package com.localagent.app.core.multiagent

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.TraceStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import java.util.UUID

data class SpecialistAssignment(
    val role: SpecialistRole,
    val subPrompt: String
)

/**
 * Step 8 + Harness Upgrade: Multi-Agent Orchestrator supporting:
 * - Parallel supervisor fan-out & merge on LAN / Cloud / Mock endpoints
 * - KV-safe sequential execution when running on single-context local llama.cpp GGUF
 * - Direct Handoff when only one specialist domain applies
 */
class MultiAgentCoordinator(
    private val graphEngine: AgentGraphEngine,
    private val traceStore: TraceStore,
    private val llmConfigProvider: () -> LlmConfig = { LlmConfig(ModelProviderType.MOCK) },
    private val selectableCloudTargetsProvider: () -> List<SelectableModelTarget> = { emptyList() },
    private val configResolver: (SelectableModelTarget, LlmConfig) -> LlmConfig = { _, base -> base }
) {
    fun routeAssignments(userPrompt: String): List<SpecialistAssignment> {
        val lower = userPrompt.lowercase()
        val assignments = mutableListOf<SpecialistAssignment>()
        if (lower.contains("file") || lower.contains("workspace") || lower.contains("rag") || lower.contains("doc") || lower.contains("knowledge")) {
            assignments.add(SpecialistAssignment(SpecialistRole.FILE_RAG, userPrompt))
        }
        if (lower.contains("terminal") || lower.contains("shell") || lower.contains("ls") || lower.contains("pwd") || lower.contains("tree") || lower.contains("calc") || lower.contains("command")) {
            assignments.add(SpecialistAssignment(SpecialistRole.TERMINAL_CODE, userPrompt))
        }
        if (lower.contains("http") || lower.contains("web") || lower.contains("browse") || lower.contains("page") || lower.contains("search online")) {
            assignments.add(SpecialistAssignment(SpecialistRole.BROWSER_RESEARCH, userPrompt))
        }
        if (lower.contains("note") || lower.contains("task") || lower.contains("todo") || lower.contains("remember")) {
            assignments.add(SpecialistAssignment(SpecialistRole.NOTES_MCP, userPrompt))
        }
        if (assignments.isEmpty()) {
            assignments.add(SpecialistAssignment(SpecialistRole.FILE_RAG, userPrompt))
        }
        return assignments
    }

    fun runTeam(
        parentThreadId: String,
        userPrompt: String,
        policy: PermissionPolicy
    ): Flow<GraphStreamEvent> = flow {
        val assignments = routeAssignments(userPrompt)
        val traceId = "team-${UUID.randomUUID().toString().take(10)}"
        val start = System.currentTimeMillis()
        val baseConfig = llmConfigProvider()
        val isLocalGguf = baseConfig.providerType == ModelProviderType.LOCAL_GGUF
        val cloudPool = if (!isLocalGguf) {
            selectableCloudTargetsProvider()
                .filter { it.providerType == ModelProviderType.OPENAI_COMPATIBLE }
                .distinctBy { it.profileId.ifBlank { it.targetId } }
        } else emptyList()

        if (assignments.size == 1) {
            val a = assignments.first()
            emit(GraphStreamEvent.MultiAgentUpdate(a.role, "HANDOFF", "Direct handoff to ${a.role.label}"))
            graphEngine.startRun(
                threadId = parentThreadId,
                userPrompt = a.subPrompt,
                policy = policy,
                agentMode = AgentMode.MULTI_AGENT,
                specialistRole = a.role
            ).collect { emit(it) }
            return@flow
        }

        val workerResults: List<Triple<SpecialistRole, String, List<GraphStreamEvent>>> = if (isLocalGguf) {
            // Sequential on single-context llama.cpp to prevent g_mutex contention and KV thrashing
            assignments.map { assignment ->
                emit(GraphStreamEvent.MultiAgentUpdate(assignment.role, "RUNNING", "Running ${assignment.role.label} (local sequential)"))
                val childThread = "${parentThreadId}_${assignment.role.name.lowercase()}"
                val events = graphEngine.startRun(
                    threadId = childThread,
                    userPrompt = assignment.subPrompt,
                    policy = policy,
                    agentMode = AgentMode.MULTI_AGENT,
                    specialistRole = assignment.role
                ).toList()
                Triple(assignment.role, baseConfig.modelName, events)
            }
        } else {
            val routedPairs = assignments.mapIndexed { idx, a ->
                val target = if (cloudPool.size >= 2) cloudPool[idx % cloudPool.size] else null
                val cfg = target?.let { configResolver(it, baseConfig) }
                val label = target?.let { "${it.providerBadge} (${it.shortLabel})" } ?: baseConfig.modelName
                Triple(a, cfg, label)
            }
            routedPairs.forEach { (a, _, label) ->
                emit(GraphStreamEvent.MultiAgentUpdate(a.role, "RUNNING", "Dispatched ${a.role.label} -> $label"))
            }
            coroutineScope {
                routedPairs.map { (assignment, cfgOverride, label) ->
                    async {
                        val childThread = "${parentThreadId}_${assignment.role.name.lowercase()}"
                        val events = graphEngine.startRun(
                            threadId = childThread,
                            userPrompt = assignment.subPrompt,
                            policy = policy,
                            agentMode = AgentMode.MULTI_AGENT,
                            specialistRole = assignment.role,
                            llmConfigOverride = cfgOverride
                        ).toList()
                        Triple(assignment.role, label, events)
                    }
                }.awaitAll()
            }
        }

        val mergedSections = mutableListOf<String>()
        var anyWaitingApproval: PendingApproval? = null
        for ((role, modelBadge, events) in workerResults) {
            val approvalEv = events.filterIsInstance<GraphStreamEvent.ApprovalRequired>().lastOrNull()
            if (approvalEv != null) {
                anyWaitingApproval = approvalEv.approval
                emit(GraphStreamEvent.MultiAgentUpdate(role, "WAITING_APPROVAL", approvalEv.approval.reason))
                mergedSections.add("### ${role.label} ($modelBadge)\nPaused awaiting approval: ${approvalEv.approval.reason}")
                continue
            }
            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
            val summary = completed?.state?.finalAnswer
                ?: failed?.error?.let { "Failed: $it" }
                ?: "No output."
            emit(GraphStreamEvent.MultiAgentUpdate(role, if (failed == null) "DONE" else "FAILED", "[$modelBadge] ${summary.take(100)}"))
            mergedSections.add("### ${role.label} · `$modelBadge`\n$summary")
        }

        val modeLabel = if (isLocalGguf) "sequential on-device" else "parallel"
        val mergedAnswer = buildString {
            appendLine("**Multi-Agent Team Summary** (${assignments.size} $modeLabel specialists merged)")
            appendLine()
            mergedSections.forEach { appendLine(it); appendLine() }
        }.trim()

        val msg = ChatMessage(
            id = "msg-team-${UUID.randomUUID().toString().take(8)}",
            role = ChatRole.ASSISTANT,
            content = mergedAnswer
        )
        emit(GraphStreamEvent.AssistantMessage(msg))

        val span = TraceSpan(
            spanId = "sp-team-${UUID.randomUUID().toString().take(8)}",
            traceId = traceId,
            threadId = parentThreadId,
            name = "multi_agent_merge",
            nodeName = "SUPERVISOR",
            status = if (anyWaitingApproval != null) "PAUSED" else "OK",
            startMs = start,
            endMs = System.currentTimeMillis(),
            attributes = mapOf("specialists" to assignments.joinToString(",") { it.role.name }, "execution" to modeLabel)
        )
        traceStore.recordSpan(span)
        emit(GraphStreamEvent.SpanRecorded(span))

        if (anyWaitingApproval != null) {
            emit(GraphStreamEvent.ApprovalRequired(anyWaitingApproval))
        } else {
            val finalState = AgentGraphState(
                threadId = parentThreadId,
                traceId = traceId,
                userPrompt = userPrompt,
                messages = listOf(ChatMessage("u-$traceId", ChatRole.USER, userPrompt), msg),
                finalAnswer = mergedAnswer,
                status = GraphRunStatus.COMPLETED,
                currentNode = GraphNodeName.END,
                policy = policy,
                agentMode = AgentMode.MULTI_AGENT
            )
            emit(GraphStreamEvent.RunCompleted(finalState))
        }
    }
}
