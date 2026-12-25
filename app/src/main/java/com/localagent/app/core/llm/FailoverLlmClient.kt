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
 * Smart Auto-Failover LLM Client:
 * - Rotates through configured free cloud providers automatically when hitting HTTP 429 (rate limit),
 *   HTTP 5xx, or network/timeout errors.
 * - Optionally falls back to a loaded on-device local `.gguf` model when offline.
 * - In streaming mode, fails over cleanly before any visible tokens are emitted so responses never splice.
 */
class FailoverLlmClient(
    private val primaryClient: LlmClient,
    private val fallbackCandidatesProvider: () -> List<FailoverCandidate>,
    private val autoFailoverEnabled: () -> Boolean = { true },
    private val onFailoverNotice: (String) -> Unit = {}
) : LlmClient {
    override val providerType: ModelProviderType get() = primaryClient.providerType

    override suspend fun generate(request: LlmRequest): LlmResponse {
        val chain = buildCandidateChain(request.config)
        var lastError: Throwable? = null

        for ((idx, candidate) in chain.withIndex()) {
            try {
                val resp = candidate.client.generate(request.copy(config = candidate.config))
                if (idx > 0) {
                    onFailoverNotice("Switched to ${candidate.label} (${shortReason(lastError)})")
                }
                return resp
            } catch (err: Throwable) {
                lastError = err
                val canRotate = autoFailoverEnabled() && idx < chain.lastIndex && isFailoverWorthy(err)
                if (canRotate) {
                    continue
                }
                if (idx == chain.lastIndex && isRateLimitError(err)) {
                    // Single respectful retry on final provider if rate-limited
                    delay(1200L)
                    try {
                        return candidate.client.generate(request.copy(config = candidate.config))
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
            var emittedAnyVisible = false
            try {
                if (idx > 0) {
                    onFailoverNotice("Failover -> ${candidate.label} (${shortReason(lastError)})")
                }
                candidate.client.streamGenerate(request.copy(config = candidate.config)).collect { chunk ->
                    if (chunk.delta.isNotEmpty() || chunk.thinkingDelta.isNotEmpty() || chunk.toolCallDraftName != null) {
                        emittedAnyVisible = true
                    }
                    emit(chunk)
                }
                return@flow
            } catch (err: Throwable) {
                lastError = err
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
                it.config.modelName == primaryConfig.modelName
        }
        return listOf(primary) + extras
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
