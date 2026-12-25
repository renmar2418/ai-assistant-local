package com.localagent.app.core.llm

import java.io.File

@kotlinx.serialization.Serializable
enum class PerformancePreset(
    val label: String,
    val contextLength: Int,
    val maxTokens: Int,
    val description: String
) {
    FAST(
        label = "Fast",
        contextLength = 2048,
        maxTokens = 512,
        description = "Fastest replies & lowest RAM (2048 ctx, 512 max tokens)"
    ),
    BALANCED(
        label = "Balanced",
        contextLength = 2048,
        maxTokens = 768,
        description = "Recommended for phones (2048 ctx, 768 max tokens, Q8 KV + Flash Attn)"
    ),
    QUALITY(
        label = "Quality",
        contextLength = 4096,
        maxTokens = 1024,
        description = "Longer memory for big docs/coding (4096 ctx, 1024 max tokens)"
    )
}

data class CpuTopology(
    val totalCores: Int,
    val performanceCores: Int,
    val recommendedDecodeThreads: Int,
    val recommendedPrefillThreads: Int
)

/**
 * Pure Kotlin big.LITTLE CPU topology detector for Android phones.
 * Separates decode threads (big/prime cores to avoid little-core contention)
 * from prefill threads (all cores minus 1 to keep Android UI responsive).
 */
object DevicePerfTuner {

    fun computeTopologyFromFrequencies(maxFreqsKhz: List<Long>, fallbackCores: Int): CpuTopology {
        val valid = maxFreqsKhz.filter { it > 0L }
        if (valid.isEmpty()) {
            val total = fallbackCores.coerceAtLeast(2)
            val perfCores = (total / 2).coerceIn(2, 6)
            val prefill = (total - 1).coerceIn(perfCores, 8)
            return CpuTopology(
                totalCores = total,
                performanceCores = perfCores,
                recommendedDecodeThreads = perfCores,
                recommendedPrefillThreads = prefill
            )
        }

        val total = valid.size.coerceAtLeast(2)
        val distinctFreqs = valid.distinct()
        val perfCores = if (distinctFreqs.size > 1) {
            val maxFreq = valid.maxOrNull() ?: 0L
            val threshold = (maxFreq * 0.80).toLong()
            valid.count { it >= threshold }.coerceAtLeast(1)
        } else {
            (total / 2).coerceIn(2, 6)
        }
        val decodeThreads = perfCores.coerceIn(2, 6)
        val prefillThreads = (total - 1).coerceIn(decodeThreads, 8)
        return CpuTopology(
            totalCores = total,
            performanceCores = perfCores,
            recommendedDecodeThreads = decodeThreads,
            recommendedPrefillThreads = prefillThreads
        )
    }

    fun detectAndroidCpuTopology(): CpuTopology {
        val fallback = runCatching { Runtime.getRuntime().availableProcessors() }.getOrDefault(8)
        val freqs = runCatching {
            val cpuDir = File("/sys/devices/system/cpu")
            val dirs = cpuDir.listFiles { f -> f.isDirectory && f.name.matches(Regex("cpu\\d+")) }
                ?.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: 0 }
                .orEmpty()
            dirs.mapNotNull { dir ->
                val freqFile = File(dir, "cpufreq/cpuinfo_max_freq")
                if (freqFile.canRead()) {
                    freqFile.readText().trim().toLongOrNull()
                } else null
            }
        }.getOrDefault(emptyList())
        return computeTopologyFromFrequencies(freqs, fallback)
    }
}
