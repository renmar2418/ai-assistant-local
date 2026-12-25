package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.ToolCallRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Optional OpenAI-compatible client for LAN Ollama / LM Studio / llama.cpp-server / cloud endpoints.
 */
class OpenAiCompatibleClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
) : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun generate(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)

        val bodyJson = buildJsonObject {
            put("model", cfg.modelName)
            put("temperature", cfg.temperature)
            put("max_tokens", cfg.maxTokens)
            putJsonArray("messages") {
                for (m in compacted) {
                    addJsonObject {
                        put("role", m.role.name.lowercase())
                        put("content", m.content)
                        if (m.role == ChatRole.TOOL && m.toolCallId != null) {
                            put("tool_call_id", m.toolCallId)
                        }
                        if (m.toolCalls.isNotEmpty()) {
                            putJsonArray("tool_calls") {
                                for (tc in m.toolCalls) {
                                    addJsonObject {
                                        put("id", tc.id)
                                        put("type", "function")
                                        putJsonObject("function") {
                                            put("name", tc.name)
                                            put("arguments", tc.argumentsJson)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (request.tools.isNotEmpty()) {
                put("tools", ToolSchemaParser.buildOpenAiToolsJson(request.tools))
                put("tool_choice", "auto")
            }
        }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
        if (cfg.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${cfg.apiKey}")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("OpenAI-compatible endpoint HTTP ${resp.code}: ${rawBody.take(300)}")
            }
            val root = json.parseToJsonElement(rawBody).jsonObject
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw IllegalStateException("Missing choices in LLM response")
            val message = choice["message"]?.jsonObject
                ?: throw IllegalStateException("Missing message in LLM response")
            val rawContent = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()

            val parsedCalls = mutableListOf<ToolCallRequest>()
            message["tool_calls"]?.jsonArray?.forEach { elem ->
                val obj = elem.jsonObject
                val fn = obj["function"]?.jsonObject ?: return@forEach
                val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val args = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                parsedCalls.add(
                    ToolCallRequest(
                        id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "tc-${UUID.randomUUID().toString().take(8)}",
                        name = name,
                        argumentsJson = args,
                        idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, args)
                    )
                )
            }

            val knownNames = request.tools.map { it.name }.toSet()
            val (cleanContent, fallbackCalls) = if (parsedCalls.isEmpty()) {
                ToolSchemaParser.extractToolCalls(rawContent, knownNames)
            } else {
                rawContent to emptyList()
            }

            val usage = root["usage"]?.jsonObject
            LlmResponse(
                content = cleanContent,
                toolCalls = if (parsedCalls.isNotEmpty()) parsedCalls else fallbackCalls,
                promptTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(compacted),
                completionTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(rawContent),
                latencyMs = System.currentTimeMillis() - start,
                providerName = "openai-compat (${cfg.modelName})"
            )
        }
    }
}
