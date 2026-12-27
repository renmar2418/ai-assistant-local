package com.localagent.app.core.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * JNI bridge to native liblocalagent_llama.so (compiled from app/src/main/cpp/llama_jni.cpp).
 * Uses raw UTF-8 byte arrays to avoid Android ART Modified UTF-8 crashes on split multi-byte BPE tokens.
 * Status queries (`isModelLoaded`, `loadedPath`, `loadedLoraPath`) read lock-free `@Volatile` mirrors
 * so Main-thread UI refreshes never block on native `g_mutex` during inference (zero ANRs).
 */
object LlamaCppBridge {
    private var libraryLoaded = false
    var loadError: String? = null
        private set

    @Volatile
    private var cachedLoadedPath: String = ""

    @Volatile
    private var cachedLoraPath: String = ""

    @Volatile
    private var cachedBackendCompiled: Boolean? = null

    init {
        try {
            System.loadLibrary("localagent_llama")
            libraryLoaded = true
        } catch (t: Throwable) {
            libraryLoaded = false
            loadError = t.message ?: t::class.java.simpleName
        }
    }

    data class RamBreakdownMb(
        val modelMb: Long,
        val kvCacheMb: Long,
        val overheadMb: Long,
        val totalMb: Long
    )

    data class LocalBenchmarkResult(
        val modelName: String,
        val prefillTokens: Int = 0,
        val prefillMs: Long = 0L,
        val prefillTps: Double = 0.0,
        val genTokens: Int = 0,
        val decodeMs: Long = 0L,
        val decodeTps: Double = 0.0,
        val kvMode: String = "",
        val totalMs: Long = 0L,
        val error: String? = null
    ) {
        val success: Boolean get() = error == null && genTokens > 0
    }

    fun isLibraryLoaded(): Boolean = libraryLoaded

    interface ByteTokenCallback {
        fun onTokenBytes(bytes: ByteArray)
    }

    external fun nativeIsBackendCompiled(): Boolean
    external fun nativeIsLoaded(): Boolean
    external fun nativeLoadedPath(): String
    external fun nativeLoadedLoraPath(): String
    external fun nativeLastCacheStats(): String
    external fun nativeLoadModel(modelPath: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int): Boolean
    external fun nativeApplyLora(loraPath: String, scale: Float): Boolean
    external fun nativeClearLora()
    external fun nativeUnloadModel()
    external fun nativeCancel()
    external fun nativeApplyChatTemplate(
        roles: Array<String>,
        contents: Array<String>,
        addAssistant: Boolean
    ): ByteArray

    external fun nativeGenerateBytes(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        usePromptCache: Boolean,
        grammarStr: String?,
        pinnedPrefixChars: Int,
        callback: ByteTokenCallback?
    ): ByteArray

    fun applyChatTemplate(
        roles: Array<String>,
        contents: Array<String>,
        addAssistant: Boolean = true
    ): String? =
        if (libraryLoaded) runCatching {
            val bytes = nativeApplyChatTemplate(roles, contents, addAssistant)
            if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8).takeIf { it.isNotBlank() }
        }.getOrNull() else null

    fun isBackendCompiled(): Boolean {
        if (!libraryLoaded) return false
        cachedBackendCompiled?.let { return it }
        return runCatching { nativeIsBackendCompiled() }.getOrDefault(false).also {
            cachedBackendCompiled = it
        }
    }

    fun isModelLoaded(): Boolean = libraryLoaded && cachedLoadedPath.isNotEmpty()
    fun loadedPath(): String = cachedLoadedPath
    fun loadedLoraPath(): String = cachedLoraPath

    fun lastCacheStats(): String =
        if (libraryLoaded && cachedLoadedPath.isNotEmpty()) {
            runCatching { nativeLastCacheStats() }.getOrDefault("cached=0,prefill=0")
        } else {
            "cached=0,prefill=0"
        }

    fun loadModel(modelPath: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int = nThreads): Boolean {
        if (!libraryLoaded) return false
        val ok = runCatching { nativeLoadModel(modelPath, nCtx, nThreads, nThreadsBatch) }.getOrDefault(false)
        if (ok) {
            cachedLoadedPath = modelPath
            cachedLoraPath = ""
        } else {
            cachedLoadedPath = ""
            cachedLoraPath = ""
        }
        return ok
    }

    fun applyLora(loraPath: String, scale: Float): Boolean {
        if (!libraryLoaded) return false
        val ok = runCatching { nativeApplyLora(loraPath, scale) }.getOrDefault(false)
        cachedLoraPath = if (ok) loraPath else ""
        return ok
    }

    fun clearLora() {
        if (libraryLoaded) {
            runCatching { nativeClearLora() }
        }
        cachedLoraPath = ""
    }

    fun unloadModel() {
        if (libraryLoaded) {
            runCatching { nativeUnloadModel() }
        }
        cachedLoadedPath = ""
        cachedLoraPath = ""
    }

    fun cancel() {
        if (libraryLoaded) runCatching { nativeCancel() }
    }

    /**
     * Estimates peak runtime RAM breakdown (MB) for loading a local GGUF file at the given context window.
     */
    fun estimateGgufRamBreakdown(
        modelFileBytes: Long,
        nCtx: Int = 2048,
        quantKv: Boolean = true
    ): RamBreakdownMb {
        if (modelFileBytes <= 0L) return RamBreakdownMb(0L, 0L, 0L, 0L)
        val modelMb = ((modelFileBytes + (1024L * 1024L) - 1L) / (1024L * 1024L)).coerceAtLeast(1L)
        val sizeGb = (modelFileBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)).coerceIn(0.5, 16.0)
        val kvPer1kMb = (if (quantKv) 24.0 else 48.0) * sqrt(sizeGb)
        val kvCacheMb = ((nCtx.coerceIn(512, 16384) / 1024.0) * kvPer1kMb).toLong().coerceAtLeast(16L)
        val overheadMb = (220L + (modelMb / 16L)).coerceIn(220L, 640L)
        return RamBreakdownMb(
            modelMb = modelMb,
            kvCacheMb = kvCacheMb,
            overheadMb = overheadMb,
            totalMb = modelMb + kvCacheMb + overheadMb
        )
    }

    /**
     * Estimates total runtime RAM (MB) needed for a local GGUF file at context window [nCtx].
     */
    fun estimateGgufRamMb(
        modelFileBytes: Long,
        nCtx: Int = 2048,
        quantKv: Boolean = true
    ): Long = estimateGgufRamBreakdown(modelFileBytes, nCtx, quantKv).totalMb

    /**
     * Runs a short deterministic prefill + decode micro-benchmark against the currently loaded GGUF model.
     */
    suspend fun benchmarkActiveModel(maxGenTokens: Int = 24): LocalBenchmarkResult = withContext(Dispatchers.Default) {
        val activeName = cachedLoadedPath.substringAfterLast('/').ifBlank { "No model loaded" }
        if (!libraryLoaded) {
            return@withContext LocalBenchmarkResult(activeName, error = "Native library not loaded: ${loadError ?: "unknown"}")
        }
        if (!isBackendCompiled()) {
            return@withContext LocalBenchmarkResult(activeName, error = "Native llama.cpp backend is not compiled (HAVE_LLAMA_CPP=0).")
        }
        if (!isModelLoaded()) {
            return@withContext LocalBenchmarkResult(activeName, error = "Load a local .gguf model first before running benchmark.")
        }

        val benchPrompt = buildString {
            append("You are running an offline mobile inference speed test. ")
            append("Briefly explain in two short sentences why quantized GGUF models with Flash Attention and Q8 KV cache ")
            append("run efficiently on ARM64 Android phones without internet access.")
        }
        val genTarget = maxGenTokens.coerceIn(8, 64)
        val startMs = System.currentTimeMillis()
        val rawBytes = runCatching {
            nativeGenerateBytes(
                prompt = benchPrompt,
                maxTokens = genTarget,
                temperature = 0.0f,
                usePromptCache = false,
                grammarStr = null,
                pinnedPrefixChars = 0,
                callback = null
            )
        }.getOrElse { err ->
            return@withContext LocalBenchmarkResult(
                modelName = activeName,
                totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                error = err.message ?: "Benchmark failed"
            )
        }
        val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val rawText = String(rawBytes, Charsets.UTF_8)
        if (rawText.startsWith("ERROR:")) {
            return@withContext LocalBenchmarkResult(activeName, totalMs = totalMs, error = rawText)
        }
        val perf = LlamaCppClient.parsePerfStats(lastCacheStats())
        val prefillTps = if (perf.prefillMs > 0L && perf.prefillTokens > 0) {
            perf.prefillTokens * 1000.0 / perf.prefillMs.toDouble()
        } else 0.0
        LocalBenchmarkResult(
            modelName = activeName,
            prefillTokens = perf.prefillTokens,
            prefillMs = perf.prefillMs,
            prefillTps = prefillTps,
            genTokens = perf.genTokens,
            decodeMs = perf.genMs,
            decodeTps = perf.tokensPerSec,
            kvMode = perf.kvMode,
            totalMs = totalMs
        )
    }
}
