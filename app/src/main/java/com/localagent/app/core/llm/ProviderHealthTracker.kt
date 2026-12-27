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
 * API Key & Model Efficiency / Quota Health Tracker:
 * - Keys cooldowns by `(profileId, modelName)` (`"$profileId::$modelName"`) so a 429 on one
 *   `:free` model does NOT block same-key fallbacks like `openrouter/free`.
 * - Preserves backward-compatible bare `profileId` queries (`isCoolingDown(profileId)`,
 *   `remainingCooldownSec(profileId)`, `statsFor(profileId)`, `snapshot()[profileId]`) by
 *   aggregating across all `"$profileId::*"` model entries when no exact bare entry exists.
 * - Honors `Retry-After` headers (default 60s cooldown) so FailoverLlmClient skips cooling targets
 *   immediately instead of wasting latency re-hitting rate-limited endpoints.
 */
class ProviderHealthTracker(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val statsMap = ConcurrentHashMap<String, ProviderHealthStats>()

    fun profileIdFor(config: LlmConfig): String =
        config.activeCloudProfileId.ifBlank {
            config.activeCloudPresetId.ifBlank {
                config.baseUrl.ifBlank { config.providerType.name }
            }
        }

    fun keyFor(config: LlmConfig): String {
        val profileId = profileIdFor(config)
        val model = config.modelName.trim()
        return if (model.isNotBlank()) "$profileId$KEY_SEP$model" else profileId
    }

    fun keyFor(profileId: String, modelName: String? = null): String {
        val p = profileId.trim()
        val m = modelName?.trim().orEmpty()
        return if (m.isNotBlank() && !p.contains(KEY_SEP)) "$p$KEY_SEP$m" else p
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

    fun recordSuccess(profileId: String, modelName: String, latencyMs: Long, estimatedTokens: Int = 0) =
        recordSuccess(keyFor(profileId, modelName), latencyMs, estimatedTokens)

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

    fun recordRateLimit(profileId: String, modelName: String, retryAfterSec: Long = 60L) =
        recordRateLimit(keyFor(profileId, modelName), retryAfterSec)

    fun isCoolingDown(profileKey: String): Boolean {
        val now = clock()
        if (profileKey.contains(KEY_SEP)) {
            if (statsMap[profileKey]?.isCoolingDown(now) == true) return true
            val parentKey = profileKey.substringBefore(KEY_SEP)
            return statsMap[parentKey]?.isCoolingDown(now) == true
        }
        if (statsMap[profileKey]?.isCoolingDown(now) == true) return true
        val prefix = "$profileKey$KEY_SEP"
        return statsMap.entries.any { it.key.startsWith(prefix) && it.value.isCoolingDown(now) }
    }

    fun isCoolingDown(profileId: String, modelName: String): Boolean =
        isCoolingDown(keyFor(profileId, modelName))

    fun remainingCooldownSec(profileKey: String): Long {
        val now = clock()
        if (profileKey.contains(KEY_SEP)) {
            val exact = statsMap[profileKey]?.cooldownRemainingSec(now) ?: 0L
            val parent = statsMap[profileKey.substringBefore(KEY_SEP)]?.cooldownRemainingSec(now) ?: 0L
            return maxOf(exact, parent)
        }
        val exact = statsMap[profileKey]?.cooldownRemainingSec(now) ?: 0L
        val prefix = "$profileKey$KEY_SEP"
        val childMax = statsMap.entries
            .filter { it.key.startsWith(prefix) }
            .maxOfOrNull { it.value.cooldownRemainingSec(now) } ?: 0L
        return maxOf(exact, childMax)
    }

    fun remainingCooldownSec(profileId: String, modelName: String): Long =
        remainingCooldownSec(keyFor(profileId, modelName))

    fun statsFor(profileKey: String): ProviderHealthStats {
        statsMap[profileKey]?.let { return it }
        if (!profileKey.contains(KEY_SEP)) {
            val prefix = "$profileKey$KEY_SEP"
            val children = statsMap.entries.filter { it.key.startsWith(prefix) }.map { it.value }
            if (children.isNotEmpty()) {
                return aggregateStats(profileKey, children)
            }
        }
        return ProviderHealthStats(profileKey)
    }

    fun statsFor(profileId: String, modelName: String): ProviderHealthStats =
        statsFor(keyFor(profileId, modelName))

    fun snapshot(): Map<String, ProviderHealthStats> {
        val out = LinkedHashMap<String, ProviderHealthStats>(statsMap.size * 2)
        val byProfile = LinkedHashMap<String, MutableList<ProviderHealthStats>>()
        for ((k, v) in statsMap) {
            out[k] = v
            if (k.contains(KEY_SEP)) {
                val p = k.substringBefore(KEY_SEP)
                byProfile.getOrPut(p) { mutableListOf() }.add(v)
            }
        }
        for ((profileId, children) in byProfile) {
            if (profileId !in out) {
                out[profileId] = aggregateStats(profileId, children)
            }
        }
        return out
    }

    private fun aggregateStats(profileKey: String, entries: List<ProviderHealthStats>): ProviderHealthStats {
        var totalReq = 0
        var rateHits = 0
        var estTokens = 0L
        var weightedLatencySum = 0L
        var maxCooldownUntil = 0L
        for (e in entries) {
            totalReq += e.totalRequests
            rateHits += e.rateLimitHits
            estTokens += e.estimatedTokens
            weightedLatencySum += e.avgLatencyMs * e.totalRequests.coerceAtLeast(0)
            if (e.cooldownUntilMs > maxCooldownUntil) maxCooldownUntil = e.cooldownUntilMs
        }
        val avgLat = if (totalReq > 0) weightedLatencySum / totalReq else 0L
        return ProviderHealthStats(
            profileKey = profileKey,
            totalRequests = totalReq,
            rateLimitHits = rateHits,
            avgLatencyMs = avgLat,
            estimatedTokens = estTokens,
            cooldownUntilMs = maxCooldownUntil
        )
    }

    fun clear() {
        statsMap.clear()
    }

    companion object {
        const val KEY_SEP = "::"
        private val RETRY_AFTER_MARKER = Regex("retry-after[:=\\s]+(\\d+)", RegexOption.IGNORE_CASE)

        fun parseExplicitRetryAfterSeconds(errorMessage: String?): Long? {
            if (errorMessage.isNullOrBlank()) return null
            val match = RETRY_AFTER_MARKER.find(errorMessage) ?: return null
            return match.groupValues.getOrNull(1)?.toLongOrNull()?.coerceIn(1L, 600L)
        }

        fun parseRetryAfterSeconds(errorMessage: String?, defaultSec: Long = 60L): Long {
            val parsed = parseExplicitRetryAfterSeconds(errorMessage)
            return parsed?.coerceIn(5L, 600L) ?: defaultSec
        }
    }
}
