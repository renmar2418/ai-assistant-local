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
enum class ThinkingEffort(
    val label: String,
    val apiValue: String,
    val anthropicBudgetTokens: Int
) {
    AUTO("Auto", "", 0),
    LOW("Low", "low", 1024),
    MEDIUM("Medium", "medium", 4096),
    HIGH("High", "high", 10000),
    EXTRA("Extra", "xhigh", 20000);

    companion object {
        fun fromToken(raw: String): ThinkingEffort? {
            val norm = raw.trim().lowercase()
            return when (norm) {
                "auto", "default", "off", "none" -> AUTO
                "low", "l" -> LOW
                "medium", "med", "m" -> MEDIUM
                "high", "h" -> HIGH
                "extra", "extra_high", "xhigh", "max", "xl" -> EXTRA
                else -> null
            }
        }
    }
}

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
    val offlineLocalFallbackEnabled: Boolean = true,
    val thinkingEffort: ThinkingEffort = ThinkingEffort.AUTO
)

data class LlmRequest(
    val messages: List<ChatMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val config: LlmConfig = LlmConfig(),
    val requireJson: Boolean = false,
    val grammar: String? = null
)

/**
 * Verified, secret-free runtime identity for an LLM execution.
 * Distinguishes [configuredModel] from [reportedModel] (as returned by the API, null when unavailable),
 * never includes API keys, auth headers, or URL query parameters.
 */
@kotlinx.serialization.Serializable
data class ModelRuntimeInfo(
    val providerId: String = "",
    val providerDisplayName: String = "",
    val configuredModel: String = "",
    val reportedModel: String? = null,
    val endpointHost: String = "",
    val isLocal: Boolean = false,
    val supportsToolCalling: Boolean = true,
    val supportsVision: Boolean? = null,
    val contextLength: Int = 0,
    val failoverActive: Boolean = false
) {
    fun effectiveModelId(): String =
        reportedModel?.takeIf { it.isNotBlank() }
            ?: configuredModel.takeIf { it.isNotBlank() }
            ?: "Unavailable"

    fun displayLabel(): String {
        val model = effectiveModelId()
        if (model == "Unavailable") return providerDisplayName.ifBlank { "Model unavailable" }
        return CloudProviderCatalog.formatFriendlyModelName(model)
    }

    fun hasReportedMismatch(): Boolean {
        val rep = reportedModel?.trim().orEmpty()
        val cfg = configuredModel.trim()
        return rep.isNotEmpty() && cfg.isNotEmpty() && !rep.equals(cfg, ignoreCase = true)
    }

    companion object {
        fun sanitizeEndpointHost(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            return runCatching {
                val uri = java.net.URI(trimmed)
                val scheme = uri.scheme?.lowercase().orEmpty()
                val host = uri.host?.lowercase().orEmpty()
                if (scheme.isNotBlank() && host.isNotBlank()) {
                    if (uri.port > 0) "$scheme://$host:${uri.port}" else "$scheme://$host"
                } else ""
            }.getOrDefault("")
        }

        fun fromConfig(
            config: LlmConfig,
            reportedModel: String? = null,
            failoverActive: Boolean = false,
            supportsToolCalling: Boolean = true,
            verifiedVision: Boolean? = null
        ): ModelRuntimeInfo {
            val normalizedBase = if (config.providerType == ModelProviderType.OPENAI_COMPATIBLE) {
                OpenAiCompatibleClient.normalizeBaseUrl(config.baseUrl)
            } else ""
            val host = sanitizeEndpointHost(normalizedBase)
            val isAnthropic = config.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                AnthropicMessagesClient.isAnthropicTarget(normalizedBase, config.apiKey, config.activeCloudPresetId)
            val preset = when {
                isAnthropic -> CloudProviderCatalog.byId("anthropic")
                config.activeCloudPresetId.isNotBlank() -> CloudProviderCatalog.byId(config.activeCloudPresetId)
                normalizedBase.isNotBlank() -> CloudProviderCatalog.presets.firstOrNull {
                    it.id != "custom" && OpenAiCompatibleClient.normalizeBaseUrl(it.baseUrl).equals(normalizedBase, ignoreCase = true)
                }
                else -> null
            }
            val isLocalHost = when (config.providerType) {
                ModelProviderType.LOCAL_GGUF, ModelProviderType.MOCK -> true
                ModelProviderType.OPENAI_COMPATIBLE -> normalizedBase.startsWith("http://", ignoreCase = true) &&
                    OpenAiCompatibleClient.isAllowedPlaintextHttpHost(normalizedBase)
            }
            val providerId = when (config.providerType) {
                ModelProviderType.LOCAL_GGUF -> "local_gguf"
                ModelProviderType.MOCK -> "mock"
                ModelProviderType.OPENAI_COMPATIBLE -> preset?.id ?: if (isLocalHost) "lan_openai" else "custom_cloud"
            }
            val providerDisplay = when (config.providerType) {
                ModelProviderType.LOCAL_GGUF -> "On-Device llama.cpp"
                ModelProviderType.MOCK -> "Offline Mock"
                ModelProviderType.OPENAI_COMPATIBLE -> preset?.displayName ?: if (isLocalHost) "Local LAN API" else "Custom Cloud API"
            }
            // Never claim vision capability unless verified: on-device GGUF & Mock are known text-only (false);
            // cloud endpoints remain null (unverified) unless explicitly verified by caller/API.
            val knownVision: Boolean? = when (config.providerType) {
                ModelProviderType.LOCAL_GGUF, ModelProviderType.MOCK -> false
                ModelProviderType.OPENAI_COMPATIBLE -> verifiedVision
            }
            return ModelRuntimeInfo(
                providerId = providerId,
                providerDisplayName = providerDisplay,
                configuredModel = config.modelName.trim(),
                reportedModel = reportedModel?.trim()?.takeIf { it.isNotBlank() },
                endpointHost = host,
                isLocal = isLocalHost,
                supportsToolCalling = supportsToolCalling,
                supportsVision = knownVision,
                contextLength = config.contextLength,
                failoverActive = failoverActive
            )
        }
    }
}

data class LlmResponse(
    val content: String,
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val prefillTokens: Int = 0,
    val prefillMs: Long = 0L,
    val decodeMs: Long = 0L,
    val tokensPerSec: Double = 0.0,
    val kvMode: String = "",
    val latencyMs: Long = 0L,
    val providerName: String = "unknown",
    val thinking: String = "",
    val runtimeInfo: ModelRuntimeInfo? = null,
    val citations: List<com.localagent.app.core.model.DocumentCitation> = emptyList()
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
