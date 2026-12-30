package com.localagent.app.core.graph

import com.localagent.app.core.evals.HarnessDoctor
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.model.AgentGraphState
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class CriticVerdict(
    val approved: Boolean,
    val severity: String = "NONE", // "NONE" | "MINOR" | "MAJOR"
    val issues: List<String> = emptyList(),
    val suggestedFix: String = "",
    val tokensUsed: Int = 0,
    val costUsd: Double = 0.0,
    val criticModelLabel: String = "",
    val skippedReason: String? = null
) {
    fun toFeedbackPrompt(): String = buildString {
        appendLine("[Read-Only Critic Review ($criticModelLabel · severity=$severity)]")
        appendLine("Before finalizing, address these review finding(s) on your workspace edits:")
        issues.forEachIndexed { idx, issue -> appendLine("${idx + 1}. $issue") }
        if (suggestedFix.isNotBlank()) {
            appendLine("Suggested fix: $suggestedFix")
        }
        append("Apply targeted fixes with `file_edit` / `file_write` and verify before replying, or clearly explain if a finding is a false positive.")
    }.trimEnd()
}

/**
 * Prefix-Preserving Read-Only Critic / Checker Gate (v1.4.16 — inspired by CodeAF Checker,
 * Perplexity CLI Actor-Critic, and GitHub Copilot Fusion Critique):
 * - Opt-in (`policy.criticGateEnabled`), diff-triggered only (skips Q&A / read-only turns).
 * - Cloud-first by default (`policy.criticAllowLocalGguf == false` skips local GGUF to avoid KV flush).
 * - Runs in an isolated read-only request containing ONLY goal + unified diffs + last exec output +
 *   draft reply so the Actor's primary KV/prompt cache prefix stays 100% intact.
 * - Fails open on transport or JSON parse errors so a Critic hiccup never fails a completed Actor turn.
 */
object CriticReviewGate {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_TOTAL_DIFF_CHARS = 6_000
    private const val MAX_EXEC_LOG_CHARS = 1_500
    private const val MAX_DRAFT_CHARS = 1_200

    fun currentTurnEditedPaths(state: AgentGraphState): List<String> {
        val currentTurnUserId = state.messages.lastOrNull { it.role == ChatRole.USER }?.id.orEmpty()
        if (currentTurnUserId.isBlank()) return emptyList()
        return state.fileSnapshots
            .filter { it.turnUserMessageId == currentTurnUserId }
            .map { it.path }
            .distinct()
    }

    fun shouldRun(state: AgentGraphState, actorConfig: LlmConfig, criticConfig: LlmConfig): Boolean {
        val policy = state.policy
        if (!policy.criticGateEnabled) return false
        if (state.budgetWindDownTriggered || policy.planGateActive) return false
        val maxRounds = policy.maxCriticRounds.coerceIn(1, 2)
        if (state.criticReviewRounds >= maxRounds) return false
        if (currentTurnEditedPaths(state).isEmpty()) return false
        if (criticConfig.providerType == ModelProviderType.LOCAL_GGUF && !policy.criticAllowLocalGguf) {
            return false
        }
        // If Actor itself is local GGUF and Critic was not routed to a cloud target, respect criticAllowLocalGguf
        if (actorConfig.providerType == ModelProviderType.LOCAL_GGUF &&
            criticConfig.providerType == ModelProviderType.LOCAL_GGUF &&
            !policy.criticAllowLocalGguf
        ) {
            return false
        }
        return true
    }

    suspend fun review(
        state: AgentGraphState,
        draftResponse: String,
        snapshotManager: SnapshotRewindManager,
        criticClient: LlmClient,
        criticConfig: LlmConfig
    ): CriticVerdict {
        val currentTurnUserId = state.messages.lastOrNull { it.role == ChatRole.USER }?.id.orEmpty()
        val turnSnapshots = state.fileSnapshots
            .filter { it.turnUserMessageId == currentTurnUserId }
            .groupBy { it.path }
            .mapValues { (_, list) -> list.first() } // earliest pre-edit snapshot in turn shows net diff

        if (turnSnapshots.isEmpty()) {
            return CriticVerdict(approved = true, skippedReason = "No modified files in current turn")
        }

        val diffBundle = buildString {
            var remaining = MAX_TOTAL_DIFF_CHARS
            for ((path, snap) in turnSnapshots) {
                if (remaining <= 120) break
                val preview = snapshotManager.getDiffPreview(snap, state.policy.allFilesAccessEnabled)
                val snippet = preview.take(remaining)
                appendLine("### File: $path")
                appendLine(snippet)
                appendLine()
                remaining -= snippet.length
            }
        }.trim()

        val lastExecOutput = state.messages
            .takeLast(10)
            .lastOrNull { it.role == ChatRole.TOOL && (it.toolName == "terminal_exec" || it.toolName == "code_exec") }
            ?.content
            ?.take(MAX_EXEC_LOG_CHARS)
            .orEmpty()

        val reviewPrompt = buildString {
            appendLine("## User Goal")
            appendLine(state.userPrompt.take(800))
            appendLine()
            appendLine("## Unified Diffs Modified in This Turn")
            appendLine(diffBundle.ifBlank { "(No textual diff available)" })
            if (lastExecOutput.isNotBlank()) {
                appendLine()
                appendLine("## Latest Verification / Execution Output")
                appendLine(lastExecOutput)
            }
            if (draftResponse.isNotBlank()) {
                appendLine()
                appendLine("## Actor Draft Final Response")
                appendLine(draftResponse.take(MAX_DRAFT_CHARS))
            }
            appendLine()
            append(
                """Review the diffs strictly for real bugs, logic errors, broken syntax, unhandled edge cases, or unfulfilled requirements from the User Goal.
Ignore cosmetic nitpicks. Return ONLY valid JSON:
{"approved": true|false, "severity": "NONE|MINOR|MAJOR", "issues": ["..."], "suggestedFix": "..."}"""
            )
        }

        val req = LlmRequest(
            messages = listOf(
                ChatMessage(
                    id = "critic-sys",
                    role = ChatRole.SYSTEM,
                    content = "You are a strict, read-only code & diff Critic inside an AI agent harness. Approve clean, correct changes immediately. Reject ONLY when there is a concrete defect, logic bug, regression, or missed requirement. Output ONLY valid JSON."
                ),
                ChatMessage(
                    id = "critic-usr",
                    role = ChatRole.USER,
                    content = reviewPrompt
                )
            ),
            tools = emptyList(),
            config = criticConfig.copy(
                temperature = 0f,
                maxTokens = minOf(criticConfig.maxTokens.coerceAtLeast(384), 640)
            ),
            requireJson = true
        )

        val modelLabel = criticConfig.modelName.ifBlank { criticConfig.providerType.label }
        return try {
            val resp = criticClient.generate(req)
            val totalTokens = (resp.promptTokens + resp.completionTokens).coerceAtLeast(0)
            val costUsd = HarnessDoctor.estimateTurnCostUsd(
                config = criticConfig,
                promptTokens = resp.promptTokens,
                completionTokens = resp.completionTokens,
                cachedReadTokens = resp.cachedTokens,
                cacheWriteTokens = resp.cacheWriteTokens
            )
            parseVerdictJson(resp.content, totalTokens, costUsd, modelLabel)
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            CriticVerdict(
                approved = true,
                criticModelLabel = modelLabel,
                skippedReason = "Critic failed open: ${err.message ?: err::class.java.simpleName}"
            )
        }
    }

    internal fun parseVerdictJson(
        raw: String,
        tokensUsed: Int,
        costUsd: Double,
        modelLabel: String
    ): CriticVerdict {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) {
            return CriticVerdict(
                approved = true,
                tokensUsed = tokensUsed,
                costUsd = costUsd,
                criticModelLabel = modelLabel,
                skippedReason = "Unparseable Critic response (fail-open)"
            )
        }
        val obj = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject }.getOrNull()
            ?: return CriticVerdict(
                approved = true,
                tokensUsed = tokensUsed,
                costUsd = costUsd,
                criticModelLabel = modelLabel,
                skippedReason = "Invalid Critic JSON (fail-open)"
            )

        val approved = obj["approved"]?.jsonPrimitive?.booleanOrNull ?: true
        val severity = obj["severity"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase().orEmpty()
            .ifBlank { if (approved) "NONE" else "MAJOR" }
        val issues = obj["issues"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .orEmpty()
        val suggestedFix = obj["suggestedFix"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        // If Critic set approved=false without listing any actionable issue or fix, fail open to avoid pointless loops
        val effectiveApproved = approved || (issues.isEmpty() && suggestedFix.isBlank()) || severity == "NONE"
        return CriticVerdict(
            approved = effectiveApproved,
            severity = severity,
            issues = issues,
            suggestedFix = suggestedFix,
            tokensUsed = tokensUsed,
            costUsd = costUsd,
            criticModelLabel = modelLabel
        )
    }
}
