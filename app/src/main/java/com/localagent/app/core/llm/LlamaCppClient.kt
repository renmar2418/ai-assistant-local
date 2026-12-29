package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean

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
 * with native GGUF chat templates, multi-turn tool_call history preservation,
 * pinned system-prefix KV safety, optional GBNF grammar retries, and live StreamTagParser routing.
 */
class LlamaCppClient : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.LOCAL_GGUF

    override suspend fun generate(request: LlmRequest): LlmResponse = coroutineScope {
        val start = System.currentTimeMillis()
        ensureReady()

        val budget = (request.config.contextLength - request.config.maxTokens).coerceAtLeast(512)
        val compacted = TokenBudgetManager.compactMessages(request.messages, budget)
        val (prompt, pinnedBytes) = buildPromptWithPinnedPrefix(compacted, request.tools, request.config)

        val completedNormally = AtomicBoolean(false)
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!completedNormally.get()) {
                    LlamaCppBridge.cancel()
                }
            }
        }
        try {
            val rawBytes = withContext(Dispatchers.Default) {
                LlamaCppBridge.nativeGenerateBytes(
                    prompt = prompt,
                    maxTokens = request.config.maxTokens,
                    temperature = request.config.temperature,
                    usePromptCache = request.config.promptCacheEnabled,
                    grammarStr = request.grammar,
                    pinnedPrefixChars = pinnedBytes,
                    callback = null
                )
            }
            val raw = String(rawBytes, Charsets.UTF_8)
            if (raw.startsWith("ERROR:")) {
                throw IllegalStateException(raw)
            }
            val initial = buildFinalResponse(
                raw, prompt, request, start,
                "llama.cpp (${LlamaCppBridge.loadedPath().substringAfterLast('/')})"
            )
            val finalResp = maybeRepairToolCallWithGrammar(raw, initial, compacted, request, start)
            completedNormally.set(true)
            finalResp
        } finally {
            cancelWatcher.cancel()
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        ensureReady()

        val budget = (request.config.contextLength - request.config.maxTokens).coerceAtLeast(512)
        val compacted = TokenBudgetManager.compactMessages(request.messages, budget)
        val (prompt, pinnedBytes) = buildPromptWithPinnedPrefix(compacted, request.tools, request.config)
        val utf8Decoder = IncrementalUtf8Decoder()
        val tagParser = StreamTagParser()

        val completedNormally = AtomicBoolean(false)
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!completedNormally.get()) {
                    LlamaCppBridge.cancel()
                }
            }
        }

        try {
            val rawBytes = withContext(Dispatchers.Default) {
                LlamaCppBridge.nativeGenerateBytes(
                    prompt = prompt,
                    maxTokens = request.config.maxTokens,
                    temperature = request.config.temperature,
                    usePromptCache = request.config.promptCacheEnabled,
                    grammarStr = request.grammar,
                    pinnedPrefixChars = pinnedBytes,
                    callback = object : LlamaCppBridge.ByteTokenCallback {
                        override fun onTokenBytes(bytes: ByteArray) {
                            if (isClosedForSend) {
                                LlamaCppBridge.cancel()
                                return
                            }
                            val delta = utf8Decoder.push(bytes, finish = false)
                            if (delta.isNotEmpty()) {
                                for (parsed in tagParser.push(delta)) {
                                    val chunk = when (parsed) {
                                        is ParsedStreamChunk.ProseDelta -> LlmStreamChunk(delta = parsed.text)
                                        is ParsedStreamChunk.ThinkingDelta -> LlmStreamChunk(thinkingDelta = parsed.text)
                                        is ParsedStreamChunk.ToolCallDrafting -> LlmStreamChunk(toolCallDraftName = parsed.toolName)
                                    }
                                    runCatching {
                                        if (!isClosedForSend) trySendBlocking(chunk)
                                    }
                                }
                            }
                        }
                    }
                )
            }
            val tail = utf8Decoder.push(ByteArray(0), finish = true)
            val tailEvents = (if (tail.isNotEmpty()) tagParser.push(tail) else emptyList()) + tagParser.finish()
            for (parsed in tailEvents) {
                when (parsed) {
                    is ParsedStreamChunk.ProseDelta -> send(LlmStreamChunk(delta = parsed.text))
                    is ParsedStreamChunk.ThinkingDelta -> send(LlmStreamChunk(thinkingDelta = parsed.text))
                    is ParsedStreamChunk.ToolCallDrafting -> send(LlmStreamChunk(toolCallDraftName = parsed.toolName))
                }
            }

            val raw = String(rawBytes, Charsets.UTF_8)
            if (raw.startsWith("ERROR:")) {
                throw IllegalStateException(raw)
            }

            val initial = buildFinalResponse(raw, prompt, request, start, "llama.cpp")
            val finalResp = maybeRepairToolCallWithGrammar(raw, initial, compacted, request, start)
            completedNormally.set(true)
            send(LlmStreamChunk(done = true, finalResponse = finalResp))
        } finally {
            cancelWatcher.cancel()
        }
    }.buffer(Channel.UNLIMITED)

    /**
     * 1-shot GBNF grammar repair retry when a small GGUF attempts `<tool_call>` with broken JSON.
     * Shared across both [generate] and [streamGenerate] for full parity.
     */
    private suspend fun maybeRepairToolCallWithGrammar(
        raw: String,
        initialResp: LlmResponse,
        compacted: List<ChatMessage>,
        request: LlmRequest,
        start: Long
    ): LlmResponse {
        if (initialResp.toolCalls.isNotEmpty() || request.tools.isEmpty() || !ToolSchemaParser.hasUnparsedToolCallAttempt(raw)) {
            return initialResp
        }
        val knownNames = request.tools.map { it.name }.toSet()
        val grammar = ToolSchemaParser.buildToolCallGbnfGrammar(knownNames.toList())
        val repairMessages = compacted + listOf(
            ChatMessage("bad-tc", ChatRole.ASSISTANT, raw.take(300)),
            ChatMessage(
                "repair-tc",
                ChatRole.USER,
                "Your tool call JSON was malformed. Output ONLY valid <tool_call>{\"name\":\"...\",\"arguments\":{...}}</tool_call>."
            )
        )
        val (repairPrompt, repairPinnedBytes) = buildPromptWithPinnedPrefix(repairMessages, request.tools, request.config)
        val retryBytes = withContext(Dispatchers.Default) {
            LlamaCppBridge.nativeGenerateBytes(
                prompt = repairPrompt,
                maxTokens = minOf(256, request.config.maxTokens),
                temperature = 0.0f,
                usePromptCache = false,
                grammarStr = grammar,
                pinnedPrefixChars = repairPinnedBytes,
                callback = null
            )
        }
        val retryRaw = String(retryBytes, Charsets.UTF_8)
        if (!retryRaw.startsWith("ERROR:")) {
            val repaired = buildFinalResponse(retryRaw, repairPrompt, request, start, "llama.cpp (gbnf-repair)")
            if (repaired.toolCalls.isNotEmpty()) {
                return repaired
            }
        }
        return initialResp
    }

    private fun buildFinalResponse(
        raw: String,
        prompt: String,
        request: LlmRequest,
        startMs: Long,
        providerName: String
    ): LlmResponse {
        val perf = parsePerfStats(LlamaCppBridge.lastCacheStats())
        val knownNames = request.tools.map { it.name }.toSet()
        val (withoutThink, thinking) = StreamTagParser.stripThinkingTags(raw)
        val (cleanText, calls) = ToolSchemaParser.extractToolCalls(withoutThink, knownNames)
        val loadedFileName = LlamaCppBridge.loadedPath().substringAfterLast('/').takeIf { it.isNotBlank() }
        val runtimeInfo = ModelRuntimeInfo.fromConfig(
            config = request.config.copy(providerType = ModelProviderType.LOCAL_GGUF),
            reportedModel = loadedFileName
        )
        return LlmResponse(
            content = cleanText,
            thinking = thinking,
            toolCalls = calls,
            promptTokens = TokenBudgetManager.estimateTokens(prompt),
            completionTokens = if (perf.genTokens > 0) perf.genTokens else TokenBudgetManager.estimateTokens(raw),
            cachedTokens = perf.cachedTokens,
            prefillTokens = perf.prefillTokens,
            prefillMs = perf.prefillMs,
            decodeMs = perf.genMs,
            tokensPerSec = perf.tokensPerSec,
            kvMode = perf.kvMode,
            latencyMs = System.currentTimeMillis() - startMs,
            providerName = providerName,
            runtimeInfo = runtimeInfo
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
         * Merges tool specifications into a single unified system message and preserves
         * `assistant.toolCalls` as `<tool_call>` blocks across multi-turn loops.
         */
        fun normalizeMessagesForPrompt(
            messages: List<ChatMessage>,
            tools: List<com.localagent.app.core.tools.ToolDefinition>,
            ultraCompactTools: Boolean = true,
            thinkingEffort: ThinkingEffort = ThinkingEffort.AUTO
        ): List<Pair<String, String>> {
            val toolSpec = ToolSchemaParser.buildCompactToolPrompt(tools, ultraCompact = ultraCompactTools)
            val systemParts = mutableListOf<String>()
            val nonSystem = mutableListOf<ChatMessage>()
            for (m in messages) {
                if (m.role == ChatRole.SYSTEM) {
                    if (m.content.isNotBlank()) systemParts.add(m.content)
                } else {
                    nonSystem.add(m)
                }
            }
            if (toolSpec.isNotBlank()) {
                systemParts.add(toolSpec)
            }
            when (thinkingEffort) {
                ThinkingEffort.LOW -> systemParts.add("/no_think Keep reasoning brief and direct.")
                ThinkingEffort.HIGH -> systemParts.add("/think Reason carefully step-by-step before answering.")
                ThinkingEffort.EXTRA -> systemParts.add("/think Perform thorough multi-step reasoning and self-verification before answering.")
                else -> Unit
            }

            val out = mutableListOf<Pair<String, String>>()
            if (systemParts.isNotEmpty()) {
                out.add("system" to systemParts.joinToString("\n\n"))
            }
            for (m in nonSystem) {
                when (m.role) {
                    ChatRole.USER -> {
                        val imgNote = if (m.attachments.isNotEmpty()) {
                            val names = m.attachments.joinToString(", ") { it.displayName.ifBlank { it.path.substringAfterLast('/') } }
                            "\n[Attached image(s): $names — local GGUF runtime is text-only; switch to a Cloud vision model to inspect pixels.]"
                        } else ""
                        out.add("user" to (m.content + imgNote))
                    }
                    ChatRole.ASSISTANT -> {
                        val toolXml = ToolSchemaParser.formatAssistantToolCallsAsXml(m.toolCalls)
                        val body = listOf(m.content.trim(), toolXml.trim())
                            .filter { it.isNotEmpty() }
                            .joinToString("\n")
                        if (body.isNotEmpty()) {
                            out.add("assistant" to body)
                        }
                    }
                    ChatRole.TOOL -> {
                        val formatted = "<tool_response name=\"${m.toolName ?: "tool"}\">\n${m.content}\n</tool_response>"
                        out.add("user" to formatted)
                    }
                    ChatRole.SYSTEM -> Unit
                }
            }
            return out
        }

        fun buildPromptWithPinnedPrefix(
            messages: List<ChatMessage>,
            tools: List<com.localagent.app.core.tools.ToolDefinition>,
            config: LlmConfig
        ): Pair<String, Int> {
            val ultraCompact = config.contextLength <= 4096
            val normalized = normalizeMessagesForPrompt(messages, tools, ultraCompactTools = ultraCompact, thinkingEffort = config.thinkingEffort)
            val roles = normalized.map { it.first }.toTypedArray()
            val contents = normalized.map { it.second }.toTypedArray()

            // Try embedded GGUF Jinja/chat template first via llama_model_chat_template
            val nativeFormatted = LlamaCppBridge.applyChatTemplate(roles, contents, addAssistant = true)
            if (!nativeFormatted.isNullOrBlank()) {
                val sysBytes = if (normalized.firstOrNull()?.first == "system") {
                    LlamaCppBridge.applyChatTemplate(arrayOf("system"), arrayOf(normalized.first().second), addAssistant = false)
                        ?.toByteArray(Charsets.UTF_8)?.size ?: 0
                } else 0
                return nativeFormatted to sysBytes
            }

            val fallback = formatChatPrompt(messages, tools, config.modelName, ultraCompactTools = ultraCompact, thinkingEffort = config.thinkingEffort)
            val sysApproxBytes = if (normalized.firstOrNull()?.first == "system") {
                normalized.first().second.toByteArray(Charsets.UTF_8).size + 32
            } else 0
            return fallback to sysApproxBytes
        }

        /**
         * Formats messages using ChatML, Gemma, or Llama-3 instruction tags depending on active model name.
         * Always merges into a single leading system prompt and preserves multi-turn assistant `<tool_call>` blocks.
         */
        fun formatChatPrompt(
            messages: List<ChatMessage>,
            tools: List<com.localagent.app.core.tools.ToolDefinition>,
            modelName: String,
            ultraCompactTools: Boolean = true,
            thinkingEffort: ThinkingEffort = ThinkingEffort.AUTO
        ): String {
            val normalized = normalizeMessagesForPrompt(messages, tools, ultraCompactTools = ultraCompactTools, thinkingEffort = thinkingEffort)
            val isGemma = modelName.contains("gemma", ignoreCase = true)
            val isLlama3 = modelName.contains("llama-3", ignoreCase = true) || modelName.contains("llama3", ignoreCase = true)

            return buildString {
                if (isGemma) {
                    val sys = normalized.firstOrNull { it.first == "system" }?.second.orEmpty()
                    val rest = normalized.filter { it.first != "system" }
                    if (sys.isNotBlank() && rest.isNotEmpty() && rest.first().first == "user") {
                        append("<start_of_turn>user\n[System Instructions]\n$sys\n\n${rest.first().second}<end_of_turn>\n")
                        for ((role, content) in rest.drop(1)) {
                            val turn = if (role == "assistant") "model" else "user"
                            append("<start_of_turn>$turn\n$content<end_of_turn>\n")
                        }
                    } else {
                        if (sys.isNotBlank()) {
                            append("<start_of_turn>user\n[System Instructions]\n$sys<end_of_turn>\n")
                        }
                        for ((role, content) in rest) {
                            val turn = if (role == "assistant") "model" else "user"
                            append("<start_of_turn>$turn\n$content<end_of_turn>\n")
                        }
                    }
                    append("<start_of_turn>model\n")
                } else if (isLlama3) {
                    for ((role, content) in normalized) {
                        append("<|start_header_id|>$role<|end_header_id|>\n\n$content<|eot_id|>")
                    }
                    append("<|start_header_id|>assistant<|end_header_id|>\n\n")
                } else {
                    for ((role, content) in normalized) {
                        append("<|im_start|>$role\n$content<|im_end|>\n")
                    }
                    append("<|im_start|>assistant\n")
                }
            }
        }
    }
}
