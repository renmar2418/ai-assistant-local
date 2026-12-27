package com.localagent.app.core.llm

import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.CancellationException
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
 * - Uses [ProviderHealthTracker] keyed by `(profileId, modelName)` to skip cooling targets after HTTP 429 (`Retry-After`).
 * - Rotates cleanly through same-key fallback models, cross-provider healthy keys, and optional offline `.gguf`.
 * - In streaming mode, fails over cleanly before any visible tokens are emitted, honors `Retry-After` on last-resort
 *   retries, records health outcomes, and emits `onFailoverNotice` only once a healthy backup candidate actually responds.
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
            val isBackup = candidate.id != "primary" || idx > 0
            val start = System.currentTimeMillis()
            try {
                val rawResp = candidate.client.generate(request.copy(config = candidate.config))
                val resp = rawResp.copy(
                    runtimeInfo = (rawResp.runtimeInfo ?: ModelRuntimeInfo.fromConfig(candidate.config))
                        .copy(failoverActive = isBackup)
                )
                healthTracker?.recordSuccess(
                    profileKey = healthKey,
                    latencyMs = System.currentTimeMillis() - start,
                    estimatedTokens = resp.promptTokens + resp.completionTokens
                )
                if (isBackup) {
                    val reason = if (lastError != null) shortReason(lastError) else "cooldown skip"
                    onFailoverNotice("Switched to ${candidate.label} ($reason)")
                }
                return resp
            } catch (ce: CancellationException) {
                throw ce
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
                    val waitMs = computeRetryWaitMs(err.message)
                    delay(waitMs)
                    val retryStart = System.currentTimeMillis()
                    try {
                        val rawRetry = candidate.client.generate(request.copy(config = candidate.config))
                        val retryResp = rawRetry.copy(
                            runtimeInfo = (rawRetry.runtimeInfo ?: ModelRuntimeInfo.fromConfig(candidate.config))
                                .copy(failoverActive = isBackup)
                        )
                        healthTracker?.recordSuccess(
                            profileKey = healthKey,
                            latencyMs = System.currentTimeMillis() - retryStart,
                            estimatedTokens = retryResp.promptTokens + retryResp.completionTokens
                        )
                        if (isBackup) {
                            val reason = shortReason(err)
                            onFailoverNotice("Switched to ${candidate.label} ($reason)")
                        }
                        return retryResp
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (retryErr: Throwable) {
                        if (isRateLimitError(retryErr)) {
                            healthTracker?.recordRateLimit(healthKey, ProviderHealthTracker.parseRetryAfterSeconds(retryErr.message))
                        }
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
            val isBackup = candidate.id != "primary" || idx > 0
            val start = System.currentTimeMillis()
            var emittedAnyVisible = false
            var noticeEmitted = false
            var totalTokens = 0
            try {
                candidate.client.streamGenerate(request.copy(config = candidate.config)).collect { chunk ->
                    if (isBackup && !noticeEmitted) {
                        noticeEmitted = true
                        val reason = if (lastError != null) shortReason(lastError) else "cooldown skip"
                        onFailoverNotice("Failover -> ${candidate.label} ($reason)")
                    }
                    if (chunk.delta.isNotEmpty() || chunk.thinkingDelta.isNotEmpty() || chunk.toolCallDraftName != null) {
                        emittedAnyVisible = true
                    }
                    val patchedChunk = chunk.finalResponse?.let { fr ->
                        totalTokens = fr.promptTokens + fr.completionTokens
                        val patchedResp = fr.copy(
                            runtimeInfo = (fr.runtimeInfo ?: ModelRuntimeInfo.fromConfig(candidate.config))
                                .copy(failoverActive = isBackup)
                        )
                        chunk.copy(finalResponse = patchedResp)
                    } ?: chunk
                    emit(patchedChunk)
                }
                healthTracker?.recordSuccess(healthKey, System.currentTimeMillis() - start, totalTokens)
                return@flow
            } catch (ce: CancellationException) {
                throw ce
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
                    val waitMs = computeRetryWaitMs(err.message)
                    delay(waitMs)
                    val retryStart = System.currentTimeMillis()
                    var retryTokens = 0
                    var retryNoticeEmitted = noticeEmitted
                    try {
                        candidate.client.streamGenerate(request.copy(config = candidate.config)).collect { chunk ->
                            if (isBackup && !retryNoticeEmitted) {
                                retryNoticeEmitted = true
                                onFailoverNotice("Failover -> ${candidate.label} (${shortReason(err)})")
                            }
                            val patchedChunk = chunk.finalResponse?.let { fr ->
                                retryTokens = fr.promptTokens + fr.completionTokens
                                val patchedResp = fr.copy(
                                    runtimeInfo = (fr.runtimeInfo ?: ModelRuntimeInfo.fromConfig(candidate.config))
                                        .copy(failoverActive = isBackup)
                                )
                                chunk.copy(finalResponse = patchedResp)
                            } ?: chunk
                            emit(patchedChunk)
                        }
                        healthTracker?.recordSuccess(healthKey, System.currentTimeMillis() - retryStart, retryTokens)
                        return@flow
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (retryErr: Throwable) {
                        if (isRateLimitError(retryErr)) {
                            healthTracker?.recordRateLimit(healthKey, ProviderHealthTracker.parseRetryAfterSeconds(retryErr.message))
                        }
                        throw retryErr
                    }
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
        // Prefer healthy (non-cooling) targets ahead of rate-limited (profileId, modelName) pairs!
        val healthy = combined.filterNot { tracker.isCoolingDown(tracker.keyFor(it.config)) }
        val cooling = combined.filter { tracker.isCoolingDown(tracker.keyFor(it.config)) }
        return if (healthy.isNotEmpty()) healthy + cooling else combined
    }

    private fun computeRetryWaitMs(errorMessage: String?): Long {
        val explicitSec = ProviderHealthTracker.parseExplicitRetryAfterSeconds(errorMessage)
        return if (explicitSec != null) {
            explicitSec.coerceIn(1L, 30L) * 1000L
        } else {
            1200L
        }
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
