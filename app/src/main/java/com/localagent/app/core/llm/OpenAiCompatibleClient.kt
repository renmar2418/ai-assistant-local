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
        val normalizedBase = normalizeBaseUrl(cfg.baseUrl)
        val endpoint = "$normalizedBase/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(buildRequestBody(request, stream = false).toRequestBody(jsonMediaType))
        applyCommonHeaders(reqBuilder, normalizedBase, cfg.apiKey)

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException(formatHttpError(endpoint, resp.code, rawBody, resp.header("Retry-After")))
            }
            parseNonStreamingResponse(rawBody, endpoint, request, compacted, start)
        }
    }

    override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = channelFlow {
        val start = System.currentTimeMillis()
        val cfg = request.config
        val normalizedBase = normalizeBaseUrl(cfg.baseUrl)
        val endpoint = "$normalizedBase/chat/completions"
        val compacted = TokenBudgetManager.compactMessages(request.messages, cfg.contextLength)

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .post(buildRequestBody(request, stream = true).toRequestBody(jsonMediaType))
        applyCommonHeaders(reqBuilder, normalizedBase, cfg.apiKey)

        withContext(Dispatchers.IO) {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty()
                    throw IllegalStateException(formatHttpError(endpoint, resp.code, errBody, resp.header("Retry-After")))
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!contentType.contains("text/event-stream")) {
                    // Server ignored stream=true and returned normal JSON (or HTML on wrong URL)
                    val rawBody = resp.body?.string().orEmpty()
                    val parsed = parseNonStreamingResponse(rawBody, endpoint, request, compacted, start)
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
                    // Handle OpenRouter/OpenAI inline SSE error frames (often sent over HTTP 200)
                    root["error"]?.let { errElem ->
                        val errObj = runCatching { errElem.jsonObject }.getOrNull()
                        val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull ?: "500"
                        val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: errElem.toString().take(240)
                        throw IllegalStateException("OpenAI-compatible endpoint HTTP $code: $msg")
                    }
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
        endpoint: String,
        request: LlmRequest,
        compacted: List<com.localagent.app.core.model.ChatMessage>,
        start: Long
    ): LlmResponse {
        val trimmed = rawBody.trimStart()
        if (trimmed.startsWith("<")) {
            throw IllegalStateException(
                "Endpoint '$endpoint' returned HTML instead of JSON. Check your Base URL (for OpenRouter use https://openrouter.ai/api/v1) and API key."
            )
        }
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrElse { err ->
            throw IllegalStateException("Invalid JSON from '$endpoint': ${err.message} | Preview: ${trimmed.take(140)}")
        }
        root["error"]?.let { errElem ->
            val errObj = runCatching { errElem.jsonObject }.getOrNull()
            val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull ?: "500"
            val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: errElem.toString().take(240)
            throw IllegalStateException("OpenAI-compatible endpoint HTTP $code: $msg")
        }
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
     * Sorts `:free` models and `openrouter/free` first so free tiers are immediately visible.
     */
    suspend fun fetchAvailableModels(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val endpoint = "$normalized/models"
            val reqBuilder = Request.Builder().url(endpoint).get()
            applyCommonHeaders(reqBuilder, normalized, apiKey)
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(formatHttpError(endpoint, resp.code, raw))
                }
                if (raw.trimStart().startsWith("<")) {
                    error("Endpoint '$endpoint' returned HTML instead of JSON. Check Base URL (e.g. https://openrouter.ai/api/v1).")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                val dataArr = root["data"]?.jsonArray ?: root["models"]?.jsonArray ?: JsonArray(emptyList())
                dataArr.mapNotNull { elem ->
                    elem.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")
                }
                    .distinct()
                    .sortedWith(
                        compareBy<String>(
                            { if (it == "openrouter/free") 0 else if (it.endsWith(":free")) 1 else 2 },
                            { it.lowercase() }
                        )
                    )
            }
        }
    }

    /**
     * Verifies a cloud endpoint & API key with a quick ping, returning latency in ms and model reply snippet.
     */
    suspend fun testEndpoint(baseUrl: String, apiKey: String, modelName: String): Result<String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        runCatching {
            val normalized = normalizeBaseUrl(baseUrl)
            val resp = generate(
                LlmRequest(
                    messages = listOf(com.localagent.app.core.model.ChatMessage("ping", ChatRole.USER, "Reply with OK")),
                    config = LlmConfig(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = normalized,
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

    private fun formatHttpError(endpoint: String, code: Int, rawBody: String, retryAfter: String? = null): String {
        val trimmed = rawBody.trimStart()
        val retryNote = retryAfter?.trim()?.takeIf { it.isNotBlank() }?.let { " [retry-after:${it}s]" }.orEmpty()
        if (trimmed.startsWith("<")) {
            return "OpenAI-compatible endpoint HTTP $code$retryNote (HTML page returned by '$endpoint'). Check Base URL (e.g. https://openrouter.ai/api/v1)."
        }
        return "OpenAI-compatible endpoint HTTP $code$retryNote: ${trimmed.take(300)}"
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val args = StringBuilder()
    }

    companion object {
        /**
         * Auto-normalizes common cloud provider Base URLs so accidentally omitting `/api/v1`
         * or pasting `/chat/completions` or a model webpage URL never hits HTML pages.
         */
        fun normalizeBaseUrl(rawUrl: String): String {
            var url = rawUrl.trim().trimEnd('/')
            if (url.isEmpty()) return url
            if (url.endsWith("/chat/completions", ignoreCase = true)) {
                url = url.dropLast("/chat/completions".length).trimEnd('/')
            } else if (url.endsWith("/models", ignoreCase = true)) {
                url = url.dropLast("/models".length).trimEnd('/')
            }
            val lower = url.lowercase()
            return when {
                lower.startsWith("https://openrouter.ai") || lower.startsWith("http://openrouter.ai") ->
                    "https://openrouter.ai/api/v1"
                lower == "https://api.groq.com" || lower == "https://api.groq.com/v1" ->
                    "https://api.groq.com/openai/v1"
                lower == "https://generativelanguage.googleapis.com" || lower == "https://generativelanguage.googleapis.com/v1beta" ->
                    "https://generativelanguage.googleapis.com/v1beta/openai"
                lower == "https://api.cerebras.ai" ->
                    "https://api.cerebras.ai/v1"
                lower == "https://api.anthropic.com" ->
                    "https://api.anthropic.com/v1"
                lower == "https://api.mistral.ai" ->
                    "https://api.mistral.ai/v1"
                lower == "https://api.sambanova.ai" ->
                    "https://api.sambanova.ai/v1"
                lower == "https://api.deepseek.com" ->
                    "https://api.deepseek.com/v1"
                lower == "https://api.x.ai" ->
                    "https://api.x.ai/v1"
                lower == "https://api.fireworks.ai" || lower == "https://api.fireworks.ai/inference" ->
                    "https://api.fireworks.ai/inference/v1"
                else -> url
            }
        }
    }
}
