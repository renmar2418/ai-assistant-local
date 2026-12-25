package com.localagent.app.core.llm

/**
 * JNI bridge to native liblocalagent_llama.so (compiled from app/src/main/cpp/llama_jni.cpp).
 * Uses raw UTF-8 byte arrays to avoid Android ART Modified UTF-8 crashes on split multi-byte BPE tokens.
 */
object LlamaCppBridge {
    private var libraryLoaded = false
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("localagent_llama")
            libraryLoaded = true
        } catch (t: Throwable) {
            libraryLoaded = false
            loadError = t.message ?: t::class.java.simpleName
        }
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
    ): String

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
            nativeApplyChatTemplate(roles, contents, addAssistant).takeIf { it.isNotBlank() }
        }.getOrNull() else null

    fun isBackendCompiled(): Boolean = if (libraryLoaded) runCatching { nativeIsBackendCompiled() }.getOrDefault(false) else false
    fun isModelLoaded(): Boolean = if (libraryLoaded) runCatching { nativeIsLoaded() }.getOrDefault(false) else false
    fun loadedPath(): String = if (libraryLoaded) runCatching { nativeLoadedPath() }.getOrDefault("") else ""
    fun loadedLoraPath(): String = if (libraryLoaded) runCatching { nativeLoadedLoraPath() }.getOrDefault("") else ""
    fun lastCacheStats(): String = if (libraryLoaded) runCatching { nativeLastCacheStats() }.getOrDefault("cached=0,prefill=0") else "cached=0,prefill=0"
    fun loadModel(modelPath: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int = nThreads): Boolean =
        if (libraryLoaded) runCatching { nativeLoadModel(modelPath, nCtx, nThreads, nThreadsBatch) }.getOrDefault(false) else false
    fun applyLora(loraPath: String, scale: Float): Boolean =
        if (libraryLoaded) runCatching { nativeApplyLora(loraPath, scale) }.getOrDefault(false) else false
    fun clearLora() { if (libraryLoaded) runCatching { nativeClearLora() } }
    fun unloadModel() { if (libraryLoaded) runCatching { nativeUnloadModel() } }
    fun cancel() { if (libraryLoaded) runCatching { nativeCancel() } }
}
