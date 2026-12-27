package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.ToolCallRequest
import com.localagent.app.core.tools.ToolDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

@kotlinx.serialization.Serializable
data class LlmConfig(
    val providerType: ModelProviderType = ModelProviderType.MOCK,
    val baseUrl: String = "http://127.0.0.1:11434/v1",
    val apiKey: String = "",
    val modelName: String = "local-gguf",
    val temperature: Float = 0.2f,
    val maxTokens: Int = 768,
    val contextLength: Int = 2048,
    val threads: Int = 4,
    val prefillThreads: Int = 6,
    val performancePreset: PerformancePreset = PerformancePreset.BALANCED,
    val promptCacheEnabled: Boolean = true,
    val activeCloudPresetId: String = "",
    val activeCloudProfileId: String = "",
    val autoFailoverEnabled: Boolean = true,
    val offlineLocalFallbackEnabled: Boolean = true
)

data class LlmRequest(
    val messages: List<ChatMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val config: LlmConfig = LlmConfig(),
    val requireJson: Boolean = false,
    val grammar: String? = null
)

data class LlmResponse(
    val content: String,
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val prefillTokens: Int = 0,
    val prefillMs: Long = 0L,
    val decodeMs: Long = 0L,
    val tokensPerSec: Double = 0.0,
    val kvMode: String = "",
    val latencyMs: Long = 0L,
    val providerName: String = "unknown",
    val thinking: String = ""
)

data class LlmStreamChunk(
    val delta: String = "",
    val thinkingDelta: String = "",
    val toolCallDraftName: String? = null,
    val done: Boolean = false,
    val finalResponse: LlmResponse? = null
)

interface LlmClient {
    val providerType: ModelProviderType
    suspend fun generate(request: LlmRequest): LlmResponse

    fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = flow {
        val resp = generate(request)
        if (resp.content.isNotEmpty()) {
            emit(LlmStreamChunk(delta = resp.content))
        }
        emit(LlmStreamChunk(done = true, finalResponse = resp))
    }
}

/**
 * Step 3: Wraps any [LlmClient] with exponential backoff retries and JSON repair retries.
 */
class RetryingLlmClient(
    private val delegate: LlmClient,
    private val maxRetries: Int = 2,
    private val baseDelayMs: Long = 250L
) : LlmClient {
    override val providerType: ModelProviderType get() = delegate.providerType

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> {
        return if (request.requireJson) {
            flow {
                val resp = generate(request)
                if (resp.content.isNotEmpty()) emit(LlmStreamChunk(delta = resp.content))
                emit(LlmStreamChunk(done = true, finalResponse = resp))
            }
        } else {
            delegate.streamGenerate(request)
        }
    }

    override suspend fun generate(request: LlmRequest): LlmResponse {
        var lastError: Throwable? = null
        var currentReq = request
        for (attempt in 0..maxRetries) {
            try {
                val resp = delegate.generate(currentReq)
                if (currentReq.requireJson && ToolSchemaParser.validateJsonObject(extractJsonCandidate(resp.content)).isFailure && attempt < maxRetries) {
                    currentReq = currentReq.copy(
                        messages = currentReq.messages + ChatMessage(
                            id = "json-repair-$attempt",
                            role = com.localagent.app.core.model.ChatRole.USER,
                            content = "Your previous response was not valid JSON. Return ONLY a valid JSON object with no markdown commentary."
                        )
                    )
                    continue
                }
                return resp
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                if (attempt < maxRetries) {
                    delay(baseDelayMs * (1L shl attempt))
                }
            }
        }
        throw lastError ?: IllegalStateException("LLM call failed after $maxRetries retries")
    }

    private fun extractJsonCandidate(text: String): String {
        val trimmed = text.trim()
        val fence = Regex("```(?:json)?\\s*(\\{.*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL).find(trimmed)
        if (fence != null) return fence.groupValues[1]
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }
}
