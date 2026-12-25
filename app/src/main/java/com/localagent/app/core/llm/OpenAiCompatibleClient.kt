package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.ToolCallRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible client for LAN Ollama / LM Studio / llama.cpp-server / cloud endpoints.
 * Supports full Server-Sent Events (SSE) token, reasoning_content, and incremental tool_calls streaming.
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

    private fun buildRequestBody(request: LlmRequest, stream: Boolean): String {
        val cfg = request.config
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)
        val bodyJson = buildJsonObject {
            put("model", cfg.modelName)
            put("temperature", cfg.temperature)
            put("max_tokens", cfg.maxTokens)
            if (stream) {
                put("stream", true)
            }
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
        return bodyJson.toString()
    }

    override suspend fun generate(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(buildRequestBody(request, stream = false).toRequestBody(jsonMediaType))
        applyCommonHeaders(reqBuilder, cfg.baseUrl, cfg.apiKey)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("OpenAI-compatible endpoint HTTP ${resp.code}: ${rawBody.take(300)}")
            }
            parseNonStreamingResponse(rawBody, request, compacted, start)
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val endpoint = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .post(buildRequestBody(request, stream = true).toRequestBody(jsonMediaType))
        applyCommonHeaders(reqBuilder, cfg.baseUrl, cfg.apiKey)

        withContext(Dispatchers.IO) {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    throw IllegalStateException("OpenAI-compatible endpoint HTTP ${resp.code}: ${errBody.take(300)}")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!contentType.contains("text/event-stream")) {
                    // Server ignored stream=true and returned normal JSON
                    val rawBody = resp.body?.string().orEmpty()
                    val parsed = parseNonStreamingResponse(rawBody, request, compacted, start)
                    if (parsed.thinking.isNotEmpty()) send(LlmStreamChunk(thinkingDelta = parsed.thinking))
                    if (parsed.content.isNotEmpty()) send(LlmStreamChunk(delta = parsed.content))
                    send(LlmStreamChunk(done = true, finalResponse = parsed))
                    return@use
                }

                val tagParser = StreamTagParser()
                val rawContentBuf = StringBuilder()
                val reasoningBuf = StringBuilder()
                val toolAccum = LinkedHashMap<Int, ToolCallAccumulator>()
                var promptTokens = 0
                var completionTokens = 0

                val reader = BufferedReader(InputStreamReader(resp.body!!.byteStream(), Charsets.UTF_8))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line!!.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload == "[DONE]" || payload.isEmpty()) break

                    val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: continue
                    root["usage"]?.jsonObject?.let { u ->
                        u["prompt_tokens"]?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                        u["completion_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                    }
                    val delta = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject ?: continue

                    val reasoningDelta = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                        ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                    if (!reasoningDelta.isNullOrEmpty()) {
                        reasoningBuf.append(reasoningDelta)
                        send(LlmStreamChunk(thinkingDelta = reasoningDelta))
                    }

                    val textDelta = delta["content"]?.jsonPrimitive?.contentOrNull
                    if (!textDelta.isNullOrEmpty()) {
                        rawContentBuf.append(textDelta)
                        for (ev in tagParser.push(textDelta)) {
                            when (ev) {
                                is ParsedStreamChunk.ProseDelta -> send(LlmStreamChunk(delta = ev.text))
                                is ParsedStreamChunk.ThinkingDelta -> send(LlmStreamChunk(thinkingDelta = ev.text))
                                is ParsedStreamChunk.ToolCallDrafting -> send(LlmStreamChunk(toolCallDraftName = ev.toolName))
                            }
                        }
                    }

                    delta["tool_calls"]?.jsonArray?.forEach { tcElem ->
                        val tcObj = tcElem.jsonObject
                        val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: toolAccum.size
                        val acc = toolAccum.getOrPut(idx) { ToolCallAccumulator() }
                        tcObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { acc.id = it }
                        val fn = tcObj["function"]?.jsonObject
                        val namePiece = fn?.get("name")?.jsonPrimitive?.contentOrNull
                        if (!namePiece.isNullOrEmpty()) {
                            val wasEmpty = acc.name.isEmpty()
                            acc.name.append(namePiece)
                            if (wasEmpty) {
                                send(LlmStreamChunk(toolCallDraftName = acc.name.toString()))
                            }
                        }
                        fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                    }
                }

                for (ev in tagParser.finish()) {
                    when (ev) {
                        is ParsedStreamChunk.ProseDelta -> send(LlmStreamChunk(delta = ev.text))
                        is ParsedStreamChunk.ThinkingDelta -> send(LlmStreamChunk(thinkingDelta = ev.text))
                        is ParsedStreamChunk.ToolCallDrafting -> send(LlmStreamChunk(toolCallDraftName = ev.toolName))
                    }
                }

                val parsedCalls = toolAccum.values.mapNotNull { acc ->
                    val name = acc.name.toString().trim()
                    if (name.isEmpty()) return@mapNotNull null
                    val rawArgs = acc.args.toString().ifBlank { "{}" }
                    val cleanArgs = runCatching { json.parseToJsonElement(rawArgs); rawArgs }
                        .getOrElse { ToolSchemaParser.repairMalformedJson(rawArgs) }
                    ToolCallRequest(
                        id = acc.id.ifBlank { "tc-${UUID.randomUUID().toString().take(8)}" },
                        name = name,
                        argumentsJson = cleanArgs,
                        idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, cleanArgs)
                    )
                }

                val rawText = rawContentBuf.toString()
                val (withoutThink, embeddedThink) = StreamTagParser.stripThinkingTags(rawText)
                val combinedThink = listOf(reasoningBuf.toString().trim(), embeddedThink)
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                val knownNames = request.tools.map { it.name }.toSet()
                val (cleanContent, fallbackCalls) = if (parsedCalls.isEmpty()) {
                    ToolSchemaParser.extractToolCalls(withoutThink, knownNames)
                } else {
                    withoutThink to emptyList()
                }

                val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                val compToks = if (completionTokens > 0) completionTokens else TokenBudgetManager.estimateTokens(rawText + combinedThink)
                val tps = if (compToks > 0) compToks * 1000.0 / elapsed else 0.0

                send(
                    LlmStreamChunk(
                        done = true,
                        finalResponse = LlmResponse(
                            content = cleanContent,
                            thinking = combinedThink,
                            toolCalls = if (parsedCalls.isNotEmpty()) parsedCalls else fallbackCalls,
                            promptTokens = if (promptTokens > 0) promptTokens else TokenBudgetManager.estimateTokens(compacted),
                            completionTokens = compToks,
                            tokensPerSec = tps,
                            latencyMs = elapsed,
                            providerName = "openai-compat (${cfg.modelName})"
                        )
                    )
                )
            }
        }
    }

    private fun parseNonStreamingResponse(
        rawBody: String,
        request: LlmRequest,
        compacted: List<com.localagent.app.core.model.ChatMessage>,
        start: Long
    ): LlmResponse {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IllegalStateException("Missing choices in LLM response")
        val message = choice["message"]?.jsonObject
            ?: throw IllegalStateException("Missing message in LLM response")
        val rawContent = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val apiReasoning = message["reasoning_content"]?.jsonPrimitive?.contentOrNull.orEmpty()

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

        val (withoutThink, embeddedThink) = StreamTagParser.stripThinkingTags(rawContent)
        val combinedThink = listOf(apiReasoning.trim(), embeddedThink).filter { it.isNotEmpty() }.joinToString("\n")
        val knownNames = request.tools.map { it.name }.toSet()
        val (cleanContent, fallbackCalls) = if (parsedCalls.isEmpty()) {
            ToolSchemaParser.extractToolCalls(withoutThink, knownNames)
        } else {
            withoutThink to emptyList()
        }

        val usage = root["usage"]?.jsonObject
        return LlmResponse(
            content = cleanContent,
            thinking = combinedThink,
            toolCalls = if (parsedCalls.isNotEmpty()) parsedCalls else fallbackCalls,
            promptTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(compacted),
            completionTokens = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull ?: TokenBudgetManager.estimateTokens(rawContent),
            latencyMs = System.currentTimeMillis() - start,
            providerName = "openai-compat (${request.config.modelName})"
        )
    }

    private fun applyCommonHeaders(builder: Request.Builder, baseUrl: String, apiKey: String) {
        if (apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (baseUrl.contains("openrouter.ai", ignoreCase = true)) {
            builder.header("HTTP-Referer", "https://github.com/renmar2418/ai-assistant-local")
            builder.header("X-Title", "AI Assistant Local")
        }
    }

    /**
     * Fetches live model IDs from any OpenAI-compatible `GET /models` endpoint (Gemini, Groq, OpenRouter, Cerebras, Ollama).
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = baseUrl.trimEnd('/') + "/models"
            val reqBuilder = Request.Builder().url(endpoint).get()
            applyCommonHeaders(reqBuilder, baseUrl, apiKey)
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code}: ${raw.take(220)}")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                val dataArr = root["data"]?.jsonArray ?: root["models"]?.jsonArray ?: JsonArray(emptyList())
                dataArr.mapNotNull { elem ->
                    elem.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")
                }.distinct().sorted()
            }
        }
    }

    /**
     * Verifies a cloud endpoint & API key with a quick ping, returning latency in ms and model count or reply snippet.
     */
    suspend fun testEndpoint(baseUrl: String, apiKey: String, modelName: String): Result<String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val resp = generate(
                LlmRequest(
                    messages = listOf(com.localagent.app.core.model.ChatMessage("ping", ChatRole.USER, "Reply with OK")),
                    config = LlmConfig(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = baseUrl.trim(),
                        apiKey = apiKey.trim(),
                        modelName = modelName.trim(),
                        maxTokens = 16,
                        temperature = 0f,
                        contextLength = 4096
                    )
                )
            )
            val ms = System.currentTimeMillis() - start
            "Connected to ${modelName.trim()} in ${ms}ms (${resp.content.take(32).ifBlank { "OK" }})"
        }
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val args = StringBuilder()
    }
}
