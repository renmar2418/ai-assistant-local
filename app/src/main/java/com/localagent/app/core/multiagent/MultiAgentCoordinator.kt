package com.localagent.app.core.multiagent

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.TraceStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

data class SpecialistAssignment(
    val role: SpecialistRole,
    val subPrompt: String
)

/**
 * Step 8 + Harness v1.4.4: Multi-Agent Orchestrator supporting:
 * - Hybrid LLM JSON task decomposition on Cloud/LAN (focused sub-brief per specialist) +
 *   deterministic keyword fallback on local GGUF or API failure
 * - Parent thread conversation history awareness & full SQLite checkpoint persistence
 * - Parent-coordinated Team HITL resume (`resumeTeamApproval`) so approving a specialist
 *   automatically completes, synthesizes, and persists the parent Team turn
 * - Parallel supervisor fan-out & LLM supervisor synthesis on Cloud/LAN; KV-safe sequential on local GGUF
 */
class MultiAgentCoordinator(
    private val graphEngine: AgentGraphEngine,
    private val traceStore: TraceStore,
    private val llmConfigProvider: () -> LlmConfig = { LlmConfig(ModelProviderType.MOCK) },
    private val selectableCloudTargetsProvider: () -> List<SelectableModelTarget> = { emptyList() },
    private val configResolver: (SelectableModelTarget, LlmConfig) -> LlmConfig = { _, base -> base },
    private val llmClientProvider: (() -> LlmClient)? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun routeAssignments(userPrompt: String): List<SpecialistAssignment> {
        val lower = userPrompt.lowercase()
        val assignments = mutableListOf<SpecialistAssignment>()
        if (lower.contains("file") || lower.contains("workspace") || lower.contains("rag") || lower.contains("doc") || lower.contains("knowledge") || lower.contains("refactor")) {
            assignments.add(SpecialistAssignment(SpecialistRole.FILE_RAG, userPrompt))
        }
        if (lower.contains("terminal") || lower.contains("shell") || lower.contains("ls") || lower.contains("pwd") || lower.contains("tree") || lower.contains("calc") || lower.contains("command") || lower.contains("script") || lower.contains("code_exec") || lower.contains("csv") || lower.contains("calculate")) {
            assignments.add(SpecialistAssignment(SpecialistRole.TERMINAL_CODE, userPrompt))
        }
        if (lower.contains("http") || lower.contains("web") || lower.contains("browse") || lower.contains("page") || lower.contains("search online") || lower.contains("research") || lower.contains("price") || lower.contains("specs") || lower.contains("github")) {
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

    /**
     * Hybrid LLM Task Decomposition (Cloud/LAN): produces targeted sub-prompts per specialist role.
     * Returns null on local GGUF or parse failure so callers fall back seamlessly to [routeAssignments].
     */
    suspend fun decomposeAssignments(
        userPrompt: String,
        baseConfig: LlmConfig,
        priorContext: String = ""
    ): List<SpecialistAssignment> {
        val isLocalGguf = baseConfig.providerType == ModelProviderType.LOCAL_GGUF
        val client = if (!isLocalGguf) llmClientProvider?.invoke() else null
        if (client != null) {
            val decomposed = runCatching {
                val prompt = buildString {
                    if (priorContext.isNotBlank()) {
                        appendLine("Recent conversation context:")
                        appendLine(priorContext)
                        appendLine()
                    }
                    appendLine("User request: $userPrompt")
                    appendLine()
                    appendLine(
                        """Split this request across 1 to 3 specialist roles ONLY if multiple domains apply.
Return strict JSON: {"assignments":[{"role":"FILE_RAG|TERMINAL_CODE|BROWSER_RESEARCH|NOTES_MCP","subPrompt":"focused subtask for this specialist"}]}"""
                    )
                }
                val resp = client.generate(
                    LlmRequest(
                        messages = listOf(
                            ChatMessage(
                                "team-router-sys",
                                ChatRole.SYSTEM,
                                "You are the Multi-Agent Team Task Decomposer. Return ONLY valid JSON matching {\"assignments\":[{\"role\":\"...\",\"subPrompt\":\"...\"}]}."
                            ),
                            ChatMessage("team-router-usr", ChatRole.USER, prompt)
                        ),
                        tools = emptyList(),
                        config = baseConfig.copy(temperature = 0f, maxTokens = 360),
                        requireJson = true
                    )
                )
                parseAssignmentsJson(resp.content)
            }.getOrNull()
            if (!decomposed.isNullOrEmpty()) {
                return decomposed.take(3)
            }
        }
        return routeAssignments(userPrompt)
    }

    private fun parseAssignmentsJson(raw: String): List<SpecialistAssignment>? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject }.getOrNull() ?: return null
        val arr = obj["assignments"]?.jsonArray ?: return null
        val parsed = arr.mapNotNull { elem ->
            val o = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val roleRaw = o["role"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase().orEmpty()
            val role = SpecialistRole.entries.firstOrNull { it.name == roleRaw } ?: return@mapNotNull null
            val sub = o["subPrompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (sub.isBlank()) return@mapNotNull null
            SpecialistAssignment(role = role, subPrompt = sub)
        }.distinctBy { it.role }
        return parsed.takeIf { it.isNotEmpty() }
    }

    fun runTeam(
        parentThreadId: String,
        userPrompt: String,
        policy: PermissionPolicy,
        existingMessages: List<ChatMessage> = emptyList(),
        displayUserContent: String? = null,
        attachedChips: List<String> = emptyList()
    ): Flow<GraphStreamEvent> = flow {
        val previousState = graphEngine.getLatestState(parentThreadId)
        val baseHistory = previousState?.messages?.takeIf { it.isNotEmpty() } ?: existingMessages
        val priorContext = buildPriorContextRecap(baseHistory)
        val baseConfig = llmConfigProvider()
        val isLocalGguf = baseConfig.providerType == ModelProviderType.LOCAL_GGUF
        val assignments = decomposeAssignments(userPrompt, baseConfig, priorContext)

        val traceId = "team-${UUID.randomUUID().toString().take(10)}"
        val start = System.currentTimeMillis()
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
                existingMessages = baseHistory,
                specialistRole = a.role,
                displayUserContent = displayUserContent,
                attachedChips = attachedChips,
                subagentDepth = 1
            ).collect { emit(it) }
            return@flow
        }

        val userMsg = ChatMessage(
            id = "u-$traceId",
            role = ChatRole.USER,
            content = displayUserContent?.takeIf { it.isNotBlank() } ?: userPrompt,
            attachedChips = attachedChips
        )
        val historyWithUser = baseHistory + userMsg

        val routedAssignments: List<PendingTeamAssignment> = assignments.mapIndexed { idx, a ->
            val target = if (!isLocalGguf && cloudPool.size >= 2) cloudPool[idx % cloudPool.size] else null
            val cfg = target?.let { configResolver(it, baseConfig) }
            val label = target?.let { "${it.providerBadge} (${it.shortLabel})" } ?: baseConfig.modelName
            val enrichedSubPrompt = if (priorContext.isNotBlank()) {
                "[Prior conversation context]\n$priorContext\n\n[Your assigned subtask]\n${a.subPrompt}"
            } else {
                a.subPrompt
            }
            PendingTeamAssignment(
                role = a.role,
                subPrompt = enrichedSubPrompt,
                modelBadge = label,
                llmConfigOverride = cfg
            )
        }

        val modeLabel = if (isLocalGguf) "sequential on-device" else "parallel"
        val workerOutputs = executeAssignments(
            parentThreadId = parentThreadId,
            traceId = traceId,
            routedAssignments = routedAssignments,
            policy = policy,
            isLocalGguf = isLocalGguf,
            emitStatus = { role, status, summary -> emit(GraphStreamEvent.MultiAgentUpdate(role, status, summary)) }
        )

        finalizeOrPauseTeam(
            parentThreadId = parentThreadId,
            traceId = traceId,
            userPrompt = displayUserContent?.takeIf { it.isNotBlank() } ?: userPrompt,
            historyWithUser = historyWithUser,
            policy = policy,
            baseConfig = baseConfig,
            modeLabel = modeLabel,
            startMs = start,
            completedReports = workerOutputs.completedReports,
            pausedWorker = workerOutputs.pausedWorker,
            remainingAssignments = workerOutputs.remainingAssignments
        ).collect { emit(it) }
    }

    /**
     * Parent-coordinated Team HITL Resume (Bug #4 Fix):
     * Resumes the paused specialist child thread with [approvalDecision], finishes any remaining
     * specialist assignments, synthesizes ALL worker reports, and saves the full parent checkpoint.
     */
    fun resumeTeamApproval(
        parentThreadId: String,
        approvalDecision: ApprovalDecision,
        actorId: String = "local-owner"
    ): Flow<GraphStreamEvent> = flow {
        val parentState = graphEngine.getLatestState(parentThreadId)
            ?: throw IllegalStateException("No checkpoint found for parent team thread '$parentThreadId'")
        val session = parentState.pendingTeamSession
            ?: throw IllegalStateException("Thread '$parentThreadId' has no pending team session.")

        val start = System.currentTimeMillis()
        val baseConfig = llmConfigProvider()
        val isLocalGguf = baseConfig.providerType == ModelProviderType.LOCAL_GGUF

        emit(GraphStreamEvent.MultiAgentUpdate(session.pausedRole, "RUNNING", "Resuming ${session.pausedRole.label}..."))
        val childEvents = graphEngine.resumeRun(
            threadId = session.pausedChildThreadId,
            approvalDecision = approvalDecision,
            actorId = actorId
        ).toList()

        val nextApproval = childEvents.filterIsInstance<GraphStreamEvent.ApprovalRequired>().lastOrNull()?.approval
        if (nextApproval != null) {
            finalizeOrPauseTeam(
                parentThreadId = parentThreadId,
                traceId = session.traceId,
                userPrompt = session.userPrompt,
                historyWithUser = parentState.messages,
                policy = parentState.policy,
                baseConfig = baseConfig,
                modeLabel = session.modeLabel,
                startMs = start,
                completedReports = session.completedReports,
                pausedWorker = PausedWorkerInfo(
                    role = session.pausedRole,
                    childThreadId = session.pausedChildThreadId,
                    modelBadge = session.pausedModelBadge,
                    approval = nextApproval
                ),
                remainingAssignments = session.remainingAssignments
            ).collect { emit(it) }
            return@flow
        }

        val completedChild = childEvents.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
        val failedChild = childEvents.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
        val resumedSummary = completedChild?.state?.finalAnswer
            ?: failedChild?.error?.let { "Failed: $it" }
            ?: "No output."
        val resumedReport = TeamWorkerReport(
            role = session.pausedRole,
            modelBadge = session.pausedModelBadge,
            summary = resumedSummary,
            failed = failedChild != null
        )
        emit(
            GraphStreamEvent.MultiAgentUpdate(
                session.pausedRole,
                if (failedChild == null) "DONE" else "FAILED",
                "[${session.pausedModelBadge}] ${resumedSummary.take(100)}"
            )
        )

        val accumulated = session.completedReports + resumedReport
        val remainingOutcomes = if (session.remainingAssignments.isNotEmpty()) {
            executeAssignments(
                parentThreadId = parentThreadId,
                traceId = session.traceId,
                routedAssignments = session.remainingAssignments,
                policy = parentState.policy,
                isLocalGguf = isLocalGguf,
                emitStatus = { role, status, summary -> emit(GraphStreamEvent.MultiAgentUpdate(role, status, summary)) }
            )
        } else {
            BatchWorkerOutcomes(emptyList(), null, emptyList())
        }

        finalizeOrPauseTeam(
            parentThreadId = parentThreadId,
            traceId = session.traceId,
            userPrompt = session.userPrompt,
            historyWithUser = parentState.messages,
            policy = parentState.policy,
            baseConfig = baseConfig,
            modeLabel = session.modeLabel,
            startMs = start,
            completedReports = accumulated + remainingOutcomes.completedReports,
            pausedWorker = remainingOutcomes.pausedWorker,
            remainingAssignments = remainingOutcomes.remainingAssignments
        ).collect { emit(it) }
    }

    private data class PausedWorkerInfo(
        val role: SpecialistRole,
        val childThreadId: String,
        val modelBadge: String,
        val approval: PendingApproval
    )

    private data class BatchWorkerOutcomes(
        val completedReports: List<TeamWorkerReport>,
        val pausedWorker: PausedWorkerInfo?,
        val remainingAssignments: List<PendingTeamAssignment>
    )

    private suspend fun executeAssignments(
        parentThreadId: String,
        traceId: String,
        routedAssignments: List<PendingTeamAssignment>,
        policy: PermissionPolicy,
        isLocalGguf: Boolean,
        emitStatus: suspend (SpecialistRole, String, String) -> Unit
    ): BatchWorkerOutcomes {
        val rawResults: List<Triple<PendingTeamAssignment, String, List<GraphStreamEvent>>> = if (isLocalGguf) {
            val out = mutableListOf<Triple<PendingTeamAssignment, String, List<GraphStreamEvent>>>()
            for (idx in routedAssignments.indices) {
                val a = routedAssignments[idx]
                emitStatus(a.role, "RUNNING", "Running ${a.role.label} (local sequential)")
                val childThread = "${parentThreadId}_${traceId.takeLast(6)}_${a.role.name.lowercase()}"
                val events = graphEngine.startRun(
                    threadId = childThread,
                    userPrompt = a.subPrompt,
                    policy = policy,
                    agentMode = AgentMode.MULTI_AGENT,
                    specialistRole = a.role,
                    llmConfigOverride = a.llmConfigOverride,
                    subagentDepth = 1
                ).toList()
                out.add(Triple(a, childThread, events))
                if (events.any { it is GraphStreamEvent.ApprovalRequired }) {
                    break
                }
            }
            out
        } else {
            routedAssignments.forEach { a ->
                emitStatus(a.role, "RUNNING", "Dispatched ${a.role.label} -> ${a.modelBadge}")
            }
            coroutineScope {
                routedAssignments.map { a ->
                    async {
                        val childThread = "${parentThreadId}_${traceId.takeLast(6)}_${a.role.name.lowercase()}"
                        val events = graphEngine.startRun(
                            threadId = childThread,
                            userPrompt = a.subPrompt,
                            policy = policy,
                            agentMode = AgentMode.MULTI_AGENT,
                            specialistRole = a.role,
                            llmConfigOverride = a.llmConfigOverride,
                            subagentDepth = 1
                        ).toList()
                        Triple(a, childThread, events)
                    }
                }.awaitAll()
            }
        }

        val completedReports = mutableListOf<TeamWorkerReport>()
        var paused: PausedWorkerInfo? = null
        val remaining = mutableListOf<PendingTeamAssignment>()
        val executedRoles = rawResults.map { it.first.role }.toSet()

        for ((assignment, childThread, events) in rawResults) {
            val approvalEv = events.filterIsInstance<GraphStreamEvent.ApprovalRequired>().lastOrNull()
            if (approvalEv != null) {
                emitStatus(assignment.role, "WAITING_APPROVAL", approvalEv.approval.reason)
                if (paused == null) {
                    paused = PausedWorkerInfo(assignment.role, childThread, assignment.modelBadge, approvalEv.approval)
                } else {
                    remaining.add(assignment)
                }
                continue
            }
            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
            val summary = completed?.state?.finalAnswer
                ?: failed?.error?.let { "Failed: $it" }
                ?: "No output."
            emitStatus(assignment.role, if (failed == null) "DONE" else "FAILED", "[${assignment.modelBadge}] ${summary.take(100)}")
            completedReports.add(
                TeamWorkerReport(
                    role = assignment.role,
                    modelBadge = assignment.modelBadge,
                    summary = summary,
                    failed = failed != null
                )
            )
        }

        // Preserve any unexecuted sequential assignments after a pause
        routedAssignments.filter { it.role !in executedRoles }.forEach { remaining.add(it) }
        return BatchWorkerOutcomes(completedReports, paused, remaining)
    }

    private fun finalizeOrPauseTeam(
        parentThreadId: String,
        traceId: String,
        userPrompt: String,
        historyWithUser: List<ChatMessage>,
        policy: PermissionPolicy,
        baseConfig: LlmConfig,
        modeLabel: String,
        startMs: Long,
        completedReports: List<TeamWorkerReport>,
        pausedWorker: PausedWorkerInfo?,
        remainingAssignments: List<PendingTeamAssignment>
    ): Flow<GraphStreamEvent> = flow {
        if (pausedWorker != null) {
            val parentApproval = pausedWorker.approval.copy(threadId = parentThreadId)
            val session = PendingTeamSession(
                parentThreadId = parentThreadId,
                traceId = traceId,
                userPrompt = userPrompt,
                pausedRole = pausedWorker.role,
                pausedChildThreadId = pausedWorker.childThreadId,
                pausedModelBadge = pausedWorker.modelBadge,
                completedReports = completedReports,
                remainingAssignments = remainingAssignments,
                modeLabel = modeLabel
            )
            val pausedState = AgentGraphState(
                threadId = parentThreadId,
                traceId = traceId,
                userPrompt = userPrompt,
                messages = historyWithUser,
                pendingApproval = parentApproval,
                pendingTeamSession = session,
                status = GraphRunStatus.WAITING_APPROVAL,
                currentNode = GraphNodeName.CONTROLS,
                policy = policy,
                agentMode = AgentMode.MULTI_AGENT,
                updatedAtMs = System.currentTimeMillis()
            )
            graphEngine.saveExternalState(pausedState)

            val span = TraceSpan(
                spanId = "sp-team-${UUID.randomUUID().toString().take(8)}",
                traceId = traceId,
                threadId = parentThreadId,
                name = "multi_agent_pause",
                nodeName = "SUPERVISOR",
                status = "PAUSED",
                startMs = startMs,
                endMs = System.currentTimeMillis(),
                attributes = mapOf("paused_role" to pausedWorker.role.name, "completed_workers" to completedReports.size.toString())
            )
            traceStore.recordSpan(span)
            emit(GraphStreamEvent.SpanRecorded(span))
            emit(GraphStreamEvent.ApprovalRequired(parentApproval))
            return@flow
        }

        val mergedSections = completedReports.map { r ->
            "### ${r.role.label} · `${r.modelBadge}`\n${r.summary}"
        }
        val successCount = completedReports.count { !it.failed }

        val rawMerged = buildString {
            appendLine("**Multi-Agent Team Summary** (${completedReports.size} $modeLabel specialists merged)")
            appendLine()
            mergedSections.forEach { appendLine(it); appendLine() }
        }.trim()

        val synthesized = if (successCount >= 2) {
            trySupervisorSynthesis(userPrompt, mergedSections, baseConfig)
        } else null

        val finalAnswer = if (!synthesized.isNullOrBlank()) {
            buildString {
                appendLine(synthesized.trim())
                appendLine()
                appendLine("---")
                appendLine("<details><summary>Specialist Reports (${completedReports.size} $modeLabel)</summary>")
                appendLine()
                mergedSections.forEach { appendLine(it); appendLine() }
                append("</details>")
            }.trim()
        } else rawMerged

        val msg = ChatMessage(
            id = "msg-team-${UUID.randomUUID().toString().take(8)}",
            role = ChatRole.ASSISTANT,
            content = finalAnswer
        )
        emit(GraphStreamEvent.AssistantMessage(msg))

        val span = TraceSpan(
            spanId = "sp-team-${UUID.randomUUID().toString().take(8)}",
            traceId = traceId,
            threadId = parentThreadId,
            name = "multi_agent_merge",
            nodeName = "SUPERVISOR",
            status = "OK",
            startMs = startMs,
            endMs = System.currentTimeMillis(),
            attributes = mapOf(
                "specialists" to completedReports.joinToString(",") { it.role.name },
                "execution" to modeLabel,
                "synthesized" to (synthesized != null).toString()
            )
        )
        traceStore.recordSpan(span)
        emit(GraphStreamEvent.SpanRecorded(span))

        val finalState = AgentGraphState(
            threadId = parentThreadId,
            traceId = traceId,
            userPrompt = userPrompt,
            messages = historyWithUser + msg,
            finalAnswer = finalAnswer,
            pendingApproval = null,
            pendingTeamSession = null,
            status = GraphRunStatus.COMPLETED,
            currentNode = GraphNodeName.END,
            policy = policy,
            agentMode = AgentMode.MULTI_AGENT,
            updatedAtMs = System.currentTimeMillis()
        )
        graphEngine.saveExternalState(finalState)
        emit(GraphStreamEvent.RunCompleted(finalState))
    }

    private fun buildPriorContextRecap(history: List<ChatMessage>): String {
        val recent = history
            .filter { (it.role == ChatRole.USER || it.role == ChatRole.ASSISTANT) && it.content.isNotBlank() }
            .takeLast(4)
        if (recent.isEmpty()) return ""
        return recent.joinToString("\n") { m ->
            "${m.role.name.lowercase()}: ${m.content.replace('\n', ' ').take(180)}"
        }
    }

    private suspend fun trySupervisorSynthesis(
        userPrompt: String,
        sections: List<String>,
        baseConfig: LlmConfig
    ): String? {
        val client = llmClientProvider?.invoke() ?: return null
        val synthesisPrompt = buildString {
            appendLine("Original user request: $userPrompt")
            appendLine()
            appendLine("Specialist reports:")
            sections.forEach { appendLine(it.take(2_500)); appendLine() }
            append("Synthesize these specialist reports into ONE concise, deduplicated, grounded final answer. Preserve exact file paths, numbers, and URLs without inventing new claims.")
        }
        return runCatching {
            val resp = client.generate(
                LlmRequest(
                    messages = listOf(
                        ChatMessage(
                            "sup-sys",
                            ChatRole.SYSTEM,
                            "You are the Multi-Agent Supervisor. Merge specialist findings into one crisp, cohesive answer."
                        ),
                        ChatMessage("sup-usr", ChatRole.USER, synthesisPrompt)
                    ),
                    tools = emptyList(),
                    config = baseConfig.copy(
                        temperature = 0.2f,
                        maxTokens = minOf(baseConfig.maxTokens, 1024)
                    )
                )
            )
            resp.content.trim().takeIf { it.length >= 20 }
        }.getOrNull()
    }
}
