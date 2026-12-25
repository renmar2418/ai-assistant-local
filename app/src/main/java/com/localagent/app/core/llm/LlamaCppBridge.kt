package com.localagent.app.core.llm

/**
 * JNI bridge to native liblocalagent_llama.so (compiled from app/src/main/cpp/llama_jni.cpp).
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

    interface TokenCallback {
        fun onToken(piece: String)
    }

    external fun nativeIsBackendCompiled(): Boolean
    external fun nativeIsLoaded(): Boolean
    external fun nativeLoadedPath(): String
    external fun nativeLoadModel(modelPath: String, nCtx: Int, nThreads: Int): Boolean
    external fun nativeUnloadModel()
    external fun nativeCancel()
    external fun nativeGenerate(prompt: String, maxTokens: Int, temperature: Float, callback: TokenCallback?): String

    fun isBackendCompiled(): Boolean = if (libraryLoaded) runCatching { nativeIsBackendCompiled() }.getOrDefault(false) else false
    fun isModelLoaded(): Boolean = if (libraryLoaded) runCatching { nativeIsLoaded() }.getOrDefault(false) else false
    fun loadedPath(): String = if (libraryLoaded) runCatching { nativeLoadedPath() }.getOrDefault("") else ""
    fun loadModel(modelPath: String, nCtx: Int, nThreads: Int): Boolean =
        if (libraryLoaded) runCatching { nativeLoadModel(modelPath, nCtx, nThreads) }.getOrDefault(false) else false
    fun unloadModel() { if (libraryLoaded) runCatching { nativeUnloadModel() } }
    fun cancel() { if (libraryLoaded) runCatching { nativeCancel() } }
}
