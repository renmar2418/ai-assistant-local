package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext

/**
 * Full local offline GGUF inference provider powered by llama.cpp over JNI/NDK.
 */
class LlamaCppClient : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.LOCAL_GGUF

    override suspend fun generate(request: LlmRequest): LlmResponse = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        ensureReady()

        val compacted = TokenBudgetManager.compactMessages(request.messages, request.config.contextLength - request.config.maxTokens)
        val prompt = formatChatPrompt(compacted, request.tools, request.config.modelName)
        val raw = LlamaCppBridge.nativeGenerate(
            prompt = prompt,
            maxTokens = request.config.maxTokens,
            temperature = request.config.temperature,
            callback = null
        )
        if (raw.startsWith("ERROR:")) {
            throw IllegalStateException(raw)
        }
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanText, calls) = ToolSchemaParser.extractToolCalls(raw, knownNames)
        LlmResponse(
            content = cleanText,
            toolCalls = calls,
            promptTokens = TokenBudgetManager.estimateTokens(prompt),
            completionTokens = TokenBudgetManager.estimateTokens(raw),
            latencyMs = System.currentTimeMillis() - start,
            providerName = "llama.cpp (${LlamaCppBridge.loadedPath().substringAfterLast('/')})"
        )
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        ensureReady()

        val compacted = TokenBudgetManager.compactMessages(request.messages, request.config.contextLength - request.config.maxTokens)
        val prompt = formatChatPrompt(compacted, request.tools, request.config.modelName)

        val sb = StringBuilder()
        val raw = withContext(Dispatchers.Default) {
            LlamaCppBridge.nativeGenerate(
                prompt = prompt,
                maxTokens = request.config.maxTokens,
                temperature = request.config.temperature,
                callback = object : LlamaCppBridge.TokenCallback {
                    override fun onToken(piece: String) {
                        sb.append(piece)
                        trySend(LlmStreamChunk(delta = piece))
                    }
                }
            )
        }
        if (raw.startsWith("ERROR:")) {
            throw IllegalStateException(raw)
        }
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanText, calls) = ToolSchemaParser.extractToolCalls(raw, knownNames)
        send(
            LlmStreamChunk(
                done = true,
                finalResponse = LlmResponse(
                    content = cleanText,
                    toolCalls = calls,
                    promptTokens = TokenBudgetManager.estimateTokens(prompt),
                    completionTokens = TokenBudgetManager.estimateTokens(raw),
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
                    "Run scripts/setup-llama-cpp.ps1 and rebuild, or switch to LAN/OpenAI or Mock provider in Models."
            )
        }
        if (!LlamaCppBridge.isModelLoaded()) {
            throw IllegalStateException("No local .gguf model loaded. Download or import one in the Models tab and tap Load.")
        }
    }

    companion object {
        /**
         * Formats messages using ChatML or Gemma instruction tags depending on active model name.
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
                        val turn = when (m.role) {
                            ChatRole.ASSISTANT -> "model"
                            else -> "user"
                        }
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
                    // Default ChatML (Qwen, Phi, Hermes, Mistral, etc.)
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
