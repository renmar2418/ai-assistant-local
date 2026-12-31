package com.pocket.app.core.graph

import com.pocket.app.core.guardrails.GuardrailsEngine
import com.pocket.app.core.guardrails.HookEngine
import com.pocket.app.core.llm.CloudProviderCatalog
import com.pocket.app.core.llm.ContextEngineer
import com.pocket.app.core.llm.HarnessPromptBuilder
import com.pocket.app.core.llm.LlmClient
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.llm.LlmRequest
import com.pocket.app.core.llm.ModelRuntimeInfo
import com.pocket.app.core.llm.TokenBudgetManager
import com.pocket.app.core.llm.ToolSchemaParser
import com.pocket.app.core.model.*
import com.pocket.app.core.rag.HybridRagEngine
import com.pocket.app.core.storage.BrainDirectoryManager
import com.pocket.app.core.storage.CheckpointStore
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.storage.TraceStore
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.ToolExecutionContext
import com.pocket.app.core.tools.ToolRegistry
import com.pocket.app.core.tools.UnifiedDiffGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class RewindResult(
    val newState: AgentGraphState,
    val removedPrompt: String?,
    val restoredFiles: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
)

/**
 * Unified Dual-Tier Crash-Proof Stateful Harness Loop:
 * - AUTO & FAST start directly at AGENT (zero upfront PLAN LLM call -> preserves 100% of llama.cpp KV prefix!).
 *   Planning happens inline via the `update_plan` meta-tool.
 * - PLANNING mode explicitly runs the upfront PLAN node when requested.
 * - Streams live Prose, Thinking (<think>), and ToolCallDrafting cleanly with zero raw tag leakage.
 * - Truncates large tool outputs with Head/Tail scratch-file spilling and persists full turn timelines to SQLite.
 */
class AgentGraphEngine(
    private val llmClientProvider: () -> LlmClient,
    private val llmConfigProvider: () -> LlmConfig,
    private val toolRegistry: ToolRegistry,
    private val checkpointStore: CheckpointStore,
    private val traceStore: TraceStore,
    private val controlsNode: ControlsNode = ControlsNode(toolRegistry),
    private val ragEngine: HybridRagEngine? = null,
    private val workspaceDir: File? = null,
    private val fileAccessManager: FileAccessManager? = null,
    private val hookEngine: HookEngine? = null,
    private val llmClientForConfigProvider: ((LlmConfig) -> LlmClient)? = null,
    private val secretHydrator: (LlmConfig) -> LlmConfig = { it },
    private val activePersonaPromptProvider: () -> String = { "" },
    private val activeOutputStylePromptProvider: () -> String = { "" },
    private val workspaceTrustedProvider: () -> Boolean = { true },
    private val roleConfigResolver: ((isPlanningTurn: Boolean, isSubagent: Boolean, modelHint: String?, baseConfig: LlmConfig) -> LlmConfig?)? = null,
    private val orchestratorEnabledProvider: () -> Boolean = { false },
    private val criticConfigProvider: ((baseConfig: LlmConfig) -> LlmConfig?)? = null,
    private val pocketPaths: PocketPaths? = workspaceDir?.let { PocketPaths.forWorkspace(it) },
    private val brainDirectoryManager: BrainDirectoryManager? = pocketPaths?.let { BrainDirectoryManager(it) }
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val snapshotManager = SnapshotRewindManager(workspaceDir, fileAccessManager, json, pocketPaths)
    private val toolBatcher = ToolExecutionBatcher(toolRegistry, hookEngine)
    private val pendingChildSnapshots = ConcurrentHashMap<String, MutableList<FileRollbackSnapshot>>()
    private val transcriptSyncedCounts = ConcurrentHashMap<String, Int>()

    fun getLatestState(threadId: String): AgentGraphState? =
        checkpointStore.getLatestCheckpoint(threadId)?.state

    fun listThreads(): List<CheckpointRecord> = checkpointStore.listThreads()

    fun deleteThread(threadId: String) {
        checkpointStore.deleteThread(threadId)
        pendingChildSnapshots.remove(threadId)
        transcriptSyncedCounts.remove(threadId)
        snapshotManager.deleteThreadSnapshots(threadId)
        brainDirectoryManager?.deleteThreadBrain(threadId)
    }

    /**
     * Copies any disk-backed child rollback snapshots into [parentThreadId]'s snapshot directory
     * and returns the updated snapshots (optionally tagged with [turnUserMessageId]).
     */
    fun adoptChildSnapshots(
        parentThreadId: String,
        snapshots: List<FileRollbackSnapshot>,
        turnUserMessageId: String = ""
    ): List<FileRollbackSnapshot> = snapshotManager.adoptChildSnapshots(parentThreadId, snapshots, turnUserMessageId)

    internal fun recordChildFileSnapshots(parentThreadId: String, snapshots: List<FileRollbackSnapshot>) {
        if (snapshots.isEmpty()) return
        val adopted = adoptChildSnapshots(parentThreadId, snapshots)
        pendingChildSnapshots.compute(parentThreadId) { _, existing ->
            (existing ?: Collections.synchronizedList(mutableListOf())).apply { addAll(adopted) }
        }
    }

    private fun drainChildFileSnapshots(parentThreadId: String, turnUserMessageId: String): List<FileRollbackSnapshot> {
        val drained = pendingChildSnapshots.remove(parentThreadId) ?: return emptyList()
        return synchronized(drained) {
            drained.map { snap ->
                if (turnUserMessageId.isNotBlank()) snap.copy(turnUserMessageId = turnUserMessageId) else snap
            }
        }
    }

    /**
     * Wave 1 Add-On (Granular File Rollback Inspector):
     * Lists all captured file rollback snapshots for [threadId], newest first.
     */
    fun listThreadSnapshots(threadId: String): List<FileRollbackSnapshot> {
        return checkpointStore.getLatestCheckpoint(threadId)
            ?.state
            ?.fileSnapshots
            .orEmpty()
            .sortedByDescending { it.timestampMs }
    }

    /**
     * Wave 1 Add-On (Granular File Rollback Inspector):
     * Computes a unified diff preview showing what restoring [snapshotId] would change
     * compared to the current file state on disk.
     */
    fun getSnapshotDiffPreview(threadId: String, snapshotId: String): String {
        val state = checkpointStore.getLatestCheckpoint(threadId)?.state
            ?: return "Thread '$threadId' not found."
        val snap = state.fileSnapshots.firstOrNull { it.id == snapshotId }
            ?: return "Snapshot '$snapshotId' not found."
        return snapshotManager.getDiffPreview(snap, state.policy.allFilesAccessEnabled)
    }

    /**
     * Wave 1 Add-On (Granular File Rollback Inspector):
     * Restores a single workspace file from [snapshotId] without rewinding chat messages.
     */
    fun restoreSingleSnapshot(threadId: String, snapshotId: String): Result<String> {
        val state = checkpointStore.getLatestCheckpoint(threadId)?.state
            ?: return Result.failure(IllegalStateException("Thread '$threadId' not found."))
        val snap = state.fileSnapshots.firstOrNull { it.id == snapshotId }
            ?: return Result.failure(IllegalArgumentException("Snapshot '$snapshotId' not found in thread '$threadId'."))
        return snapshotManager.restoreSnapshot(snap, state.policy.allFilesAccessEnabled)
    }

    /**
     * Persists a completed or paused state produced by an external coordinator (e.g., MultiAgentCoordinator).
     */
    fun saveExternalState(state: AgentGraphState) {
        val parentId = checkpointStore.getLatestCheckpoint(state.threadId)?.checkpointId
        saveCheckpoint(state, parentId)
    }

    fun recordThreadArtifact(threadId: String, artifact: AgentArtifactRecord) {
        val latest = checkpointStore.getLatestCheckpoint(threadId) ?: return
        val nextList = listOf(artifact) + latest.state.artifacts.filterNot { it.id == artifact.id }
        saveCheckpoint(latest.state.copy(artifacts = nextList, updatedAtMs = System.currentTimeMillis()), latest.checkpointId)
    }

    fun recordThreadWorktree(threadId: String, worktree: SubagentWorktreeRecord) {
        val latest = checkpointStore.getLatestCheckpoint(threadId) ?: return
        val nextList = listOf(worktree) + latest.state.worktrees.filterNot { it.worktreeId == worktree.worktreeId }
        saveCheckpoint(latest.state.copy(worktrees = nextList, updatedAtMs = System.currentTimeMillis()), latest.checkpointId)
    }

    /**
     * Bug #2 Fix: Marks an active/canceled thread as STOPPED in SQLite so reopening the thread
     * never auto-restarts it, and optionally preserves partial streamed text/thinking so the user
     * can copy, retry, or continue from it.
     */
    fun markThreadStopped(
        threadId: String,
        partialAssistantText: String = "",
        partialThinking: String = "",
        modelLabel: String = ""
    ): AgentGraphState? {
        val latest = checkpointStore.getLatestCheckpoint(threadId) ?: return null
        val cur = latest.state
        val trimmedText = partialAssistantText.trimEnd()
        val trimmedThink = partialThinking.trim()
        val nextMessages = if (trimmedText.isNotEmpty() || trimmedThink.isNotEmpty()) {
            val formattedContent = if (trimmedText.isNotEmpty()) "$trimmedText\n\n*(stopped)*" else "*(stopped)*"
            cur.messages + ChatMessage(
                id = "msg-stop-${UUID.randomUUID().toString().take(8)}",
                role = ChatRole.ASSISTANT,
                content = formattedContent,
                thinking = trimmedThink,
                modelLabel = modelLabel
            )
        } else {
            cur.messages
        }
        val stoppedState = cur.copy(
            messages = nextMessages,
            pendingToolCalls = emptyList(),
            pendingApproval = null,
            pendingTeamSession = null,
            finalAnswer = if (trimmedText.isNotEmpty()) trimmedText else cur.finalAnswer,
            status = GraphRunStatus.STOPPED,
            currentNode = GraphNodeName.END,
            updatedAtMs = System.currentTimeMillis()
        )
        saveCheckpoint(stoppedState, parentId = latest.checkpointId)
        return stoppedState
    }

    /**
     * Compacts long conversation history into a concise checkpoint summary (`/compact` command).
     */
    fun compactThread(threadId: String, targetTokenBudget: Int = 900): AgentGraphState? {
        val latest = checkpointStore.getLatestCheckpoint(threadId) ?: return null
        val preCompactNote = hookEngine?.evaluatePreCompact(workspaceTrustedProvider()).orEmpty()
        val compacted = TokenBudgetManager.compactMessages(latest.state.messages, targetTokenBudget)
        val withHookNote = if (preCompactNote.isNotBlank()) {
            compacted + ChatMessage(
                id = "hook-precompact-${UUID.randomUUID().toString().take(8)}",
                role = ChatRole.SYSTEM,
                content = "[PreCompact Hook Context]: $preCompactNote"
            )
        } else compacted
        val nextState = latest.state.copy(
            messages = withHookNote,
            updatedAtMs = System.currentTimeMillis()
        )
        saveCheckpoint(nextState, parentId = latest.checkpointId)
        return nextState
    }

    /**
     * Returns unique workspace file paths that have rollback snapshots from [targetMessageId] onward.
     */
    fun getRollbackFilesFromMessage(threadId: String, targetMessageId: String): List<String> {
        val state = checkpointStore.getLatestCheckpoint(threadId)?.state ?: return emptyList()
        val idx = state.messages.indexOfFirst { it.id == targetMessageId }
        if (idx < 0) return emptyList()
        val removedUserIds = state.messages.drop(idx)
            .filter { it.role == ChatRole.USER }
            .map { it.id }
            .toSet()
        // If target itself is an assistant/tool message, include its owning turn user message too
        val owningUserId = if (state.messages[idx].role != ChatRole.USER) {
            state.messages.take(idx).lastOrNull { it.role == ChatRole.USER }?.id
        } else null
        val affectedIds = if (owningUserId != null) removedUserIds + owningUserId else removedUserIds
        return state.fileSnapshots
            .filter { it.turnUserMessageId in affectedIds }
            .map { it.path }
            .distinct()
    }

    /**
     * Full Harness Rewind (Claude Code /rewind style):
     * Rewinds the thread to strictly before [targetMessageId] (or its turn if targeting an assistant reply)
     * and optionally restores every workspace file modified during or after that turn from pre-edit snapshots.
     */
    fun rewindToMessage(
        threadId: String,
        targetMessageId: String,
        restoreFiles: Boolean = false
    ): RewindResult? {
        val latest = checkpointStore.getLatestCheckpoint(threadId) ?: return null
        val state = latest.state
        val rawIdx = state.messages.indexOfFirst { it.id == targetMessageId }
        if (rawIdx < 0) return null

        // If user clicked Rewind on an assistant/tool item, rewind to the user message that started that turn
        val cutIdx = if (state.messages[rawIdx].role == ChatRole.USER) {
            rawIdx
        } else {
            val prevUserIdx = state.messages.take(rawIdx).indexOfLast { it.role == ChatRole.USER }
            if (prevUserIdx >= 0) prevUserIdx else rawIdx
        }

        val kept = state.messages.take(cutIdx)
        val removed = state.messages.drop(cutIdx)
        val removedUserPrompt = removed.firstOrNull { it.role == ChatRole.USER }?.content
        val removedUserIds = removed.filter { it.role == ChatRole.USER }.map { it.id }.toSet()

        val snapshotsToUndo = state.fileSnapshots.filter { it.turnUserMessageId in removedUserIds }
        val keptSnapshots = state.fileSnapshots.filterNot { it.turnUserMessageId in removedUserIds }
        val restoredFiles = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (restoreFiles && snapshotsToUndo.isNotEmpty()) {
            for (snap in snapshotsToUndo.asReversed()) {
                if (snap.preForkReadOnly) {
                    warnings.add("Protected '${snap.path}': modified before this conversation was forked")
                    continue
                }
                if (!snap.skippedReason.isNullOrBlank()) {
                    warnings.add("Skipped rollback for '${snap.path}': ${snap.skippedReason}")
                    continue
                }
                snapshotManager.restoreSnapshot(snap, state.policy.allFilesAccessEnabled)
                    .onSuccess { restoredFiles.add(snap.path) }
                    .onFailure { err ->
                        warnings.add("Failed to restore '${snap.path}': ${err.message ?: "unknown error"}")
                    }
            }
        }

        val newState = state.copy(
            messages = kept,
            userPrompt = kept.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty(),
            finalAnswer = kept.lastOrNull { it.role == ChatRole.ASSISTANT }?.content,
            plan = if (kept.isEmpty()) null else state.plan,
            pendingApproval = null,
            pendingQuestion = null,
            pendingToolCalls = emptyList(),
            fileSnapshots = keptSnapshots,
            status = GraphRunStatus.COMPLETED,
            currentNode = GraphNodeName.END,
            errorMessage = null,
            updatedAtMs = System.currentTimeMillis()
        )
        saveCheckpoint(newState, parentId = latest.checkpointId)
        return RewindResult(
            newState = newState,
            removedPrompt = removedUserPrompt,
            restoredFiles = restoredFiles.distinct(),
            warnings = warnings
        )
    }

    /**
     * Antigravity v2.42.0 / v2.43.0 Conversation Forking (`/fork` & "Fork from here"):
     * Creates an independent child thread branching up to [upToMessageId] (inclusive, or the latest message
     * when null), marking all inherited file rollback snapshots as [FileRollbackSnapshot.preForkReadOnly]
     * so undoing/rewinding inside the forked thread never reverts files modified before the fork point.
     */
    fun forkThread(
        sourceThreadId: String,
        upToMessageId: String? = null,
        newThreadId: String = "thread-${UUID.randomUUID().toString().take(8)}"
    ): AgentGraphState? {
        val latest = checkpointStore.getLatestCheckpoint(sourceThreadId) ?: return null
        val src = latest.state
        val cutIndex = if (upToMessageId.isNullOrBlank()) {
            src.messages.lastIndex
        } else {
            src.messages.indexOfFirst { it.id == upToMessageId }.takeIf { it >= 0 } ?: src.messages.lastIndex
        }
        val forkedMessages = if (cutIndex >= 0) src.messages.take(cutIndex + 1) else emptyList()
        val forkPointId = forkedMessages.lastOrNull()?.id
        val protectedSnapshots = snapshotManager.markSnapshotsPreForkReadOnly(src.fileSnapshots)
        val forkedState = src.copy(
            threadId = newThreadId,
            traceId = "tr-fork-${UUID.randomUUID().toString().take(8)}",
            messages = forkedMessages,
            userPrompt = forkedMessages.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty(),
            finalAnswer = forkedMessages.lastOrNull { it.role == ChatRole.ASSISTANT }?.content,
            pendingApproval = null,
            pendingQuestion = null,
            pendingToolCalls = emptyList(),
            pendingTeamSession = null,
            fileSnapshots = protectedSnapshots,
            status = GraphRunStatus.COMPLETED,
            currentNode = GraphNodeName.END,
            errorMessage = null,
            forkedFromThreadId = sourceThreadId,
            forkPointMessageId = forkPointId,
            updatedAtMs = System.currentTimeMillis()
        )
        saveCheckpoint(forkedState, parentId = null)
        return forkedState
    }

    fun startRun(
        threadId: String,
        userPrompt: String,
        policy: PermissionPolicy,
        agentMode: AgentMode = AgentMode.SINGLE,
        existingMessages: List<ChatMessage> = emptyList(),
        specialistRole: SpecialistRole? = null,
        sessionAllowedTools: Set<String> = emptySet(),
        llmConfigOverride: LlmConfig? = null,
        displayUserContent: String? = null,
        attachedChips: List<String> = emptyList(),
        subagentDepth: Int = 0,
        attachments: List<MediaAttachment> = emptyList()
    ): Flow<GraphStreamEvent> = flow {
        val traceId = "tr-${UUID.randomUUID().toString().take(12)}"
        val previousState = checkpointStore.getLatestCheckpoint(threadId)?.state
        val inheritedSessionAllowed = (previousState?.sessionAllowedTools ?: emptySet()) + sessionAllowedTools
        // Bug #1 Fix: Always prefer the canonical SQLite checkpoint history (which preserves ASSISTANT toolCalls!)
        // over UI-filtered existingMessages so Turn 2+ never sends orphaned ChatRole.TOOL messages (HTTP 400).
        val rawHistory = previousState?.messages?.takeIf { it.isNotEmpty() } ?: existingMessages
        val baseHistory = sanitizeToolMessageHistory(rawHistory)

        val sessionStartContext = if (baseHistory.isEmpty() && subagentDepth == 0) {
            hookEngine?.evaluateSessionStart(workspaceTrustedProvider()).orEmpty()
        } else ""
        val effectiveUserPrompt = if (sessionStartContext.isNotBlank()) {
            "[SessionStart Hook Context]: $sessionStartContext\n\n$userPrompt"
        } else userPrompt

        val initialMessages = baseHistory + ChatMessage(
            id = "msg-${UUID.randomUUID().toString().take(8)}",
            role = ChatRole.USER,
            content = effectiveUserPrompt,
            attachedChips = attachedChips,
            attachments = attachments
        )

        val warnings = mutableListOf<String>()
        val inj = GuardrailsEngine.detectPromptInjection(displayUserContent ?: userPrompt)
        if (inj.detected) {
            val w = "Prompt-injection pattern detected (${inj.severity}): ${inj.matchedPatterns.joinToString(", ")}"
            warnings.add(w)
            GuardrailsEngine.recordSecurityEvent("PROMPT_INJECTION", "user_input", w)
            emit(GraphStreamEvent.GuardrailWarning(w))
        }

        // Unified Single-Stream Loop: AUTO & FAST start directly at AGENT to preserve llama.cpp KV-cache prefix!
        val startNode = when (policy.executionStyle) {
            ExecutionStyle.PLANNING -> GraphNodeName.PLAN
            ExecutionStyle.FAST -> GraphNodeName.AGENT
            ExecutionStyle.AUTO -> GraphNodeName.AGENT
        }

        val initialState = AgentGraphState(
            threadId = threadId,
            traceId = traceId,
            userPrompt = displayUserContent?.takeIf { it.isNotBlank() } ?: userPrompt,
            messages = initialMessages,
            plan = previousState?.plan,
            sessionAllowedTools = inheritedSessionAllowed,
            fileSnapshots = previousState?.fileSnapshots.orEmpty(),
            artifacts = previousState?.artifacts.orEmpty(),
            worktrees = previousState?.worktrees.orEmpty(),
            swarmBoard = previousState?.swarmBoard.orEmpty(),
            untrustedTaint = previousState?.untrustedTaint == true,
            privateDataTaint = previousState?.privateDataTaint == true,
            currentNode = startNode,
            status = GraphRunStatus.RUNNING,
            guardrailWarnings = warnings,
            policy = policy,
            agentMode = agentMode,
            subagentDepth = subagentDepth,
            activeLlmConfigOverride = llmConfigOverride,
            activeSpecialistRole = specialistRole?.name
        )

        saveCheckpoint(initialState, parentId = null)
        executeLoop(initialState, specialistRole, llmConfigOverride).collect { emit(it) }
    }

    /**
     * Resumes an interrupted or HITL-paused graph thread from its latest persisted checkpoint.
     * Enforces `whoMayResume` ownership verification so unauthorized actors cannot resume.
     */
    fun resumeRun(
        threadId: String,
        approvalDecision: ApprovalDecision? = null,
        actorId: String = "local-owner",
        currentPolicyOverride: PermissionPolicy? = null
    ): Flow<GraphStreamEvent> = flow {
        val latest = checkpointStore.getLatestCheckpoint(threadId)
            ?: throw IllegalStateException("No checkpoint found for thread '$threadId'")
        var state = latest.state
        if (currentPolicyOverride != null) {
            // Sync user's latest permission mode / toggles / storage settings while preserving active plan/skill gates (fail-closed)
            val stateEnforced = state.policy.toolAllowlistEnforced || state.policy.allowedToolNames.isNotEmpty()
            val overrideEnforced = currentPolicyOverride.toolAllowlistEnforced || currentPolicyOverride.allowedToolNames.isNotEmpty()
            val mergedAllowed = when {
                stateEnforced && overrideEnforced ->
                    state.policy.allowedToolNames.intersect(currentPolicyOverride.allowedToolNames)
                stateEnforced -> state.policy.allowedToolNames
                overrideEnforced -> currentPolicyOverride.allowedToolNames
                else -> emptySet()
            }
            state = state.copy(
                policy = currentPolicyOverride.copy(
                    planGateActive = state.policy.planGateActive || currentPolicyOverride.planGateActive,
                    readOnlySkillActive = state.policy.readOnlySkillActive || currentPolicyOverride.readOnlySkillActive,
                    allowedToolNames = mergedAllowed,
                    toolAllowlistEnforced = stateEnforced || overrideEnforced
                )
            )
        }

        if (approvalDecision != null) {
            val pending = state.pendingApproval
                ?: throw IllegalStateException("Thread '$threadId' has no pending approval.")
            if (pending.whoMayResume != actorId) {
                throw SecurityException("Actor '$actorId' is not authorized to resume approval owned by '${pending.whoMayResume}'.")
            }
            if (pending.approvalId != approvalDecision.approvalId) {
                throw IllegalArgumentException("Approval ID mismatch.")
            }

            if (approvalDecision.approved) {
                val updatedCall = if (!approvalDecision.editedArgumentsJson.isNullOrBlank()) {
                    pending.toolCall.copy(
                        argumentsJson = approvalDecision.editedArgumentsJson,
                        idempotencyKey = ToolSchemaParser.computeIdempotencyKey(
                            pending.toolCall.name, approvalDecision.editedArgumentsJson
                        )
                    )
                } else pending.toolCall

                val nextSessionAllowed = if (approvalDecision.allowForSession) {
                    state.sessionAllowedTools + updatedCall.name
                } else {
                    state.sessionAllowedTools
                }

                state = state.copy(
                    pendingApproval = null,
                    pendingToolCalls = listOf(updatedCall) + state.pendingToolCalls.filter { it.id != updatedCall.id },
                    approvedToolCallIds = state.approvedToolCallIds + updatedCall.id,
                    sessionAllowedTools = nextSessionAllowed,
                    currentNode = GraphNodeName.CONTROLS,
                    status = GraphRunStatus.RUNNING,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                val denyMsg = ChatMessage(
                    id = "msg-${UUID.randomUUID().toString().take(8)}",
                    role = ChatRole.TOOL,
                    content = "Action '${pending.toolCall.name}' rejected by user. ${approvalDecision.rejectionReason.orEmpty()}".trim(),
                    toolCallId = pending.toolCall.id,
                    toolName = pending.toolCall.name,
                    toolSuccess = false
                )
                emit(GraphStreamEvent.ToolMessageRecorded(denyMsg))

                // Emit synthetic TOOL responses for every remaining unexecuted call in pendingToolCalls
                // so the next AGENT LLM request never fails with HTTP 400 (unfulfilled tool_call_id).
                val remainingCalls = state.pendingToolCalls.filter { it.id != pending.toolCall.id }
                val syntheticSkips = remainingCalls.map { skipped ->
                    ChatMessage(
                        id = "msg-skip-${UUID.randomUUID().toString().take(8)}",
                        role = ChatRole.TOOL,
                        content = "Skipped tool '${skipped.name}' because preceding action '${pending.toolCall.name}' was rejected by user.",
                        toolCallId = skipped.id,
                        toolName = skipped.name,
                        toolSuccess = false
                    )
                }
                syntheticSkips.forEach { emit(GraphStreamEvent.ToolMessageRecorded(it)) }

                state = state.copy(
                    pendingApproval = null,
                    pendingToolCalls = emptyList(),
                    messages = state.messages + denyMsg + syntheticSkips,
                    lastToolResults = listOf(
                        ToolCallResult(
                            toolCallId = pending.toolCall.id,
                            toolName = pending.toolCall.name,
                            success = false,
                            output = "",
                            errorMessage = "Rejected by user: ${approvalDecision.rejectionReason.orEmpty()}".trim()
                        )
                    ),
                    currentNode = GraphNodeName.AGENT,
                    status = GraphRunStatus.RUNNING,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            saveCheckpoint(state, parentId = latest.checkpointId)
        } else if (state.status == GraphRunStatus.WAITING_APPROVAL && state.pendingApproval != null) {
            emit(GraphStreamEvent.ApprovalRequired(state.pendingApproval!!))
            return@flow
        }

        // Preserve both the original specialistRole and re-hydrated llmConfigOverride across HITL resume!
        val resumedSpecialist = state.activeSpecialistRole?.let { name ->
            SpecialistRole.entries.firstOrNull { it.name == name }
        }
        val hydratedOverride = state.activeLlmConfigOverride?.let { cfg ->
            if (cfg.apiKey.isBlank()) secretHydrator(cfg) else cfg
        }
        executeLoop(state, specialistRole = resumedSpecialist, llmConfigOverride = hydratedOverride).collect { emit(it) }
    }

    private fun executeLoop(
        startState: AgentGraphState,
        specialistRole: SpecialistRole?,
        llmConfigOverride: LlmConfig? = null
    ): Flow<GraphStreamEvent> = flow {
        var state = startState
        val effectiveOverride = llmConfigOverride?.let { cfg ->
            if (cfg.apiKey.isBlank()) secretHydrator(cfg) else cfg
        }
        val llmConfig = effectiveOverride ?: llmConfigProvider()
        val llmClient = llmClientForConfigProvider?.invoke(llmConfig) ?: llmClientProvider()
        val activeModelDisplay = when (llmConfig.providerType) {
            ModelProviderType.OPENAI_COMPATIBLE -> CloudProviderCatalog.formatFriendlyModelName(llmConfig.modelName)
            ModelProviderType.MOCK -> "Mock"
        }
        val isCompactTier = HarnessPromptBuilder.isCompactLocalTier(llmConfig)
        var lastCheckpointId: String? = checkpointStore.getLatestCheckpoint(state.threadId)?.checkpointId
        var pendingReflectionHint: String? = null
        var lastTurnWasReflectionOrBounce = false

        while (state.status == GraphRunStatus.RUNNING) {
            val effectiveMaxRunTokens = when {
                state.policy.maxRunTokens > 0 -> state.policy.maxRunTokens
                llmConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE -> 160_000
                else -> 0
            }
            val tokenLimitHit = effectiveMaxRunTokens > 0 && state.runTokensUsed >= effectiveMaxRunTokens
            val costLimitHit = state.policy.maxRunCostUsd > 0.0 && state.runCostUsd >= state.policy.maxRunCostUsd

            // Hard recursion, step, token & live USD cost limit protection (with optional graceful wind-down synthesis)
            val hardLimitHit = state.recursionCount >= state.policy.recursionLimit ||
                state.stepCount >= state.policy.maxSteps ||
                tokenLimitHit ||
                costLimitHit
            if (hardLimitHit) {
                val canGracefulWindDown = state.policy.gracefulBudgetWindDown &&
                    !state.budgetWindDownTriggered &&
                    state.stepCount >= 1 &&
                    state.consecutiveFailures == 0
                if (!canGracefulWindDown) {
                    val reason = when {
                        costLimitHit -> "Stopped: per-run USD cost cap reached (\$${String.format(java.util.Locale.US, "%.4f", state.runCostUsd)} / \$${String.format(java.util.Locale.US, "%.2f", state.policy.maxRunCostUsd)})."
                        tokenLimitHit -> "Stopped: per-run token budget ceiling reached (${state.runTokensUsed}/$effectiveMaxRunTokens tokens)."
                        else -> "Stopped: recursion/step limit reached (${state.recursionCount}/${state.policy.recursionLimit})."
                    }
                    state = state.copy(
                        status = GraphRunStatus.RECURSION_LIMIT_REACHED,
                        currentNode = GraphNodeName.END,
                        errorMessage = reason,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                    emit(GraphStreamEvent.RunFailed(state.errorMessage!!, state))
                    return@flow
                }
                // Trigger 1 final tool-free synthesis turn so accumulated progress isn't lost!
                val costNote = if (costLimitHit) {
                    ", \$${String.format(java.util.Locale.US, "%.4f", state.runCostUsd)}/\$${String.format(java.util.Locale.US, "%.2f", state.policy.maxRunCostUsd)}"
                } else ""
                if (costLimitHit) {
                    emit(
                        GraphStreamEvent.HarnessTelemetryNotice(
                            "COST_CAP",
                            "Run USD budget cap reached (\$${String.format(java.util.Locale.US, "%.4f", state.runCostUsd)} / \$${String.format(java.util.Locale.US, "%.2f", state.policy.maxRunCostUsd)}) — winding down cleanly."
                        )
                    )
                }
                val windDownMsg = ChatMessage(
                    id = "winddown-${UUID.randomUUID().toString().take(8)}",
                    role = ChatRole.SYSTEM,
                    content = "[Harness Budget Wind-Down] Step, token, or USD budget reached (${state.stepCount}/${state.policy.maxSteps} steps, ${state.runTokensUsed} tokens$costNote). Do NOT call any more tools. Provide a concise final summary of everything completed, verified findings, and any remaining TODOs."
                )
                state = state.copy(
                    messages = state.messages + windDownMsg,
                    pendingToolCalls = emptyList(),
                    budgetWindDownTriggered = true,
                    currentNode = GraphNodeName.AGENT,
                    updatedAtMs = System.currentTimeMillis()
                )
            }

            state = state.copy(recursionCount = state.recursionCount + 1)
            val node = state.currentNode
            val spanStart = System.currentTimeMillis()
            emit(GraphStreamEvent.NodeEntered(node, state.threadId, state.stepCount, state.recursionCount))

            when (node) {
                GraphNodeName.PLAN -> {
                    val plan = createPlan(llmClient, llmConfig, state.userPrompt)
                    state = state.copy(
                        plan = plan,
                        currentStepIndex = 0,
                        currentNode = GraphNodeName.AGENT,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    emit(GraphStreamEvent.PlanUpdated(plan))
                    recordAndEmitSpan(state, "plan_node", GraphNodeName.PLAN, spanStart, "OK", mapOf("steps" to plan.steps.size.toString()))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                }

                GraphNodeName.AGENT -> {
                    // Sticky Mid-Run Auto-Compaction (Claude Code /autocompact):
                    // Compact and persist checkpoint once when history approaches context ceiling so
                    // subsequent turns enjoy a stable cached prefix instead of re-compacting ephemerally every request.
                    if (state.policy.autoCompactEnabled && !state.budgetWindDownTriggered && state.messages.size >= 8) {
                        val effectiveCtx = llmConfig.contextLength.coerceAtLeast(1024)
                        val thresholdTokens = (effectiveCtx * state.policy.autoCompactThresholdRatio.coerceIn(0.50f, 0.95f)).toInt()
                        val estHistoryTokens = TokenBudgetManager.estimateTokens(state.messages)
                        if (estHistoryTokens >= thresholdTokens) {
                            val targetTokens = (effectiveCtx * 0.50).toInt().coerceAtLeast(400)
                            val preCompactNote = hookEngine?.evaluatePreCompact(workspaceTrustedProvider()).orEmpty()
                            val compacted = TokenBudgetManager.compactMessages(state.messages, targetTokens)
                            if (compacted.size < state.messages.size) {
                                val withHookNote = if (preCompactNote.isNotBlank()) {
                                    compacted + ChatMessage(
                                        id = "hook-precompact-${UUID.randomUUID().toString().take(8)}",
                                        role = ChatRole.SYSTEM,
                                        content = "[PreCompact Hook Context]: $preCompactNote"
                                    )
                                } else compacted
                                val prevCount = state.messages.size
                                state = state.copy(
                                    messages = withHookNote,
                                    autoCompactionsCount = state.autoCompactionsCount + 1,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                                lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                                val notice = "Auto-compacted $prevCount → ${withHookNote.size} messages (~$estHistoryTokens tok) to keep prompt cache warm."
                                emit(GraphStreamEvent.HarnessTelemetryNotice("AUTO_COMPACT", notice))
                                recordAndEmitSpan(
                                    state, "auto_compact", GraphNodeName.AGENT, spanStart, "OK",
                                    mapOf("before_msgs" to prevCount.toString(), "after_msgs" to withHookNote.size.toString(), "est_tokens" to estHistoryTokens.toString())
                                )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            }
                        }
                    }

                    val allEnabledTools = allowedToolsFor(state.policy, specialistRole, state.subagentDepth)
                    val selectedTools = if (state.budgetWindDownTriggered) {
                        emptyList()
                    } else {
                        ContextEngineer.selectToolsForPrompt(
                            prompt = state.userPrompt,
                            history = state.messages,
                            enabledTools = allEnabledTools,
                            policy = state.policy,
                            specialistRole = specialistRole,
                            isCompactTier = isCompactTier,
                            unlockedDeferredTools = state.unlockedDeferredTools
                        )
                    }
                    val deferredToolSummary = if (!isCompactTier && state.policy.progressiveCloudTools && !state.budgetWindDownTriggered) {
                        ContextEngineer.buildDeferredToolSummary(allEnabledTools, selectedTools)
                    } else ""
                    val ragPack = ContextEngineer.buildRagContextBlock(state.userPrompt, ragEngine, state.policy)
                    val dedupHistory = sanitizeToolMessageHistory(
                        ContextEngineer.maskStaleToolObservations(
                            ContextEngineer.deduplicateHistory(state.messages)
                        )
                    )
                    val routedTurn = TurnComplexityRouter.route(
                        state = state,
                        baseConfig = llmConfig,
                        wasReflectionOrBounce = lastTurnWasReflectionOrBounce,
                        orchestratorEnabled = orchestratorEnabledProvider(),
                        plannerConfigProvider = {
                            roleConfigResolver?.invoke(true, false, "plan", llmConfig)?.let { cfg ->
                                if (cfg.apiKey.isBlank()) secretHydrator(cfg) else cfg
                            }
                        }
                    )
                    lastTurnWasReflectionOrBounce = false
                    val turnConfig = routedTurn.config
                    val turnClient = if (routedTurn.cascadedToPlanner) {
                        emit(
                            GraphStreamEvent.HarnessTelemetryNotice(
                                "CASCADE",
                                "Cascaded high-stakes turn to ${CloudProviderCatalog.formatFriendlyModelName(turnConfig.modelName)} (${routedTurn.reason})."
                            )
                        )
                        llmClientForConfigProvider?.invoke(turnConfig) ?: llmClient
                    } else {
                        llmClient
                    }

                    val systemPrompt = HarnessPromptBuilder.buildSystemPrompt(
                        state = state,
                        config = turnConfig,
                        specialistRole = specialistRole,
                        workspaceDir = workspaceDir,
                        ragBlock = ragPack.block,
                        personaPrompt = if (specialistRole == null) activePersonaPromptProvider() else "",
                        outputStylePrompt = if (specialistRole == null) activeOutputStylePromptProvider() else "",
                        deferredToolSummary = deferredToolSummary
                    )
                    val reqMessages = listOf(ChatMessage("sys-agent", ChatRole.SYSTEM, systemPrompt)) + dedupHistory
                    val effectiveMaxTokens = if (turnConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE) {
                        turnConfig.maxTokens.coerceAtLeast(512)
                    } else {
                        minOf(turnConfig.maxTokens, state.policy.tokenBudget / 2)
                    }
                    val req = LlmRequest(
                        messages = reqMessages,
                        tools = selectedTools,
                        config = turnConfig.copy(
                            maxTokens = effectiveMaxTokens,
                            promptCacheEnabled = state.policy.promptCacheEnabled
                        )
                    )
                    val resp = try {
                        var finalResp: com.pocket.app.core.llm.LlmResponse? = null
                        val streamedBuffer = StringBuilder()
                        val thinkingBuffer = StringBuilder()
                        turnClient.streamGenerate(req).collect { chunk ->
                            if (chunk.thinkingDelta.isNotEmpty()) {
                                thinkingBuffer.append(chunk.thinkingDelta)
                                emit(GraphStreamEvent.ThinkingDelta(chunk.thinkingDelta))
                            }
                            if (chunk.delta.isNotEmpty()) {
                                streamedBuffer.append(chunk.delta)
                                emit(GraphStreamEvent.TokenDelta(chunk.delta))
                            }
                            if (chunk.toolCallDraftName != null) {
                                emit(GraphStreamEvent.ToolCallDrafting(chunk.toolCallDraftName))
                            }
                            if (chunk.finalResponse != null) {
                                finalResp = chunk.finalResponse
                            }
                        }
                        finalResp ?: com.pocket.app.core.llm.LlmResponse(
                            content = streamedBuffer.toString(),
                            thinking = thinkingBuffer.toString()
                        )
                    } catch (err: Throwable) {
                        if (err is CancellationException) throw err
                        val causeMsg = err.cause?.let { " (caused by ${it::class.java.simpleName}: ${it.message})" }.orEmpty()
                        val detail = "${err::class.java.simpleName}: ${err.message ?: "LLM generation failed"}$causeMsg"
                        state = state.copy(
                            status = GraphRunStatus.FAILED,
                            currentNode = GraphNodeName.END,
                            errorMessage = detail,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        recordAndEmitSpan(state, "agent_node", GraphNodeName.AGENT, spanStart, "ERROR", mapOf("error" to detail))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                        lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        emit(GraphStreamEvent.RunFailed(detail, state))
                        return@flow
                    }

                    val elapsedMs = (System.currentTimeMillis() - spanStart).coerceAtLeast(1L)
                    val perfSummary = buildList {
                        if (resp.tokensPerSec > 0.0) add("${String.format(java.util.Locale.US, "%.1f", resp.tokensPerSec)} tok/s")
                        if (resp.prefillMs > 0L) add("prefill ${resp.prefillMs}ms")
                        if (resp.cachedTokens > 0) add("cache ${resp.cachedTokens}t")
                    }.joinToString(" · ")

                    val resolvedRuntime = resp.runtimeInfo ?: ModelRuntimeInfo.fromConfig(turnConfig)
                    val resolvedModelLabel = if (resolvedRuntime.failoverActive || resolvedRuntime.hasReportedMismatch()) {
                        resolvedRuntime.displayLabel()
                    } else {
                        resolvedRuntime.displayLabel().ifBlank { activeModelDisplay }
                    }

                    val turnCostUsd = com.pocket.app.core.evals.HarnessDoctor.estimateTurnCostUsd(
                        config = turnConfig,
                        promptTokens = resp.promptTokens,
                        completionTokens = resp.completionTokens,
                        cachedReadTokens = resp.cachedTokens,
                        cacheWriteTokens = resp.cacheWriteTokens
                    )
                    val nextRunCostUsd = state.runCostUsd + turnCostUsd

                    val assistantMsg = ChatMessage(
                        id = "msg-${UUID.randomUUID().toString().take(8)}",
                        role = ChatRole.ASSISTANT,
                        content = resp.content,
                        toolCalls = resp.toolCalls,
                        specialistRole = specialistRole,
                        thinking = resp.thinking,
                        perfSummary = perfSummary,
                        durationMs = elapsedMs,
                        modelLabel = resolvedModelLabel,
                        runtimeInfo = resolvedRuntime,
                        promptTokens = resp.promptTokens,
                        completionTokens = resp.completionTokens,
                        cachedTokens = resp.cachedTokens,
                        cacheWriteTokens = resp.cacheWriteTokens,
                        citations = resp.citations
                    )
                    emit(GraphStreamEvent.AssistantMessage(assistantMsg))

                    recordAndEmitSpan(
                        state, "agent_llm", GraphNodeName.AGENT, spanStart, "OK",
                        mapOf(
                            "provider" to resp.providerName,
                            "provider_id" to resolvedRuntime.providerId,
                            "configured_model" to resolvedRuntime.configuredModel,
                            "reported_model" to (resolvedRuntime.reportedModel ?: ""),
                            "endpoint_host" to resolvedRuntime.endpointHost,
                            "is_local" to resolvedRuntime.isLocal.toString(),
                            "failover_active" to resolvedRuntime.failoverActive.toString(),
                            "loaded_skills" to state.activeLoadedSkills.joinToString(","),
                            "prompt_tokens" to resp.promptTokens.toString(),
                            "completion_tokens" to resp.completionTokens.toString(),
                            "cached_tokens" to resp.cachedTokens.toString(),
                            "prefill_tokens" to resp.prefillTokens.toString(),
                            "prefill_ms" to resp.prefillMs.toString(),
                            "tokens_per_sec" to String.format(java.util.Locale.US, "%.1f", resp.tokensPerSec),
                            "kv_mode" to resp.kvMode,
                            "tools_attached" to selectedTools.size.toString(),
                            "rag_docs" to ragPack.docCount.toString(),
                            "tool_calls" to resp.toolCalls.size.toString(),
                            "turn_tier" to routedTurn.tier.name,
                            "routed_effort" to turnConfig.thinkingEffort.name,
                            "cascaded_to_planner" to routedTurn.cascadedToPlanner.toString(),
                            "turn_cost_usd" to String.format(java.util.Locale.US, "%.5f", turnCostUsd),
                            "run_cost_usd" to String.format(java.util.Locale.US, "%.5f", nextRunCostUsd)
                        )
                    )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }

                    val turnTokens = (resp.promptTokens + resp.completionTokens).takeIf { it > 0 }
                        ?: (TokenBudgetManager.estimateTokens(reqMessages) + TokenBudgetManager.estimateTokens(resp.content))
                    val nextRunTokens = state.runTokensUsed + turnTokens

                    if (resp.toolCalls.isNotEmpty()) {
                        state = state.copy(
                            messages = state.messages + assistantMsg,
                            pendingToolCalls = resp.toolCalls,
                            stepCount = state.stepCount + 1,
                            runTokensUsed = nextRunTokens,
                            runCostUsd = nextRunCostUsd,
                            lastRuntimeInfo = resolvedRuntime,
                            currentNode = GraphNodeName.CONTROLS,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    } else {
                        // Component 11: Deterministic Pre-Completion Verification Gate before accepting COMPLETED
                        val preVerify = VerifyNode.verifyBeforeCompletion(
                            state = state.copy(runTokensUsed = nextRunTokens, runCostUsd = nextRunCostUsd),
                            workspaceDir = workspaceDir,
                            hookEngine = hookEngine,
                            draftResponse = resp.content
                        )
                        if (!preVerify.passed && !preVerify.diagnosticHint.isNullOrBlank()) {
                            val gateMsg = ChatMessage(
                                id = "verify-gate-${UUID.randomUUID().toString().take(8)}",
                                role = ChatRole.SYSTEM,
                                content = preVerify.diagnosticHint
                            )
                            recordAndEmitSpan(
                                state, "verify_pre_completion", GraphNodeName.VERIFY, spanStart, "BOUNCE",
                                mapOf("issues" to preVerify.issues.joinToString(" | ").take(200))
                            )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            lastTurnWasReflectionOrBounce = true
                            state = state.copy(
                                messages = state.messages + assistantMsg + gateMsg,
                                runTokensUsed = nextRunTokens,
                                runCostUsd = nextRunCostUsd,
                                lastRuntimeInfo = resolvedRuntime,
                                completionVerifyRetries = state.completionVerifyRetries + 1,
                                currentNode = GraphNodeName.AGENT,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                            continue
                        }

                        // Prefix-Preserving Read-Only Critic / Checker Gate (opt-in, diff-triggered, cloud-first)
                        var finalRunTokens = nextRunTokens
                        var finalRunCostUsd = nextRunCostUsd
                        val rawCriticCfg = criticConfigProvider?.invoke(llmConfig) ?: llmConfig
                        val hydratedCriticCfg = if (rawCriticCfg.apiKey.isBlank()) secretHydrator(rawCriticCfg) else rawCriticCfg
                        val candidateCriticState = state.copy(runTokensUsed = nextRunTokens, runCostUsd = nextRunCostUsd)
                        if (CriticReviewGate.shouldRun(candidateCriticState, llmConfig, hydratedCriticCfg)) {
                            val criticStart = System.currentTimeMillis()
                            val criticClient = llmClientForConfigProvider?.invoke(hydratedCriticCfg) ?: llmClient
                            val verdict = CriticReviewGate.review(
                                state = candidateCriticState,
                                draftResponse = resp.content,
                                snapshotManager = snapshotManager,
                                criticClient = criticClient,
                                criticConfig = hydratedCriticCfg
                            )
                            finalRunTokens += verdict.tokensUsed
                            finalRunCostUsd += verdict.costUsd
                            val criticStatus = when {
                                verdict.skippedReason != null -> "SKIPPED"
                                verdict.approved -> "APPROVED"
                                else -> "BOUNCE"
                            }
                            recordAndEmitSpan(
                                state, "verify_critic", GraphNodeName.VERIFY, criticStart, criticStatus,
                                mapOf(
                                    "critic_model" to verdict.criticModelLabel,
                                    "severity" to verdict.severity,
                                    "issues" to verdict.issues.joinToString(" | ").take(200),
                                    "critic_tokens" to verdict.tokensUsed.toString(),
                                    "critic_cost_usd" to String.format(java.util.Locale.US, "%.5f", verdict.costUsd),
                                    "skipped" to (verdict.skippedReason ?: "")
                                )
                            )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }

                            if (!verdict.approved) {
                                val criticMsg = ChatMessage(
                                    id = "critic-gate-${UUID.randomUUID().toString().take(8)}",
                                    role = ChatRole.SYSTEM,
                                    content = verdict.toFeedbackPrompt()
                                )
                                emit(
                                    GraphStreamEvent.HarnessTelemetryNotice(
                                        "CRITIC_BOUNCE",
                                        "Critic (${verdict.criticModelLabel}) flagged ${verdict.issues.size} ${verdict.severity} issue(s) — refining edits."
                                    )
                                )
                                lastTurnWasReflectionOrBounce = true
                                state = state.copy(
                                    messages = state.messages + assistantMsg + criticMsg,
                                    runTokensUsed = finalRunTokens,
                                    runCostUsd = finalRunCostUsd,
                                    lastRuntimeInfo = resolvedRuntime,
                                    criticReviewRounds = state.criticReviewRounds + 1,
                                    currentNode = GraphNodeName.AGENT,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                                lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                                continue
                            } else if (verdict.skippedReason == null) {
                                emit(
                                    GraphStreamEvent.HarnessTelemetryNotice(
                                        "CRITIC_APPROVED",
                                        "Critic (${verdict.criticModelLabel}) verified workspace diffs cleanly."
                                    )
                                )
                            }
                        }

                        val completedPlan = state.plan?.let { p ->
                            if (state.policy.planGateActive || p.awaitingApproval) {
                                p.copy(awaitingApproval = true)
                            } else if (p.autoAdvance) {
                                p.copy(
                                    steps = p.steps.map { it.copy(status = PlanStepStatus.COMPLETED) },
                                    awaitingApproval = false
                                )
                            } else {
                                p.copy(awaitingApproval = false)
                            }
                        }
                        state = state.copy(
                            messages = state.messages + assistantMsg,
                            plan = completedPlan,
                            finalAnswer = resp.content,
                            runTokensUsed = finalRunTokens,
                            runCostUsd = finalRunCostUsd,
                            lastRuntimeInfo = resolvedRuntime,
                            status = GraphRunStatus.COMPLETED,
                            currentNode = GraphNodeName.END,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        completedPlan?.let { emit(GraphStreamEvent.PlanUpdated(it)) }
                        lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        emit(GraphStreamEvent.RunCompleted(state))
                        return@flow
                    }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                }

                GraphNodeName.CONTROLS -> {
                    val nextCall = state.pendingToolCalls.firstOrNull()
                    if (nextCall == null) {
                        state = state.copy(currentNode = GraphNodeName.VERIFY, updatedAtMs = System.currentTimeMillis())
                        lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        continue
                    }

                    when (val decision = controlsNode.evaluate(state, nextCall, llmClient, llmConfig)) {
                        is ControlsDecision.Allow -> {
                            state = state.copy(currentNode = GraphNodeName.TOOL, updatedAtMs = System.currentTimeMillis())
                            recordAndEmitSpan(state, "controls_allow", GraphNodeName.CONTROLS, spanStart, "OK", mapOf("tool" to nextCall.name))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        }
                        is ControlsDecision.SkipIdempotent -> {
                            val skipMsg = ChatMessage(
                                id = "msg-${UUID.randomUUID().toString().take(8)}",
                                role = ChatRole.TOOL,
                                content = "[Idempotent skip] Tool '${nextCall.name}' already completed for key ${decision.key}.",
                                toolCallId = nextCall.id,
                                toolName = nextCall.name,
                                toolSuccess = true
                            )
                            emit(GraphStreamEvent.ToolMessageRecorded(skipMsg))
                            state = state.copy(
                                pendingToolCalls = state.pendingToolCalls.drop(1),
                                messages = state.messages + skipMsg,
                                currentNode = if (state.pendingToolCalls.size > 1) GraphNodeName.CONTROLS else GraphNodeName.AGENT,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            recordAndEmitSpan(state, "controls_idempotent_skip", GraphNodeName.CONTROLS, spanStart, "OK", mapOf("key" to decision.key))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        }
                        is ControlsDecision.Deny -> {
                            val denyMsg = ChatMessage(
                                id = "msg-${UUID.randomUUID().toString().take(8)}",
                                role = ChatRole.TOOL,
                                content = "BLOCKED by ControlsNode: ${decision.reason}",
                                toolCallId = nextCall.id,
                                toolName = nextCall.name,
                                toolSuccess = false
                            )
                            emit(GraphStreamEvent.ToolMessageRecorded(denyMsg))
                            val skippedCalls = state.pendingToolCalls.drop(1)
                            val syntheticSkips = skippedCalls.map { skipped ->
                                ChatMessage(
                                    id = "msg-skip-${UUID.randomUUID().toString().take(8)}",
                                    role = ChatRole.TOOL,
                                    content = "Skipped tool '${skipped.name}' because preceding action '${nextCall.name}' was blocked: ${decision.reason}",
                                    toolCallId = skipped.id,
                                    toolName = skipped.name,
                                    toolSuccess = false
                                )
                            }
                            syntheticSkips.forEach { emit(GraphStreamEvent.ToolMessageRecorded(it)) }
                            state = state.copy(
                                pendingToolCalls = emptyList(),
                                messages = state.messages + denyMsg + syntheticSkips,
                                lastToolResults = listOf(ToolCallResult(nextCall.id, nextCall.name, false, "", decision.reason)),
                                consecutiveFailures = state.consecutiveFailures + 1,
                                currentNode = GraphNodeName.VERIFY,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            emit(GraphStreamEvent.GuardrailWarning("Blocked '${nextCall.name}': ${decision.reason}"))
                            recordAndEmitSpan(state, "controls_deny", GraphNodeName.CONTROLS, spanStart, "DENIED", mapOf("tool" to nextCall.name, "reason" to decision.reason))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        }
                        is ControlsDecision.RequireApproval -> {
                            state = state.copy(
                                pendingApproval = decision.approval,
                                status = GraphRunStatus.WAITING_APPROVAL,
                                currentNode = GraphNodeName.CONTROLS,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            recordAndEmitSpan(state, "controls_hitl_pause", GraphNodeName.CONTROLS, spanStart, "PAUSED", mapOf("tool" to nextCall.name, "mode" to state.policy.mode.name))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                            emit(GraphStreamEvent.ApprovalRequired(decision.approval))
                            return@flow
                        }
                    }
                }

                GraphNodeName.TOOL -> {
                    val firstCall = state.pendingToolCalls.firstOrNull()
                    if (firstCall == null) {
                        state = state.copy(currentNode = GraphNodeName.VERIFY)
                        continue
                    }

                    // Check if 2+ leading pending calls are safe read-only/network-read tools that all pass ControlsNode.Allow!
                    val parallelBatch = mutableListOf<ToolCallRequest>()
                    parallelBatch.add(firstCall)
                    val firstDef = toolRegistry.get(firstCall.name)?.definition
                    val firstCanParallel = firstCall.name !in setOf("ask_user", "ask_question", "update_plan") &&
                        firstDef?.riskLevel in setOf(ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ)
                    if (firstCanParallel && state.pendingToolCalls.size > 1) {
                        for (candidate in state.pendingToolCalls.drop(1)) {
                            val cDef = toolRegistry.get(candidate.name)?.definition
                            val isReadOnly = candidate.name !in setOf("ask_user", "ask_question", "update_plan") &&
                                cDef?.riskLevel in setOf(ToolRiskLevel.READ_ONLY, ToolRiskLevel.NETWORK_READ)
                            if (!isReadOnly) break
                            val cDecision = controlsNode.evaluate(state, candidate, llmClient, llmConfig)
                            if (cDecision is ControlsDecision.Allow) {
                                parallelBatch.add(candidate)
                            } else {
                                break
                            }
                        }
                    }

                    val scratchDir = brainDirectoryManager?.let { bdm ->
                        File(bdm.paths.brainStepsDir(state.threadId), state.stepCount.coerceAtLeast(1).toString()).apply { mkdirs() }
                    } ?: workspaceDir?.let { File(it, ".harness/scratch") }
                    val maxToolChars = if (isCompactTier) 3_600 else 16_000
                    val turnUserMsgId = state.messages.lastOrNull { it.role == ChatRole.USER }?.id.orEmpty()

                    if (parallelBatch.size >= 2) {
                        // True concurrent read-only batch execution via ToolExecutionBatcher
                        parallelBatch.forEach { emit(GraphStreamEvent.ToolStarted(it)) }
                        val batchOutcomes = toolBatcher.executeParallelBatch(
                            batch = parallelBatch,
                            state = state,
                            maxToolChars = maxToolChars,
                            scratchDir = scratchDir
                        )

                        val newWarnings = state.guardrailWarnings.toMutableList()
                        val newMessages = state.messages.toMutableList()
                        var completedKeys = state.completedIdempotencyKeys
                        var signatures = state.toolCallSignatures
                        var untrusted = state.untrustedTaint
                        var privateTaint = state.privateDataTaint

                        var latestFocus = state.activeFocus
                        for (out in batchOutcomes) {
                            out.updatedFocus?.takeIf { it.isNotBlank() }?.let { f ->
                                latestFocus = f
                                emit(GraphStreamEvent.FocusUpdated(f))
                            }
                            out.injectionWarning?.let { w ->
                                newWarnings.add(w)
                                emit(GraphStreamEvent.GuardrailWarning(w))
                            }
                            emit(GraphStreamEvent.ToolFinished(out.result))
                            emit(GraphStreamEvent.ToolMessageRecorded(out.toolMessage))
                            newMessages.add(out.toolMessage)
                            if (out.result.success) completedKeys = completedKeys + out.idempotencyKey
                            signatures = signatures + "${out.call.name}:${out.call.argumentsJson.trim()}"
                            untrusted = untrusted || out.result.untrustedContent
                            privateTaint = privateTaint || out.result.containsPrivateData
                            recordAndEmitSpan(
                                state, "tool_${out.call.name}", GraphNodeName.TOOL, spanStart,
                                if (out.result.success) "OK" else "ERROR",
                                mapOf("latency_ms" to out.result.latencyMs.toString(), "parallel_batch" to parallelBatch.size.toString())
                            )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                        }

                        val remaining = state.pendingToolCalls.drop(parallelBatch.size)
                        val allFailed = batchOutcomes.all { !it.result.success }
                        val childSnaps = drainChildFileSnapshots(state.threadId, turnUserMsgId)
                        val loadedBatchSkills = batchOutcomes.mapNotNull { it.loadedSkill }
                        var updatedBatchPolicy = state.policy
                        val nextBatchSkillNames = state.activeLoadedSkills.toMutableList()
                        for (sk in loadedBatchSkills) {
                            if (sk.command !in nextBatchSkillNames) nextBatchSkillNames.add(sk.command)
                            if (sk.readOnly) {
                                updatedBatchPolicy = updatedBatchPolicy.copy(readOnlySkillActive = true)
                            }
                            if (sk.allowedTools.isNotEmpty()) {
                                val alreadyEnforced = updatedBatchPolicy.toolAllowlistEnforced || updatedBatchPolicy.allowedToolNames.isNotEmpty()
                                val narrowed = if (!alreadyEnforced) {
                                    sk.allowedTools
                                } else {
                                    updatedBatchPolicy.allowedToolNames.intersect(sk.allowedTools)
                                }
                                updatedBatchPolicy = updatedBatchPolicy.copy(
                                    allowedToolNames = narrowed,
                                    toolAllowlistEnforced = true
                                )
                            }
                        }
                        val batchUnlocked = batchOutcomes.flatMap { it.unlockedTools }.toSet()
                        state = state.copy(
                            policy = updatedBatchPolicy,
                            activeLoadedSkills = nextBatchSkillNames,
                            activeFocus = latestFocus,
                            unlockedDeferredTools = state.unlockedDeferredTools + batchUnlocked,
                            pendingToolCalls = remaining,
                            messages = newMessages,
                            lastToolResults = batchOutcomes.map { it.result },
                            fileSnapshots = if (childSnaps.isNotEmpty()) state.fileSnapshots + childSnaps else state.fileSnapshots,
                            completedIdempotencyKeys = completedKeys,
                            consecutiveFailures = if (allFailed) state.consecutiveFailures + 1 else 0,
                            toolCallSignatures = signatures,
                            untrustedTaint = untrusted,
                            privateDataTaint = privateTaint,
                            guardrailWarnings = newWarnings,
                            currentNode = if (remaining.isNotEmpty()) GraphNodeName.CONTROLS else GraphNodeName.VERIFY,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        continue
                    }

                    val call = firstCall
                    emit(GraphStreamEvent.ToolStarted(call))
                    val preEditSnapshot = snapshotManager.captureBeforeMutation(state.threadId, call, state.policy, turnUserMsgId)
                    val outcome = toolBatcher.executeSingle(
                        call = call,
                        state = state,
                        maxToolChars = maxToolChars,
                        scratchDir = scratchDir,
                        runPostValidation = true
                    )
                    val rawResult = outcome.result
                    val inlinePlanUpdate = outcome.updatedPlan
                    val askedQuestion = outcome.askedQuestion
                    val idemKey = outcome.idempotencyKey

                    val newWarnings = state.guardrailWarnings.toMutableList()
                    outcome.injectionWarning?.let { w ->
                        newWarnings.add(w)
                        emit(GraphStreamEvent.GuardrailWarning(w))
                    }
                    if (inlinePlanUpdate != null) {
                        emit(GraphStreamEvent.PlanUpdated(inlinePlanUpdate))
                    }
                    val nextFocus = outcome.updatedFocus?.takeIf { it.isNotBlank() }?.also { f ->
                        emit(GraphStreamEvent.FocusUpdated(f))
                    } ?: state.activeFocus
                    if (outcome.postValidationIssues.isNotEmpty()) {
                        val warn = "Post-tool validation failed: ${outcome.postValidationIssues.joinToString("; ") { it.message }}"
                        newWarnings.add(warn)
                        emit(GraphStreamEvent.GuardrailWarning(warn))
                    }

                    emit(GraphStreamEvent.ToolFinished(rawResult))
                    val toolMsg = outcome.toolMessage
                    emit(GraphStreamEvent.ToolMessageRecorded(toolMsg))

                    val remaining = state.pendingToolCalls.drop(1)
                    val deferredAskSkips = if (askedQuestion != null && remaining.isNotEmpty()) {
                        remaining.map { skipped ->
                            ChatMessage(
                                id = "msg-skip-${UUID.randomUUID().toString().take(8)}",
                                role = ChatRole.TOOL,
                                content = "Deferred tool '${skipped.name}' while waiting for the user's answer to ask_user.",
                                toolCallId = skipped.id,
                                toolName = skipped.name,
                                toolSuccess = false
                            )
                        }.also { list -> list.forEach { emit(GraphStreamEvent.ToolMessageRecorded(it)) } }
                    } else emptyList()

                    val childSnaps = drainChildFileSnapshots(state.threadId, turnUserMsgId)
                    val addedSnapshots = buildList {
                        if (rawResult.success && preEditSnapshot != null) add(preEditSnapshot)
                        addAll(childSnaps)
                    }

                    val signature = "${call.name}:${call.argumentsJson.trim()}"
                    val loadedSkill = outcome.loadedSkill
                    var nextSinglePolicy = state.policy
                    val nextSingleSkills = if (loadedSkill != null && loadedSkill.command !in state.activeLoadedSkills) {
                        state.activeLoadedSkills + loadedSkill.command
                    } else state.activeLoadedSkills
                    if (loadedSkill != null) {
                        if (loadedSkill.readOnly) {
                            nextSinglePolicy = nextSinglePolicy.copy(readOnlySkillActive = true)
                        }
                        if (loadedSkill.allowedTools.isNotEmpty()) {
                            val alreadyEnforced = nextSinglePolicy.toolAllowlistEnforced || nextSinglePolicy.allowedToolNames.isNotEmpty()
                            val narrowed = if (!alreadyEnforced) {
                                loadedSkill.allowedTools
                            } else {
                                nextSinglePolicy.allowedToolNames.intersect(loadedSkill.allowedTools)
                            }
                            nextSinglePolicy = nextSinglePolicy.copy(
                                allowedToolNames = narrowed,
                                toolAllowlistEnforced = true
                            )
                        }
                    }
                    state = state.copy(
                        policy = nextSinglePolicy,
                        activeLoadedSkills = nextSingleSkills,
                        activeFocus = nextFocus,
                        unlockedDeferredTools = state.unlockedDeferredTools + outcome.unlockedTools,
                        plan = inlinePlanUpdate ?: state.plan,
                        pendingQuestion = askedQuestion,
                        pendingToolCalls = if (askedQuestion != null) emptyList() else remaining,
                        messages = state.messages + toolMsg + deferredAskSkips,
                        lastToolResults = listOf(rawResult),
                        fileSnapshots = if (addedSnapshots.isNotEmpty()) state.fileSnapshots + addedSnapshots else state.fileSnapshots,
                        completedIdempotencyKeys = if (rawResult.success) state.completedIdempotencyKeys + idemKey else state.completedIdempotencyKeys,
                        consecutiveFailures = if (rawResult.success) 0 else state.consecutiveFailures + 1,
                        toolCallSignatures = state.toolCallSignatures + signature,
                        untrustedTaint = state.untrustedTaint || rawResult.untrustedContent,
                        privateDataTaint = state.privateDataTaint || rawResult.containsPrivateData,
                        guardrailWarnings = newWarnings,
                        currentNode = if (askedQuestion != null) GraphNodeName.END else if (remaining.isNotEmpty()) GraphNodeName.CONTROLS else GraphNodeName.VERIFY,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    recordAndEmitSpan(
                        state, "tool_${call.name}", GraphNodeName.TOOL, spanStart,
                        if (rawResult.success) "OK" else "ERROR",
                        mapOf("latency_ms" to rawResult.latencyMs.toString(), "idempotency_key" to idemKey)
                    )?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)

                    if (askedQuestion != null) {
                        emit(GraphStreamEvent.QuestionAsked(askedQuestion))
                        state = state.copy(
                            status = GraphRunStatus.COMPLETED,
                            finalAnswer = askedQuestion.question,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                        emit(GraphStreamEvent.RunCompleted(state))
                        return@flow
                    }
                }

                GraphNodeName.VERIFY -> {
                    val verdict = VerifyNode.verify(state)
                    val updatedPlan = verdict.updatedPlan ?: state.plan
                    if (updatedPlan != null) emit(GraphStreamEvent.PlanUpdated(updatedPlan))
                    recordAndEmitSpan(state, "verify_node", GraphNodeName.VERIFY, spanStart, verdict.route.name, mapOf("reason" to verdict.reason))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }

                    state = when (verdict.route) {
                        VerifyRoute.CONTINUE_AGENT -> {
                            pendingReflectionHint = null
                            state.copy(
                                plan = updatedPlan,
                                currentStepIndex = (state.currentStepIndex + 1).coerceAtMost((updatedPlan?.steps?.lastIndex ?: 0).coerceAtLeast(0)),
                                currentNode = GraphNodeName.AGENT,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }
                        VerifyRoute.REFLECT_AND_REPLAN -> {
                            pendingReflectionHint = verdict.diagnosticHint ?: verdict.reason
                            state.copy(
                                plan = updatedPlan,
                                currentNode = GraphNodeName.REFLECT,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }
                        VerifyRoute.FINISH_FAILED -> {
                            state = state.copy(
                                plan = updatedPlan,
                                status = GraphRunStatus.FAILED,
                                currentNode = GraphNodeName.END,
                                errorMessage = verdict.reason,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                            emit(GraphStreamEvent.RunFailed(verdict.reason, state))
                            return@flow
                        }
                    }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                }

                GraphNodeName.REFLECT -> {
                    lastTurnWasReflectionOrBounce = true
                    val lastErr = state.lastToolResults.lastOrNull()
                    val note = pendingReflectionHint
                        ?: VerifyNode.buildDiagnosticHint(lastErr?.toolName.orEmpty(), lastErr?.errorMessage ?: "loop detected")
                    val revisedPlan = state.plan?.let { p ->
                        p.copy(revision = p.revision + 1, reflectionNotes = note)
                    }
                    if (revisedPlan != null) emit(GraphStreamEvent.PlanUpdated(revisedPlan))
                    val reflectionMsg = ChatMessage(
                        id = "refl-${UUID.randomUUID().toString().take(8)}",
                        role = ChatRole.SYSTEM,
                        content = "[Harness Diagnostic] $note"
                    )
                    state = state.copy(
                        plan = revisedPlan,
                        messages = state.messages + reflectionMsg,
                        currentNode = GraphNodeName.AGENT,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    recordAndEmitSpan(state, "reflect_replan", GraphNodeName.REFLECT, spanStart, "OK", mapOf("hint" to note.take(120)))?.let { emit(GraphStreamEvent.SpanRecorded(it)) }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                }

                GraphNodeName.END -> {
                    if (state.status == GraphRunStatus.RUNNING) {
                        state = state.copy(status = GraphRunStatus.COMPLETED)
                    }
                    lastCheckpointId = saveCheckpoint(state, lastCheckpointId)
                    emit(GraphStreamEvent.RunCompleted(state))
                    return@flow
                }
            }
        }
    }

    private suspend fun createPlan(llmClient: LlmClient, llmConfig: LlmConfig, prompt: String): ExecutionPlan {
        val resp = runCatching {
            llmClient.generate(
                LlmRequest(
                    messages = listOf(
                        ChatMessage(
                            "plan-sys", ChatRole.SYSTEM,
                            "PLANNER: Create a concise JSON ExecutionPlan matching {\"goal\":\"...\",\"steps\":[{\"id\":\"s1\",\"title\":\"...\",\"status\":\"PENDING\"}],\"revision\":1}."
                        ),
                        ChatMessage("plan-usr", ChatRole.USER, prompt)
                    ),
                    config = llmConfig.copy(temperature = 0f, maxTokens = 280),
                    requireJson = true
                )
            )
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        val parsed = resp?.content?.let { raw ->
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start >= 0 && end > start) {
                runCatching { json.decodeFromString<ExecutionPlan>(raw.substring(start, end + 1)) }.getOrNull()
            } else null
        }

        return parsed?.copy(autoAdvance = true) ?: ExecutionPlan(
            goal = prompt.take(120),
            steps = listOf(
                PlanStep("s1", "Inspect context and run relevant tools"),
                PlanStep("s2", "Verify results and synthesize concise response")
            ),
            autoAdvance = true
        )
    }

    private fun allowedToolsFor(
        policy: PermissionPolicy,
        specialistRole: SpecialistRole?,
        subagentDepth: Int = 0
    ) =
        toolRegistry.listDefinitions(policy).filter { def ->
            val roleOk = specialistRole == null || def.category in specialistRole.categories || def.category == ToolCategory.HARNESS
            val depthOk = subagentDepth < MAX_SUBAGENT_DEPTH || def.name != "delegate_subagent"
            val filesBoundaryOk = policy.toggles.filesEnabled || def.name !in ControlsNode.SHELL_AND_WORKSPACE_TOOLS
            val allowlistActive = policy.toolAllowlistEnforced || policy.allowedToolNames.isNotEmpty()
            val allowlistOk = !allowlistActive ||
                def.name in policy.allowedToolNames ||
                def.name in ControlsNode.READ_ONLY_META_TOOLS
            roleOk && depthOk && filesBoundaryOk && allowlistOk
        }

    private fun saveCheckpoint(state: AgentGraphState, parentId: String?): String {
        val id = "cp-${UUID.randomUUID().toString().take(12)}"
        val sanitizedState = state.copy(
            activeLlmConfigOverride = state.activeLlmConfigOverride?.withoutSecrets(),
            pendingTeamSession = state.pendingTeamSession?.let { sess ->
                sess.copy(
                    remainingAssignments = sess.remainingAssignments.map { a ->
                        a.copy(llmConfigOverride = a.llmConfigOverride?.withoutSecrets())
                    }
                )
            }
        )
        checkpointStore.saveCheckpoint(
            CheckpointRecord(
                threadId = sanitizedState.threadId,
                checkpointId = id,
                parentCheckpointId = parentId,
                state = sanitizedState,
                status = sanitizedState.status,
                updatedAtMs = System.currentTimeMillis()
            )
        )
        syncBrainTranscript(sanitizedState)
        return id
    }

    private fun syncBrainTranscript(state: AgentGraphState) {
        val bdm = brainDirectoryManager ?: return
        runCatching {
            val msgs = state.messages
            val prevCount = transcriptSyncedCounts[state.threadId]
                ?: bdm.transcriptFile(state.threadId).takeIf { it.exists() }?.readLines()?.size
                ?: 0
            if (msgs.size > prevCount) {
                for (idx in prevCount until msgs.size) {
                    val m = msgs[idx]
                    bdm.appendTranscriptEntry(
                        threadId = state.threadId,
                        role = m.role.name.lowercase(),
                        content = m.content,
                        toolName = m.toolName,
                        stepNumber = state.stepCount.coerceAtLeast(1),
                        timestampMs = m.timestampMs
                    )
                }
                transcriptSyncedCounts[state.threadId] = msgs.size
            }
        }
    }

    private fun recordAndEmitSpan(
        state: AgentGraphState,
        name: String,
        node: GraphNodeName,
        startMs: Long,
        status: String,
        attrs: Map<String, String>
    ): TraceSpan? {
        val span = TraceSpan(
            spanId = "sp-${UUID.randomUUID().toString().take(10)}",
            traceId = state.traceId,
            threadId = state.threadId,
            name = name,
            nodeName = node.name,
            status = status,
            startMs = startMs,
            endMs = System.currentTimeMillis(),
            attributes = attrs
        )
        traceStore.recordSpan(span)
        return span
    }

    companion object {
        const val MAX_SUBAGENT_DEPTH = 2
        const val MAX_SNAPSHOT_BYTES = 512_000L

        /**
         * Bidirectional Tool-History Sanitizer (HTTP 400 Defense-in-Depth):
         * 1) Guarantees every `ChatRole.TOOL` message is immediately preceded by an `ASSISTANT`
         *    message carrying its matching `toolCallId` (converting orphaned/duplicate `TOOL` rows
         *    into compact `SYSTEM` notes).
         * 2) Guarantees every `ASSISTANT` message carrying `toolCalls` has a matching `ChatRole.TOOL`
         *    response for EVERY `toolCallId` before the next non-`TOOL` message (or end of list),
         *    injecting synthetic `ChatRole.TOOL` responses for any interrupted/missing calls so
         *    strict OpenAI/Groq/Gemini/Anthropic APIs never reject the history with HTTP 400.
         */
        fun sanitizeToolMessageHistory(messages: List<ChatMessage>): List<ChatMessage> {
            if (messages.isEmpty()) return messages
            val out = mutableListOf<ChatMessage>()
            var activeCalls: List<ToolCallRequest> = emptyList()
            val answeredIds = mutableSetOf<String>()

            fun flushUnansweredToolCalls() {
                if (activeCalls.isEmpty()) return
                for (call in activeCalls) {
                    if (call.id !in answeredIds) {
                        out.add(
                            ChatMessage(
                                id = "healed-missing-${call.id}",
                                role = ChatRole.TOOL,
                                content = "[Tool '${call.name}' was interrupted or skipped before returning output.]",
                                toolCallId = call.id,
                                toolName = call.name,
                                toolSuccess = false
                            )
                        )
                    }
                }
                activeCalls = emptyList()
                answeredIds.clear()
            }

            for (msg in messages) {
                when (msg.role) {
                    ChatRole.ASSISTANT -> {
                        flushUnansweredToolCalls()
                        if (msg.toolCalls.isNotEmpty()) {
                            activeCalls = msg.toolCalls
                            answeredIds.clear()
                        }
                        out.add(msg)
                    }
                    ChatRole.TOOL -> {
                        val tid = msg.toolCallId
                        val activeIds = activeCalls.map { it.id }.toSet()
                        val validParent = activeCalls.isNotEmpty() &&
                            ((tid != null && tid in activeIds && tid !in answeredIds) ||
                                (tid == null && answeredIds.size < activeCalls.size))
                        if (validParent) {
                            if (tid != null) {
                                answeredIds.add(tid)
                            } else {
                                activeCalls.firstOrNull { it.id !in answeredIds }?.let { answeredIds.add(it.id) }
                            }
                            out.add(msg)
                        } else {
                            // Heal orphaned or duplicate tool observation into a passive note
                            out.add(
                                ChatMessage(
                                    id = "healed-${msg.id}",
                                    role = ChatRole.SYSTEM,
                                    content = "[Prior ${msg.toolName ?: "tool"} output]: ${msg.content.take(400)}"
                                )
                            )
                        }
                    }
                    else -> {
                        flushUnansweredToolCalls()
                        out.add(msg)
                    }
                }
            }
            flushUnansweredToolCalls()
            return out
        }

        private val planningKeywords = listOf(
            "file", "write", "create", "edit", "delete", "remove", "terminal", "shell",
            "command", "run ", "ls", "pwd", "tree", "calc", "browse", "http://", "https://",
            "website", "rag", "knowledge", "search", "note", "task", "todo", "remember",
            "github", "issue", "pull request", "repo", "plan", "build", "step", "analyze"
        )

        fun needsPlanning(prompt: String): Boolean {
            val lower = prompt.lowercase().trim()
            if (lower.length > 120) return true
            return planningKeywords.any { lower.contains(it) }
        }

        fun exportMessagesAsMarkdown(title: String, messages: List<ChatMessage>): String = buildString {
            appendLine("# ${title.ifBlank { "Pocket Conversation" }}")
            appendLine()
            for (m in messages) {
                when (m.role) {
                    ChatRole.USER -> {
                        appendLine("## User")
                        appendLine(m.content)
                        appendLine()
                    }
                    ChatRole.ASSISTANT -> {
                        if (m.content.isNotBlank()) {
                            appendLine("## Assistant")
                            appendLine(m.content)
                            appendLine()
                        }
                    }
                    ChatRole.TOOL -> {
                        appendLine("### Tool `${m.toolName ?: "tool"}` (${if (m.toolSuccess) "OK" else "ERR"})")
                        if (!m.diffPreview.isNullOrBlank()) {
                            appendLine("```diff")
                            appendLine(m.diffPreview)
                            appendLine("```")
                        } else {
                            appendLine("```")
                            appendLine(m.content.take(1000))
                            appendLine("```")
                        }
                        appendLine()
                    }
                    ChatRole.SYSTEM -> Unit
                }
            }
        }.trim()
    }
}
