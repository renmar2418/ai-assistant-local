package com.localagent.app.core.model

import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.ModelRuntimeInfo
import kotlinx.serialization.Serializable

/**
 * Strips credential secrets (e.g. cloud API keys) from [LlmConfig] before persisting
 * checkpoints or team assignments to SQLite.
 */
fun LlmConfig.withoutSecrets(): LlmConfig = copy(apiKey = "")

@Serializable
data class SecurityAuditEvent(
    val id: String,
    val timestampMs: Long,
    val category: String,
    val toolName: String,
    val summary: String
)

@Serializable
enum class ChatRole {
    SYSTEM, USER, ASSISTANT, TOOL
}

@Serializable
enum class ToolRiskLevel {
    READ_ONLY,
    WRITE_LOCAL,
    EXECUTE_COMMAND,
    NETWORK_READ,
    NETWORK_WRITE,
    DESTRUCTIVE
}

@Serializable
data class ToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String = "{}",
    val idempotencyKey: String = ""
)

@Serializable
data class ToolCallResult(
    val toolCallId: String,
    val toolName: String,
    val success: Boolean,
    val output: String,
    val errorMessage: String? = null,
    val untrustedContent: Boolean = false,
    val containsPrivateData: Boolean = false,
    val latencyMs: Long = 0L,
    val idempotencyKey: String = "",
    val diffPreview: String? = null
)

@Serializable
data class ModelComparisonVariant(
    val targetId: String,
    val modelLabel: String,
    val providerBadge: String,
    val content: String,
    val thinking: String = "",
    val perfSummary: String = "",
    val durationMs: Long = 0L,
    val isError: Boolean = false
)

@Serializable
data class MediaAttachment(
    val id: String,
    val path: String,
    val mimeType: String = "image/jpeg",
    val displayName: String = "",
    val width: Int = 0,
    val height: Int = 0
)

@Serializable
data class DocumentCitation(
    val title: String = "",
    val citedText: String = "",
    val pageOrLocation: String = ""
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: ChatRole,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val untrusted: Boolean = false,
    val specialistRole: SpecialistRole? = null,
    val thinking: String = "",
    val perfSummary: String = "",
    val durationMs: Long = 0L,
    val toolSuccess: Boolean = true,
    val diffPreview: String? = null,
    val planSnapshot: ExecutionPlan? = null,
    val modelLabel: String = "",
    val runtimeInfo: ModelRuntimeInfo? = null,
    val attachedChips: List<String> = emptyList(),
    val attachments: List<MediaAttachment> = emptyList(),
    val modelVariants: List<ModelComparisonVariant> = emptyList(),
    val selectedVariantIndex: Int = 0,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val citations: List<DocumentCitation> = emptyList()
)

@Serializable
enum class PlanStepStatus {
    PENDING, IN_PROGRESS, COMPLETED, FAILED, SKIPPED
}

@Serializable
data class PlanStep(
    val id: String,
    val title: String,
    val expectedToolCategory: ToolCategory? = null,
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val resultSummary: String? = null
)

@Serializable
data class ExecutionPlan(
    val goal: String,
    val steps: List<PlanStep> = emptyList(),
    val revision: Int = 1,
    val reflectionNotes: String? = null,
    val awaitingApproval: Boolean = false,
    val autoAdvance: Boolean = false
)

@Serializable
data class PendingApproval(
    val approvalId: String,
    val threadId: String,
    val toolCall: ToolCallRequest,
    val category: ToolCategory,
    val riskLevel: ToolRiskLevel,
    val reason: String,
    val lethalTrifectaFlagged: Boolean = false,
    val whoMayResume: String = "local-owner",
    val createdAtMs: Long = System.currentTimeMillis(),
    val diffPreview: String? = null
)

@Serializable
data class ApprovalDecision(
    val approvalId: String,
    val approved: Boolean,
    val editedArgumentsJson: String? = null,
    val rejectionReason: String? = null,
    val actorId: String = "local-owner",
    val allowForSession: Boolean = false
)

@Serializable
data class PendingQuestionItem(
    val question: String,
    val options: List<String> = emptyList(),
    val isMultiSelect: Boolean = false
)

@Serializable
data class PendingUserQuestion(
    val questionId: String,
    val question: String,
    val options: List<String> = emptyList(),
    val isMultiSelect: Boolean = false,
    val allowCustomAnswer: Boolean = true,
    val questions: List<PendingQuestionItem> = emptyList()
) {
    fun effectiveItems(): List<PendingQuestionItem> =
        questions.ifEmpty {
            listOf(PendingQuestionItem(question = question, options = options, isMultiSelect = isMultiSelect))
        }
}

@Serializable
data class AgentArtifactRecord(
    val id: String,
    val threadId: String,
    val fileName: String,
    val relativePath: String,
    val title: String,
    val summary: String,
    val userFacing: Boolean = true,
    val requestFeedback: Boolean = false,
    val feedbackResolved: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class SubagentWorktreeRecord(
    val worktreeId: String,
    val subagentName: String,
    val childThreadId: String,
    val mode: String = "branch", // "inherit" | "branch" | "share"
    val relativeDir: String = "",
    val modifiedFiles: List<String> = emptyList(),
    val status: String = "ACTIVE", // "ACTIVE" | "READY_TO_MERGE" | "MERGED" | "DISCARDED"
    val summary: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Pre-edit workspace file snapshot captured before file_edit / file_write / file_delete
 * so Full Harness Rewind can restore files cleanly (like Claude Code /rewind).
 */
@Serializable
data class FileRollbackSnapshot(
    val id: String,
    val path: String,
    val existedBefore: Boolean,
    val previousContent: String? = null,
    val turnUserMessageId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val snapshotFilePath: String? = null,
    val skippedReason: String? = null,
    val preForkReadOnly: Boolean = false
)

@Serializable
data class ThreadMetadata(
    val threadId: String,
    val customTitle: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val projectId: String? = null,
    val createdAtMs: Long = 0L,
    val forkedFromThreadId: String? = null,
    val forkPointMessageId: String? = null,
    val unread: Boolean = false
)

@Serializable
data class ProjectFolder(
    val id: String,
    val name: String,
    val rootPath: String,
    val isSaf: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val trusted: Boolean? = null
)

@Serializable
data class SideQuestionTurn(
    val id: String,
    val question: String,
    val answer: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val modelLabel: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class SwarmBoardMessage(
    val id: String,
    val sender: String,
    val role: String,
    val modelLabel: String = "",
    val content: String,
    val status: String = "DONE",
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
data class PairedWorkstation(
    val id: String,
    val name: String,
    val baseUrl: String,
    val mcpEndpointUrl: String = "",
    val modelName: String = "",
    val requireBiometric: Boolean = true,
    val lastSeenMs: Long = 0L,
    val status: String = "OFFLINE"
)

@Serializable
enum class GraphNodeName {
    PLAN,
    AGENT,
    CONTROLS,
    TOOL,
    VERIFY,
    REFLECT,
    END
}

@Serializable
enum class GraphRunStatus {
    RUNNING,
    WAITING_APPROVAL,
    COMPLETED,
    STOPPED,
    FAILED,
    RECURSION_LIMIT_REACHED
}

@Serializable
data class TeamWorkerReport(
    val role: SpecialistRole,
    val modelBadge: String,
    val summary: String,
    val failed: Boolean = false
)

@Serializable
data class PendingTeamAssignment(
    val role: SpecialistRole,
    val subPrompt: String,
    val modelBadge: String = "",
    val llmConfigOverride: LlmConfig? = null
)

@Serializable
data class PendingTeamApproval(
    val role: SpecialistRole,
    val childThreadId: String,
    val modelBadge: String,
    val approval: PendingApproval
)

@Serializable
data class PendingTeamSession(
    val parentThreadId: String,
    val traceId: String,
    val userPrompt: String,
    val pausedRole: SpecialistRole,
    val pausedChildThreadId: String,
    val pausedModelBadge: String,
    val completedReports: List<TeamWorkerReport> = emptyList(),
    val remainingAssignments: List<PendingTeamAssignment> = emptyList(),
    val modeLabel: String = "parallel",
    val queuedPausedApprovals: List<PendingTeamApproval> = emptyList()
)

@Serializable
enum class AgentMode(val label: String) {
    SINGLE("Single"),
    MULTI_AGENT("Team")
}

@Serializable
enum class SpecialistRole(val label: String, val categories: List<ToolCategory>) {
    FILE_RAG("Files & RAG", listOf(ToolCategory.FILES, ToolCategory.RAG)),
    TERMINAL_CODE("Terminal & Code", listOf(ToolCategory.TERMINAL, ToolCategory.FILES)),
    BROWSER_RESEARCH("Browser Research", listOf(ToolCategory.BROWSER, ToolCategory.GITHUB, ToolCategory.RAG)),
    NOTES_MCP("Notes & MCP", listOf(ToolCategory.MCP))
}

@Serializable
data class AgentGraphState(
    val threadId: String,
    val traceId: String,
    val userPrompt: String,
    val messages: List<ChatMessage> = emptyList(),
    val plan: ExecutionPlan? = null,
    val currentStepIndex: Int = 0,
    val pendingToolCalls: List<ToolCallRequest> = emptyList(),
    val approvedToolCallIds: Set<String> = emptySet(),
    val sessionAllowedTools: Set<String> = emptySet(),
    val completedIdempotencyKeys: Set<String> = emptySet(),
    val lastToolResults: List<ToolCallResult> = emptyList(),
    val pendingApproval: PendingApproval? = null,
    val pendingQuestion: PendingUserQuestion? = null,
    val fileSnapshots: List<FileRollbackSnapshot> = emptyList(),
    val currentNode: GraphNodeName = GraphNodeName.PLAN,
    val status: GraphRunStatus = GraphRunStatus.RUNNING,
    val stepCount: Int = 0,
    val recursionCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val toolCallSignatures: List<String> = emptyList(),
    val untrustedTaint: Boolean = false,
    val privateDataTaint: Boolean = false,
    val guardrailWarnings: List<String> = emptyList(),
    val finalAnswer: String? = null,
    val errorMessage: String? = null,
    val policy: PermissionPolicy = PermissionPolicy(),
    val agentMode: AgentMode = AgentMode.SINGLE,
    val runTokensUsed: Int = 0,
    val runCostUsd: Double = 0.0,
    val budgetWindDownTriggered: Boolean = false,
    val completionVerifyRetries: Int = 0,
    val criticReviewRounds: Int = 0,
    val unlockedDeferredTools: Set<String> = emptySet(),
    val autoCompactionsCount: Int = 0,
    val subagentDepth: Int = 0,
    val activeLlmConfigOverride: LlmConfig? = null,
    val activeSpecialistRole: String? = null,
    val pendingTeamSession: PendingTeamSession? = null,
    val activeLoadedSkills: List<String> = emptyList(),
    val lastRuntimeInfo: ModelRuntimeInfo? = null,
    val forkedFromThreadId: String? = null,
    val forkPointMessageId: String? = null,
    val swarmBoard: List<SwarmBoardMessage> = emptyList(),
    val activeFocus: String = "",
    val artifacts: List<AgentArtifactRecord> = emptyList(),
    val worktrees: List<SubagentWorktreeRecord> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
sealed class GraphStreamEvent {
    @Serializable
    data class NodeEntered(val node: GraphNodeName, val threadId: String, val step: Int, val recursion: Int) : GraphStreamEvent()

    @Serializable
    data class PlanUpdated(val plan: ExecutionPlan) : GraphStreamEvent()

    @Serializable
    data class AssistantMessage(val message: ChatMessage) : GraphStreamEvent()

    @Serializable
    data class TokenDelta(val delta: String) : GraphStreamEvent()

    @Serializable
    data class ThinkingDelta(val delta: String) : GraphStreamEvent()

    @Serializable
    data class ToolCallDrafting(val toolName: String?) : GraphStreamEvent()

    @Serializable
    data class ToolMessageRecorded(val message: ChatMessage) : GraphStreamEvent()

    @Serializable
    data class QuestionAsked(val question: PendingUserQuestion) : GraphStreamEvent()

    @Serializable
    data class FocusUpdated(val focus: String) : GraphStreamEvent()

    @Serializable
    data class ArtifactSaved(val artifact: AgentArtifactRecord) : GraphStreamEvent()

    @Serializable
    data class WorktreeUpdated(val worktree: SubagentWorktreeRecord) : GraphStreamEvent()

    @Serializable
    data class ToolStarted(val request: ToolCallRequest) : GraphStreamEvent()

    @Serializable
    data class ToolFinished(val result: ToolCallResult) : GraphStreamEvent()

    @Serializable
    data class ApprovalRequired(val approval: PendingApproval) : GraphStreamEvent()

    @Serializable
    data class GuardrailWarning(val message: String) : GraphStreamEvent()

    @Serializable
    data class HarnessTelemetryNotice(val category: String, val message: String) : GraphStreamEvent()

    @Serializable
    data class SpanRecorded(val span: TraceSpan) : GraphStreamEvent()

    @Serializable
    data class MultiAgentUpdate(val role: SpecialistRole, val status: String, val summary: String) : GraphStreamEvent()

    @Serializable
    data class RunCompleted(val state: AgentGraphState) : GraphStreamEvent()

    @Serializable
    data class RunFailed(val error: String, val state: AgentGraphState) : GraphStreamEvent()
}

@Serializable
data class TraceSpan(
    val spanId: String,
    val traceId: String,
    val parentSpanId: String? = null,
    val threadId: String,
    val name: String,
    val nodeName: String,
    val status: String = "OK",
    val startMs: Long = System.currentTimeMillis(),
    val endMs: Long = System.currentTimeMillis(),
    val attributes: Map<String, String> = emptyMap()
)

@Serializable
enum class ModelProviderType(val label: String) {
    LOCAL_GGUF("On-Device GGUF"),
    OPENAI_COMPATIBLE("LAN / OpenAI API"),
    MOCK("Local Mock (Offline Test)")
}

@Serializable
data class LocalModelInfo(
    val id: String,
    val name: String,
    val filePath: String,
    val sizeBytes: Long,
    val quant: String = "Q4_K_M",
    val contextLength: Int = 4096,
    val sourceUrl: String = "",
    val isActive: Boolean = false
)

@Serializable
data class ModelCatalogEntry(
    val id: String,
    val displayName: String,
    val family: String,
    val parameterSize: String,
    val quant: String,
    val approxSizeGb: Double,
    val recommendedRamGb: Int,
    val repoId: String,
    val fileName: String,
    val downloadUrl: String,
    val description: String,
    val tags: List<String> = emptyList()
)

@Serializable
data class HfModelSearchResult(
    val repoId: String,
    val modelName: String,
    val downloads: Long,
    val likes: Int,
    val tags: List<String> = emptyList()
)

@Serializable
data class HfRepoFile(
    val fileName: String,
    val sizeBytes: Long,
    val downloadUrl: String
)

@Serializable
data class DownloadProgress(
    val modelId: String,
    val fileName: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val isRunning: Boolean,
    val isComplete: Boolean = false,
    val error: String? = null
) {
    val percent: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

@Serializable
data class NoteRecord(
    val id: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class TaskRecord(
    val id: String,
    val title: String,
    val details: String = "",
    val completed: Boolean = false,
    val priority: Int = 2,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class RagDocumentRecord(
    val docId: String,
    val title: String,
    val sourceUri: String,
    val mimeType: String,
    val chunkCount: Int,
    val createdAtMs: Long = System.currentTimeMillis(),
    val collection: String = "default"
)

@Serializable
data class RagChunkRecord(
    val chunkId: String,
    val docId: String,
    val chunkIndex: Int,
    val content: String,
    val embedding: List<Float>,
    val tokenCount: Int
)

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val transportType: String = "HTTP",
    val endpointUrl: String,
    val enabled: Boolean = true,
    val authHeader: String = ""
)

@Serializable
data class McpServerHealth(
    val serverId: String,
    val serverName: String,
    val ok: Boolean,
    val toolCount: Int = 0,
    val lastError: String? = null,
    val latencyMs: Long = 0L
)

@Serializable
data class CheckpointRecord(
    val threadId: String,
    val checkpointId: String,
    val parentCheckpointId: String? = null,
    val state: AgentGraphState,
    val status: GraphRunStatus,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class GitHubApkAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L
)

@Serializable
data class GitHubReleaseInfo(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val apkAssetName: String? = null,
    val apkDownloadUrl: String? = null,
    val apkSizeBytes: Long = 0L,
    val apkAssets: List<GitHubApkAsset> = emptyList(),
    val publishedAt: String = ""
)
