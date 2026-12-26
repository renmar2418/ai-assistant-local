package com.localagent.app.core.llm

import java.util.concurrent.ConcurrentHashMap

data class ProviderHealthStats(
    val profileKey: String,
    val totalRequests: Int = 0,
    val rateLimitHits: Int = 0,
    val avgLatencyMs: Long = 0L,
    val estimatedTokens: Long = 0L,
    val cooldownUntilMs: Long = 0L
) {
    fun cooldownRemainingSec(nowMs: Long = System.currentTimeMillis()): Long =
        ((cooldownUntilMs - nowMs) / 1000L).coerceAtLeast(0L)

    fun isCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean =
        cooldownUntilMs > nowMs
}

/**
 * API Key Efficiency & Quota Health Tracker:
 * - Tracks per-key latency, request count, token usage, and HTTP 429 rate-limit hits.
 * - Honors `Retry-After` headers (default 60s cooldown) so FailoverLlmClient skips cooling keys
 *   immediately instead of wasting latency re-hitting rate-limited endpoints.
 */
class ProviderHealthTracker(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val statsMap = ConcurrentHashMap<String, ProviderHealthStats>()

    fun keyFor(config: LlmConfig): String =
        config.activeCloudProfileId.ifBlank {
            config.activeCloudPresetId.ifBlank {
                config.baseUrl.ifBlank { config.providerType.name }
            }
        }

    fun recordSuccess(profileKey: String, latencyMs: Long, estimatedTokens: Int = 0) {
        if (profileKey.isBlank()) return
        statsMap.compute(profileKey) { _, cur ->
            val prev = cur ?: ProviderHealthStats(profileKey)
            val nextReq = prev.totalRequests + 1
            val nextAvg = if (prev.totalRequests == 0) {
                latencyMs.coerceAtLeast(0L)
            } else {
                ((prev.avgLatencyMs * prev.totalRequests) + latencyMs.coerceAtLeast(0L)) / nextReq
            }
            prev.copy(
                totalRequests = nextReq,
                avgLatencyMs = nextAvg,
                estimatedTokens = prev.estimatedTokens + estimatedTokens.coerceAtLeast(0),
                cooldownUntilMs = 0L
            )
        }
    }

    fun recordRateLimit(profileKey: String, retryAfterSec: Long = 60L) {
        if (profileKey.isBlank()) return
        val safeSec = retryAfterSec.coerceIn(10L, 600L)
        val until = clock() + safeSec * 1000L
        statsMap.compute(profileKey) { _, cur ->
            val prev = cur ?: ProviderHealthStats(profileKey)
            prev.copy(
                totalRequests = prev.totalRequests + 1,
                rateLimitHits = prev.rateLimitHits + 1,
                cooldownUntilMs = maxOf(prev.cooldownUntilMs, until)
            )
        }
    }

    fun isCoolingDown(profileKey: String): Boolean {
        val st = statsMap[profileKey] ?: return false
        return st.isCoolingDown(clock())
    }

    fun remainingCooldownSec(profileKey: String): Long {
        val st = statsMap[profileKey] ?: return 0L
        return st.cooldownRemainingSec(clock())
    }

    fun statsFor(profileKey: String): ProviderHealthStats =
        statsMap[profileKey] ?: ProviderHealthStats(profileKey)

    fun snapshot(): Map<String, ProviderHealthStats> = statsMap.toMap()

    fun clear() {
        statsMap.clear()
    }

    companion object {
        private val RETRY_AFTER_MARKER = Regex("retry-after[:=\\s]+(\\d+)", RegexOption.IGNORE_CASE)

        fun parseRetryAfterSeconds(errorMessage: String?, defaultSec: Long = 60L): Long {
            if (errorMessage.isNullOrBlank()) return defaultSec
            val match = RETRY_AFTER_MARKER.find(errorMessage)
            val parsed = match?.groupValues?.getOrNull(1)?.toLongOrNull()
            return parsed?.coerceIn(5L, 600L) ?: defaultSec
        }
    }
}
