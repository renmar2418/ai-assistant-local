package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Incremental UTF-8 decoder that buffers incomplete trailing byte sequences across
 * split BPE tokens (e.g. emojis / CJK / accented chars) so streaming never emits garbled text
 * or triggers Modified UTF-8 JNI errors.
 */
class IncrementalUtf8Decoder {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val pending = ByteArrayOutputStream()

    fun push(bytes: ByteArray, finish: Boolean = false): String {
        if (bytes.isNotEmpty()) pending.write(bytes)
        val raw = pending.toByteArray()
        if (raw.isEmpty()) return ""

        val inBuf = ByteBuffer.wrap(raw)
        val outBuf = CharBuffer.allocate(raw.size * 2 + 4)
        decoder.decode(inBuf, outBuf, finish)
        if (finish) {
            decoder.flush(outBuf)
            decoder.reset()
        }
        outBuf.flip()

        pending.reset()
        if (inBuf.hasRemaining()) {
            val rem = ByteArray(inBuf.remaining())
            inBuf.get(rem)
            pending.write(rem)
        }
        return outBuf.toString()
    }
}

/**
 * Full local offline GGUF inference provider powered by llama.cpp over JNI/NDK
 * with chunked n_batch prefill, KV-cache prefix reuse (prompt caching), and safe UTF-8 byte streaming.
 */
class LlamaCppClient : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.LOCAL_GGUF

    override suspend fun generate(request: LlmRequest): LlmResponse = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        ensureReady()

        val compacted = TokenBudgetManager.compactMessages(request.messages, request.config.contextLength - request.config.maxTokens)
        val prompt = formatChatPrompt(compacted, request.tools, request.config.modelName)
        val rawBytes = LlamaCppBridge.nativeGenerateBytes(
            prompt = prompt,
            maxTokens = request.config.maxTokens,
            temperature = request.config.temperature,
            usePromptCache = request.config.promptCacheEnabled,
            callback = null
        )
        val raw = String(rawBytes, Charsets.UTF_8)
        if (raw.startsWith("ERROR:")) {
            throw IllegalStateException(raw)
        }
        val perf = parsePerfStats(LlamaCppBridge.lastCacheStats())
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanText, calls) = ToolSchemaParser.extractToolCalls(raw, knownNames)
        LlmResponse(
            content = cleanText,
            toolCalls = calls,
            promptTokens = TokenBudgetManager.estimateTokens(prompt),
            completionTokens = if (perf.genTokens > 0) perf.genTokens else TokenBudgetManager.estimateTokens(raw),
            cachedTokens = perf.cachedTokens,
            prefillTokens = perf.prefillTokens,
            prefillMs = perf.prefillMs,
            decodeMs = perf.genMs,
            tokensPerSec = perf.tokensPerSec,
            kvMode = perf.kvMode,
            latencyMs = System.currentTimeMillis() - start,
            providerName = "llama.cpp (${LlamaCppBridge.loadedPath().substringAfterLast('/')})"
        )
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        ensureReady()

        val compacted = TokenBudgetManager.compactMessages(request.messages, request.config.contextLength - request.config.maxTokens)
        val prompt = formatChatPrompt(compacted, request.tools, request.config.modelName)
        val utf8Decoder = IncrementalUtf8Decoder()

        val rawBytes = withContext(Dispatchers.Default) {
            LlamaCppBridge.nativeGenerateBytes(
                prompt = prompt,
                maxTokens = request.config.maxTokens,
                temperature = request.config.temperature,
                usePromptCache = request.config.promptCacheEnabled,
                callback = object : LlamaCppBridge.ByteTokenCallback {
                    override fun onTokenBytes(bytes: ByteArray) {
                        val delta = utf8Decoder.push(bytes, finish = false)
                        if (delta.isNotEmpty()) {
                            trySend(LlmStreamChunk(delta = delta))
                        }
                    }
                }
            )
        }
        val tail = utf8Decoder.push(ByteArray(0), finish = true)
        if (tail.isNotEmpty()) {
            send(LlmStreamChunk(delta = tail))
        }

        val raw = String(rawBytes, Charsets.UTF_8)
        if (raw.startsWith("ERROR:")) {
            throw IllegalStateException(raw)
        }
        val perf = parsePerfStats(LlamaCppBridge.lastCacheStats())
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanText, calls) = ToolSchemaParser.extractToolCalls(raw, knownNames)
        send(
            LlmStreamChunk(
                done = true,
                finalResponse = LlmResponse(
                    content = cleanText,
                    toolCalls = calls,
                    promptTokens = TokenBudgetManager.estimateTokens(prompt),
                    completionTokens = if (perf.genTokens > 0) perf.genTokens else TokenBudgetManager.estimateTokens(raw),
                    cachedTokens = perf.cachedTokens,
                    prefillTokens = perf.prefillTokens,
                    prefillMs = perf.prefillMs,
                    decodeMs = perf.genMs,
                    tokensPerSec = perf.tokensPerSec,
                    kvMode = perf.kvMode,
                    latencyMs = System.currentTimeMillis() - start,
                    providerName = "llama.cpp"
                )
            )
        )
    }

    private fun ensureReady() {
        if (!LlamaCppBridge.isLibraryLoaded()) {
            throw IllegalStateException("Native library failed to load: ${LlamaCppBridge.loadError}")
        }
        if (!LlamaCppBridge.isBackendCompiled()) {
            throw IllegalStateException(
                "Native llama.cpp backend is not compiled yet (HAVE_LLAMA_CPP=0). " +
                    "Install a Cloud Release APK or switch to LAN/OpenAI or Mock provider in Models."
            )
        }
        if (!LlamaCppBridge.isModelLoaded()) {
            throw IllegalStateException("No local .gguf model loaded. Download or import one in Models and tap Load.")
        }
    }

    data class NativePerfStats(
        val cachedTokens: Int = 0,
        val prefillTokens: Int = 0,
        val prefillMs: Long = 0L,
        val genTokens: Int = 0,
        val genMs: Long = 0L,
        val tokensPerSec: Double = 0.0,
        val kvMode: String = ""
    )

    companion object {
        fun parsePerfStats(stats: String): NativePerfStats {
            val cached = Regex("cached=(\\d+)").find(stats)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val prefill = Regex("prefill=(\\d+)").find(stats)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val prefillMs = Regex("prefill_ms=(\\d+)").find(stats)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val genTokens = Regex("gen_tokens=(\\d+)").find(stats)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val genMs = Regex("gen_ms=(\\d+)").find(stats)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val tps = Regex("tps=([0-9.]+)").find(stats)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val kv = Regex("kv=([a-zA-Z0-9_]+)").find(stats)?.groupValues?.get(1).orEmpty()
            return NativePerfStats(
                cachedTokens = cached,
                prefillTokens = prefill,
                prefillMs = prefillMs,
                genTokens = genTokens,
                genMs = genMs,
                tokensPerSec = tps,
                kvMode = kv
            )
        }

        fun parseCacheStats(stats: String): Pair<Int, Int> {
            val p = parsePerfStats(stats)
            return p.cachedTokens to p.prefillTokens
        }

        /**
         * Formats messages using ChatML, Gemma, or Llama-3 instruction tags depending on active model name.
         */
        fun formatChatPrompt(
            messages: List<ChatMessage>,
            tools: List<com.localagent.app.core.tools.ToolDefinition>,
            modelName: String
        ): String {
            val toolSpec = ToolSchemaParser.buildCompactToolPrompt(tools)
            val isGemma = modelName.contains("gemma", ignoreCase = true)
            val isLlama3 = modelName.contains("llama-3", ignoreCase = true) || modelName.contains("llama3", ignoreCase = true)

            return buildString {
                if (isGemma) {
                    if (toolSpec.isNotBlank()) {
                        append("<start_of_turn>user\n[System Instructions]\n$toolSpec\n")
                    }
                    for (m in messages) {
                        val turn = if (m.role == ChatRole.ASSISTANT) "model" else "user"
                        val prefix = when (m.role) {
                            ChatRole.SYSTEM -> "[System] "
                            ChatRole.TOOL -> "[Tool Result: ${m.toolName ?: "tool"}] "
                            else -> ""
                        }
                        append("<start_of_turn>$turn\n$prefix${m.content}<end_of_turn>\n")
                    }
                    append("<start_of_turn>model\n")
                } else if (isLlama3) {
                    if (toolSpec.isNotBlank()) {
                        append("<|start_header_id|>system<|end_header_id|>\n\n$toolSpec<|eot_id|>")
                    }
                    for (m in messages) {
                        val role = when (m.role) {
                            ChatRole.SYSTEM -> "system"
                            ChatRole.ASSISTANT -> "assistant"
                            ChatRole.TOOL -> "ipython"
                            ChatRole.USER -> "user"
                        }
                        append("<|start_header_id|>$role<|end_header_id|>\n\n${m.content}<|eot_id|>")
                    }
                    append("<|start_header_id|>assistant<|end_header_id|>\n\n")
                } else {
                    if (toolSpec.isNotBlank()) {
                        append("<|im_start|>system\n$toolSpec<|im_end|>\n")
                    }
                    for (m in messages) {
                        val role = when (m.role) {
                            ChatRole.SYSTEM -> "system"
                            ChatRole.ASSISTANT -> "assistant"
                            ChatRole.TOOL -> "user"
                            ChatRole.USER -> "user"
                        }
                        val content = if (m.role == ChatRole.TOOL) {
                            "<tool_response name=\"${m.toolName ?: "tool"}\">${m.content}</tool_response>"
                        } else m.content
                        append("<|im_start|>$role\n$content<|im_end|>\n")
                    }
                    append("<|im_start|>assistant\n")
                }
            }
        }
    }
}
