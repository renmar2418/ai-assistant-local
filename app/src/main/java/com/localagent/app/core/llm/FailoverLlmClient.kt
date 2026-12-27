package com.localagent.app.core.llm

import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

data class FailoverCandidate(
    val id: String,
    val label: String,
    val client: LlmClient,
    val config: LlmConfig
)

/**
 * Smart Health-Aware Auto-Failover LLM Client:
 * - Uses [ProviderHealthTracker] to skip keys currently cooling down after HTTP 429 (`Retry-After`).
 * - Rotates cleanly through same-key fallback models, cross-provider healthy keys, and optional offline `.gguf`.
 * - In streaming mode, fails over cleanly before any visible tokens are emitted so responses never splice.
 */
class FailoverLlmClient(
    private val primaryClient: LlmClient,
    private val fallbackCandidatesProvider: () -> List<FailoverCandidate>,
    private val autoFailoverEnabled: () -> Boolean = { true },
    private val healthTracker: ProviderHealthTracker? = null,
    private val onFailoverNotice: (String) -> Unit = {}
) : LlmClient {
    override val providerType: ModelProviderType get() = primaryClient.providerType

    override suspend fun generate(request: LlmRequest): LlmResponse {
        val chain = buildCandidateChain(request.config)
        var lastError: Throwable? = null

        for ((idx, candidate) in chain.withIndex()) {
            val healthKey = healthTracker?.keyFor(candidate.config).orEmpty()
            val start = System.currentTimeMillis()
            try {
                val resp = candidate.client.generate(request.copy(config = candidate.config))
                healthTracker?.recordSuccess(
                    profileKey = healthKey,
                    latencyMs = System.currentTimeMillis() - start,
                    estimatedTokens = resp.promptTokens + resp.completionTokens
                )
                if (idx > 0) {
                    val reason = if (lastError != null) shortReason(lastError) else "cooldown skip"
                    onFailoverNotice("Switched to ${candidate.label} ($reason)")
                }
                return resp
            } catch (err: Throwable) {
                lastError = err
                if (isRateLimitError(err)) {
                    val retrySec = ProviderHealthTracker.parseRetryAfterSeconds(err.message)
                    healthTracker?.recordRateLimit(healthKey, retrySec)
                }
                val canRotate = autoFailoverEnabled() && idx < chain.lastIndex && isFailoverWorthy(err)
                if (canRotate) {
                    continue
                }
                if (idx == chain.lastIndex && isRateLimitError(err)) {
                    delay(1200L)
                    try {
                        val retryResp = candidate.client.generate(request.copy(config = candidate.config))
                        healthTracker?.recordSuccess(healthKey, System.currentTimeMillis() - start, retryResp.promptTokens + retryResp.completionTokens)
                        return retryResp
                    } catch (retryErr: Throwable) {
                        throw retryErr
                    }
                }
                throw err
            }
        }
        throw lastError ?: IllegalStateException("All LLM providers failed.")
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = flow {
        val chain = buildCandidateChain(request.config)
        var lastError: Throwable? = null

        for ((idx, candidate) in chain.withIndex()) {
            val healthKey = healthTracker?.keyFor(candidate.config).orEmpty()
            val start = System.currentTimeMillis()
            var emittedAnyVisible = false
            var totalTokens = 0
            try {
                if (idx > 0) {
                    val reason = if (lastError != null) shortReason(lastError) else "cooldown skip"
                    onFailoverNotice("Failover -> ${candidate.label} ($reason)")
                }
                candidate.client.streamGenerate(request.copy(config = candidate.config)).collect { chunk ->
                    if (chunk.delta.isNotEmpty() || chunk.thinkingDelta.isNotEmpty() || chunk.toolCallDraftName != null) {
                        emittedAnyVisible = true
                    }
                    chunk.finalResponse?.let { fr ->
                        totalTokens = fr.promptTokens + fr.completionTokens
                    }
                    emit(chunk)
                }
                healthTracker?.recordSuccess(healthKey, System.currentTimeMillis() - start, totalTokens)
                return@flow
            } catch (err: Throwable) {
                lastError = err
                if (isRateLimitError(err)) {
                    val retrySec = ProviderHealthTracker.parseRetryAfterSeconds(err.message)
                    healthTracker?.recordRateLimit(healthKey, retrySec)
                }
                val canRotate = !emittedAnyVisible && autoFailoverEnabled() && idx < chain.lastIndex && isFailoverWorthy(err)
                if (canRotate) {
                    continue
                }
                if (!emittedAnyVisible && idx == chain.lastIndex && isRateLimitError(err)) {
                    delay(1200L)
                    candidate.client.streamGenerate(request.copy(config = candidate.config)).collect { emit(it) }
                    return@flow
                }
                throw err
            }
        }
        throw lastError ?: IllegalStateException("All LLM providers failed.")
    }

    private fun buildCandidateChain(primaryConfig: LlmConfig): List<FailoverCandidate> {
        val primaryLabel = primaryConfig.modelName.ifBlank { primaryConfig.providerType.label }
        val primary = FailoverCandidate("primary", primaryLabel, primaryClient, primaryConfig)
        if (!autoFailoverEnabled()) return listOf(primary)
        val extras = fallbackCandidatesProvider().filterNot {
            it.config.providerType == primaryConfig.providerType &&
                it.config.baseUrl.equals(primaryConfig.baseUrl, ignoreCase = true) &&
                it.config.modelName == primaryConfig.modelName &&
                it.config.apiKey == primaryConfig.apiKey
        }
        val combined = listOf(primary) + extras
        val tracker = healthTracker ?: return combined
        // Prefer healthy (non-cooling) providers ahead of rate-limited keys!
        val healthy = combined.filterNot { tracker.isCoolingDown(tracker.keyFor(it.config)) }
        val cooling = combined.filter { tracker.isCoolingDown(tracker.keyFor(it.config)) }
        return if (healthy.isNotEmpty()) healthy + cooling else combined
    }

    companion object {
        fun isRateLimitError(err: Throwable?): Boolean {
            val msg = err?.message.orEmpty().lowercase()
            return msg.contains("http 429") || msg.contains("rate limit") || msg.contains("quota") || msg.contains("too many requests")
        }

        fun isFailoverWorthy(err: Throwable?): Boolean {
            if (err == null) return false
            if (err is IOException) return true
            val msg = err.message.orEmpty().lowercase()
            return isRateLimitError(err) ||
                OpenAiCompatibleClient.isToolUnsupportedBody(msg) ||
                msg.contains("http 404") ||
                msg.contains("provider returned error") ||
                msg.contains("model not found") ||
                msg.contains("http 500") ||
                msg.contains("http 502") ||
                msg.contains("http 503") ||
                msg.contains("http 504") ||
                msg.contains("http 401") ||
                msg.contains("http 403") ||
                msg.contains("overloaded") ||
                msg.contains("timed out") ||
                msg.contains("timeout") ||
                msg.contains("unable to resolve host") ||
                msg.contains("failed to connect") ||
                msg.contains("connection refused")
        }

        private fun shortReason(err: Throwable?): String {
            val msg = err?.message.orEmpty()
            return when {
                isRateLimitError(err) -> "rate limit 429"
                msg.contains("HTTP 404", ignoreCase = true) || msg.contains("Provider returned error", ignoreCase = true) -> "upstream 404/unavailable"
                msg.contains("HTTP 5", ignoreCase = true) -> "server 5xx"
                err is IOException || msg.contains("resolve host", ignoreCase = true) || msg.contains("connect", ignoreCase = true) -> "offline/network"
                else -> "primary error"
            }
        }
    }
}
